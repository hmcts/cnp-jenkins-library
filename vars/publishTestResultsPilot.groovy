import com.cloudbees.groovy.cps.NonCPS
import groovy.json.JsonOutput
import org.jenkinsci.plugins.workflow.steps.FlowInterruptedException
import uk.gov.hmcts.contino.DocumentPublisher

import java.security.MessageDigest

def call(Map params = [:]) {
  if (params.enabled != true || env.PROD_SUBSCRIPTION_NAME != 'sandbox') {
    return delivery('disabled')
  }

  try {
    def publisher = new DocumentPublisher(this, params)
    String database = publisher.cosmosDbTargetResolver.databaseName()
    if (database != 'jenkins') return delivery('disabled')
    if (params.containsKey('dryRun') && !(params.dryRun instanceof Boolean)) return delivery('invalid')

    def filename = 'test-results.json'
    int byteLimit = 64 * 1024
    def files = findFiles(glob: filename)
    if (!files || files[0].directory) return delivery('missing')
    if (files[0].length > byteLimit) return delivery('over-budget')

    def report = readJSON(file: filename, returnPojo: true)
    if (!validReport(report) || !(env.BUILD_URL ==~ /https:\/\/sandbox-build\.hmcts\.net\/job\/(?:[A-Za-z0-9._%~-]+\/)+[0-9]+\//)) {
      return delivery('invalid')
    }

    String id = runKey(report)
    def envelope = [id: id, _partitionKey: id, build_url: env.BUILD_URL, stage_timestamp: publisher.getBuildInfo().stage_timestamp,
                    (filename): report]
    def json = JsonOutput.toJson(envelope)
    int bytes = json.getBytes('UTF-8').length
    if (bytes > byteLimit) return delivery('over-budget')

    if (params.dryRun == true) {
      echo "Test results pilot validated: 1 document, ${report.attempts.size()} attempts, ${bytes} bytes. No write requested."
      return 'validated'
    }
    publisher.publishDocument(database, 'test-results-pilot', json)
    echo "Test results pilot published: 1 document, ${report.attempts.size()} attempts, ${bytes} bytes."
    return 'published'
  } catch (FlowInterruptedException interrupted) {
    throw interrupted
  } catch (Exception ignored) {
    // SDK errors can contain the document or credentials.
    return delivery('failed')
  }
}

private String delivery(String status) {
  echo "Test results pilot delivery: ${status}."
  status
}

@NonCPS
private static boolean validReport(def report) {
  if (!(report instanceof Map) || report.keySet() != ['schema_version', 'repository', 'run_id', 'project', 'source_kind', 'complete', 'attempts'] as Set) return false
  if (!(report.schema_version instanceof Integer) || report.schema_version != 1 ||
      report.repository != 'rpx-xui-manage-organisations' || !(report.project in ['api', 'node-api']) ||
      !(report.source_kind in ['jenkins', 'synthetic', 'local']) || !(report.run_id instanceof String) ||
      !(report.run_id ==~ /[A-Za-z0-9][A-Za-z0-9._-]{0,127}/) ||
      report.complete != true || !(report.attempts instanceof List) || report.attempts.isEmpty() ||
      (report.source_kind == 'jenkins' && report.project != 'node-api')) return false

  def nextRetry = [:]
  return report.attempts.every { attempt ->
    if (!(attempt instanceof Map) || attempt.keySet() != ['test_key', 'retry', 'status', 'duration_ms'] as Set) return false
    if (!(attempt.test_key instanceof String) || !(attempt.test_key ==~ /(?:[a-f0-9]{16}|[a-f0-9]{64})/) ||
        !(attempt.status in ['passed', 'failed', 'timedOut', 'skipped', 'interrupted']) ||
        !(attempt.duration_ms instanceof Integer || attempt.duration_ms instanceof Long) || attempt.duration_ms < 0 ||
        !(attempt.retry instanceof Integer) || attempt.retry != (nextRetry[attempt.test_key] ?: 0)) return false
    nextRetry[attempt.test_key] = attempt.retry + 1
    true
  }
}

@NonCPS
private static String runKey(Map report) {
  def identity = JsonOutput.toJson([report.repository, report.project, report.source_kind, report.run_id])
  MessageDigest.getInstance('SHA-256').digest(identity.getBytes('UTF-8')).encodeHex().toString()
}
