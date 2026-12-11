package uk.gov.hmcts.contino

import com.cloudbees.groovy.cps.NonCPS
import jenkins.model.Jenkins

class BuildRecovery implements Serializable {
  static final int MAX_COSMOSDB_RECORDS = 50
  private final def steps
  private final def jenkinsBuild
  private final def publisher
  private final boolean enabled
  private Set<String> reusable = [] as Set
  private boolean checked = false
  String sourceBuild

  BuildRecovery(steps, jenkinsBuild, publisher, boolean enabled = true) {
    this.steps = steps
    this.jenkinsBuild = jenkinsBuild
    this.publisher = publisher
    this.enabled = enabled
  }

  void checkPreviousBuild() {
    checked = true
    reusable.clear()
    sourceBuild = null
    if (!enabled) {
      steps.echo 'Build recovery: disabled; Cosmos DB not queried; running all steps'
      return
    }
    if (jenkinsBuild.previousBuild == null) {
      steps.echo 'Build recovery: no previous build; Cosmos DB not queried; running all steps'
      return
    }
    if (jenkinsBuild.previousBuild.result != 'FAILURE') {
      steps.echo "Build recovery: previous build #${jenkinsBuild.previousBuild.number} result is ${jenkinsBuild.previousBuild.result ?: 'not available'}; Cosmos DB not queried; running all steps"
      return
    }
    Map currentBuild = publisher.recoveryContext()
    if (!currentBuild.values().every { it }) {
      steps.echo 'Build recovery: identity is incomplete; running all steps'
      return
    }
    sourceBuild = jenkinsBuild.previousBuild.number.toString()
    try {
      steps.echo "Build recovery: querying Cosmos DB pipeline-metrics for job ${currentBuild.job_name}, product ${currentBuild.product}, component ${currentBuild.component}, branch ${currentBuild.branch_name}, build #${sourceBuild}"
      List<Map> records = readMetrics(currentBuild, sourceBuild)
      steps.echo "Build recovery: Cosmos DB returned ${records?.size() ?: 0} records for build #${sourceBuild}"
      if (records != null && records.size() < MAX_COSMOSDB_RECORDS) {
        records.findAll { it.event_type == 'step' && it.step_result == 'FAILURE' }.each { record ->
          steps.echo "Previous build #${sourceBuild}: ${record.current_step_name}=${record.step_result}"
        }
      }
      reusable = reusableSteps(records, currentBuild, sourceBuild)
      String rejection = rejectionReason(records, currentBuild, sourceBuild)
      steps.echo "Build recovery from #${sourceBuild}: ${reusable ? reusable.join(', ') : "no steps eligible; ${rejection ?: 'no completed steps that can be reused'}"}"
    } catch (Exception failure) {
      if (failure instanceof InterruptedException) {
        throw failure
      }
      reusable.clear()
      steps.echo "Build recovery unavailable (${failure.class.simpleName}); running all steps"
    }
  }

  void prepare(boolean imageExists = false) {
    if (!checked) {
      checkPreviousBuild()
    }
    // Skipping the whole group also skips the Docker build inside it.
    if (reusable.contains('static checks') && !imageExists) {
      reusable.remove('static checks')
      steps.echo 'Build recovery: image for this commit is not in ACR; running static checks'
    }
    if (sourceBuild) {
      steps.echo "Build recovery ready from #${sourceBuild}: ${reusable ? "skipping ${reusable.join(', ')}" : 'no steps will be skipped'}"
    }
  }

  boolean shouldSkip(String stage) {
    return enabled && stage == 'static checks' && reusable.contains(stage)
  }

  void recordSkip(String stage) {
    steps.echo "Skipping ${stage}: completed or reused in build #${sourceBuild} for the same commit"
    publisher.publish(stage, [event_type: 'step', step_result: 'SKIPPED', reused_from_build: sourceBuild])
  }

