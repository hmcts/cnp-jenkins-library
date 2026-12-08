import com.lesfurets.jenkins.unit.BasePipelineTest
import groovy.json.JsonSlurperClassic
import groovy.json.JsonOutput
import hudson.model.Result
import org.jenkinsci.plugins.workflow.steps.FlowInterruptedException
import org.junit.Before
import org.junit.Test

import static org.junit.Assert.*

class publishTestResultsPilotTest extends BasePipelineTest {
  def step
  def metadata = [[length: 350L]]
  def report
  def writes = []
  def messages = []
  def failure
  def params = [enabled: true, product: 'crumble', component: 'frontend', environment: 'sandbox']

  @Before
  void setUp() {
    super.setUp()
    binding.setVariable('env', [PROD_SUBSCRIPTION_NAME: 'sandbox', PIPELINE_METRICS_DATABASE: 'jenkins',
                               BUILD_URL: 'https://sandbox-build.hmcts.net/job/Plum/4/'])
    binding.setVariable('currentBuild', [result: 'FAILURE'])
    report = [schema_version: 1, repository: 'rpx-xui-manage-organisations', project: 'node-api',
              source_kind: 'synthetic', run_id: 'control-04', complete: true, attempts: [
              [test_key: '1111111111111111', retry: 0, status: 'failed', duration_ms: 9],
              [test_key: '1111111111111111', retry: 1, status: 'passed', duration_ms: 3]]]
    helper.registerAllowedMethod('findFiles', [Map], { args ->
      assert args.glob == 'test-results.json'
      metadata
    })
    helper.registerAllowedMethod('readJSON', [Map], { args ->
      assert args == [file: 'test-results.json', returnPojo: true]
      report
    })
    helper.registerAllowedMethod('azureCosmosDBCreateDocument', [Map], { args ->
      if (failure) throw failure
      writes << args
    })
    helper.registerAllowedMethod('echo', [String], { message -> messages << message })
    step = loadScript('vars/publishTestResultsPilot.groovy')
  }

  @Test void optInAndSandboxAreRequired() {
    assertEquals('disabled', step.call([:]))
    assertEquals('disabled', step.call([enabled: 'true']))
    binding.env.PIPELINE_METRICS_DATABASE = 'sds-jenkins'
    assertEquals('disabled', step.call(params))
    binding.env.PIPELINE_METRICS_DATABASE = 'jenkins'
    binding.env.PROD_SUBSCRIPTION_NAME = 'prod'
    assertEquals('disabled', step.call(params))
    assertFalse(helper.callStack.any { it.methodName in ['findFiles','readJSON','azureCosmosDBCreateDocument'] })
  }

  @Test void publishesOneReplayableSanitisedDocumentIncludingAllAttempts() {
    assertEquals('published', step.call(params))
    assertEquals('published', step.call(params))
    assertEquals(2, writes.size())
    def documents = writes.collect { new JsonSlurperClassic().parseText(it.document) }
    assertEquals('test-results-pilot', writes[0].container)
    assertEquals('cosmos-connection', writes[0].credentialsId)
    assertEquals('jenkins', writes[0].database)
    assertEquals(['id', '_partitionKey', 'build_url', 'stage_timestamp', 'test-results.json'] as Set, documents[0].keySet())
    assertEquals(report, documents[0]['test-results.json'])
    assertEquals(binding.env.BUILD_URL, documents[0].build_url)
    assertNotNull(documents[0].stage_timestamp)
    assertTrue(documents[0].id ==~ /[a-f0-9]{64}/)
    assertEquals(documents[0].id, documents[0]._partitionKey)
    assertEquals(documents[0].id, documents[1].id)
    report.run_id = 'another-run'
    step.call(params)
    assertNotEquals(documents[0].id, new JsonSlurperClassic().parseText(writes[2].document).id)
    assertEquals('FAILURE', binding.currentBuild.result)
  }

  @Test void missingAndOversizedInputsDoNotPublish() {
    metadata = []
    assertEquals('missing', step.call(params))
    metadata = [[length: 65_537L]]
    assertEquals('over-budget', step.call(params))
    assertFalse(helper.callStack.any { it.methodName == 'readJSON' })
    assertTrue(writes.isEmpty())
  }

  @Test void finalUtf8EnvelopeIsBounded() {
    report.attempts = []
    while (JsonOutput.toJson(report).getBytes('UTF-8').length < 65_400) {
      int index = report.attempts.size()
      report.attempts << [test_key: String.format('%016x', index), retry: 0, status: 'passed', duration_ms: 2]
    }
    metadata = [[length: JsonOutput.toJson(report).getBytes('UTF-8').length]]
    assertTrue(metadata[0].length <= 64 * 1024)
    assertEquals('over-budget', step.call(params))
    assertTrue(writes.isEmpty())
  }

  @Test void rejectsRawFieldsAndInvalidAttempts() {
    report.attempts[0].title = 'private example'
    assertEquals('invalid', step.call(params))
    report.attempts[0].remove('title')
    report.attempts[1].retry = 2
    assertEquals('invalid', step.call(params))
    assertTrue(writes.isEmpty())
    assertFalse(messages.join(' ').contains('private example'))
  }

  @Test void dryRunValidatesAndMeasuresWithoutWriting() {
    assertEquals('validated', step.call(params + [dryRun: true]))
    assertTrue(messages.any { it.contains('bytes') })
    assertTrue(writes.isEmpty())
  }

  @Test void incompleteEmptyOrMislabelledJenkinsReportsAreRejected() {
    report.complete = false
    assertEquals('invalid', step.call(params))
    report.complete = true
    def attempts = report.attempts
    report.attempts = []
    assertEquals('invalid', step.call(params))
    report.attempts = attempts
    report.source_kind = 'jenkins'
    report.project = 'api'
    assertEquals('invalid', step.call(params))
    report.project = 'node-api'
    binding.env.BUILD_URL = 'https://example.com/job/other/4/'
    assertEquals('invalid', step.call(params))
    assertTrue(writes.isEmpty())
  }

  @Test void publishFailureIsVisibleAndLeavesBuildResultAlone() {
    failure = new RuntimeException('private response body')
    assertEquals('failed', step.call(params))
    assertTrue(messages.any { it.contains('failed') })
    assertFalse(messages.join(' ').contains('private response body'))
    assertEquals('FAILURE', binding.currentBuild.result)
  }

  @Test void cancellationPropagates() {
    failure = new FlowInterruptedException(Result.ABORTED, true)
    try {
      step.call(params)
      fail('expected cancellation')
    } catch (FlowInterruptedException interrupted) {
      assertSame(failure, interrupted)
    }
  }
}