  @NonCPS
  static Set<String> reusableSteps(List<Map> records, Map currentBuild, String buildNumber) {
    if (rejectionReason(records, currentBuild, buildNumber) != null) {
      return [] as Set
    }
    def outcomes = records.findAll { it.event_type == 'step' }
    Set<String> eligible = [] as Set
    def reusable = { String stage ->
      def events = outcomes.findAll { it.current_step_name == stage }
      if (events.size() == 1 && events[0].step_result == 'SKIPPED') {
        def skipped = events[0]
        String reusedFrom = skipped.reused_from_build?.toString()
        return reusedFrom?.isInteger() && reusedFrom.toInteger() > 0 &&
          buildNumber.isInteger() && reusedFrom.toInteger() < buildNumber.toInteger() &&
          skipped.git_commit == currentBuild.git_commit && skipped.git_url == currentBuild.git_url
      }
      def executionIds = events.collect { it.step_execution_id }.unique()
      executionIds.size() == 1 && executionIds[0] && events.size() == 2 &&
        events.count { it.step_result == 'STARTED' } == 1 && events.count { it.step_result == 'SUCCESS' } == 1 &&
        events.every { it.git_commit == currentBuild.git_commit && it.git_url == currentBuild.git_url }
    }
    if (reusable('static checks')) {
      eligible.add('static checks')
    }
    return eligible
  }

  @NonCPS
  static String rejectionReason(List<Map> records, Map currentBuild, String buildNumber) {
    if (!currentBuild.values().every { it }) {
      return 'this build has no identifying details'
    }
    if (!records) {
      return "no metrics records found for build #${buildNumber}"
    }
    if (records.size() >= MAX_COSMOSDB_RECORDS) {
      return 'too many metrics records to evaluate'
    }
    if (records.any { it.attempt_id }) {
      return 'records use the retired retry-attempt format'
    }
    // Records published before checkout have no Git details yet.
    def mismatched = currentBuild.keySet().find { key ->
      records.any { record -> !(record[key] == currentBuild[key] || (record[key] == null && key in ['git_url', 'git_commit'])) }
    }
    if (records.any { it.build_number?.toString() != buildNumber }) {
      mismatched = 'build_number'
    }
    if (mismatched) {
      return "previous build ${mismatched} does not match this build"
    }
    def terminal = records.findAll { it.event_type == 'pipeline' && it.pipeline_result == 'FAILURE' }
    if (terminal.size() != 1) {
      return "expected one pipeline FAILURE record, found ${terminal.size()}"
    }
    if (terminal[0].git_commit != currentBuild.git_commit) {
      return 'previous pipeline record does not have the same Git commit'
    }
    return null
  }

  @NonCPS
  protected List<Map> readMetrics(Map currentBuild, String buildNumber) {
    def loader = Jenkins.get().pluginManager.uberClassLoader
    def cache = loader.loadClass('io.jenkins.plugins.azurecosmosdb.AzureCosmosDBCache')
    def client = cache.get('cosmos-connection', jenkinsBuild.rawBuild.parent)
    def sdkLoader = cache.classLoader
    def parameterClass = sdkLoader.loadClass('com.azure.cosmos.models.SqlParameter')
    def parameters = []
    ['product', 'component', 'branch_name', 'job_name'].each { key ->
      parameters.add(parameterClass.newInstance("@${key}".toString(), currentBuild[key]))
    }
    parameters.add(parameterClass.newInstance('@build_number', buildNumber))
    String queryText = "SELECT TOP ${MAX_COSMOSDB_RECORDS} * FROM c WHERE c.product = @product AND c.component = @component AND c.branch_name = @branch_name AND c.job_name = @job_name AND c.build_number = @build_number"
    def query = sdkLoader.loadClass('com.azure.cosmos.models.SqlQuerySpec').newInstance(queryText, parameters)
    def options = sdkLoader.loadClass('com.azure.cosmos.models.CosmosQueryRequestOptions').newInstance()
    String database = steps.env.PIPELINE_METRICS_DATABASE?.toString()?.trim() ?: CosmosDbTargetResolver.DEFAULT_DATABASE
    def container = client.getDatabase(database).getContainer('pipeline-metrics')
    List<Map> records = []
    def iterator = container.queryItems(query, options, Map.class).iterator()
    while (iterator.hasNext() && records.size() < MAX_COSMOSDB_RECORDS) {
      records.add(new LinkedHashMap(iterator.next()))
    }
    return records
  }
}