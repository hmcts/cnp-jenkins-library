package withPipeline

import hudson.model.Result
import org.jenkinsci.plugins.workflow.steps.FlowInterruptedException
import org.junit.Before
import org.junit.Test
import uk.gov.hmcts.contino.MockJenkins
import uk.gov.hmcts.contino.MockJenkinsPlugin
import uk.gov.hmcts.contino.MockJenkinsPluginManager

import static org.assertj.core.api.Assertions.assertThat

class withValidationCheckTests extends BaseCnpPipelineTest {
  def checks = []

  withValidationCheckTests() {
    super('PR-23', 'exampleJavaPipelineWithValidationCheck.jenkins')
  }

  @Before
  void registerValidationSteps() {
    binding.setVariable('Jenkins', [instance: new MockJenkins(new MockJenkinsPluginManager([
      new MockJenkinsPlugin('github-checks', true)
    ] as MockJenkinsPlugin[]))])
    binding.getVariable('env').BUILD_URL = 'https://jenkins.example/job/service/23/'
    helper.registerAllowedMethod('publishChecks', [Map], { Map check ->
      if (check.conclusion == 'SUCCESS') {
        assert helper.callStack*.methodName.contains('notifyPipelineDeprecations')
      }
      checks << new LinkedHashMap(check)
    })
    helper.registerAllowedMethod('retry', [LinkedHashMap, Closure], { _, body -> body.call() })
    helper.registerAllowedMethod('node', [String, Closure], { _, body -> body.call() })
    helper.registerAllowedMethod('timeout', [Map, Closure], { _, body -> body.call() })
    helper.registerAllowedMethod('sectionBuildAndTest', [Map], { Map args ->
      assert checks*.status == ['IN_PROGRESS']
      return false
    })

  }

  @Test
  void publishesNoValidationCheckByDefault() {
    helper.registerAllowedMethod('sectionBuildAndTest', [Map], { Map args -> false })
    runScript('testResources/exampleJavaPipeline.jenkins')
    assertThat(checks).isEmpty()
  }

  @Test
  void completesValidationAfterTheEntireApplicationLifecycle() {
    runScript('testResources/exampleJavaPipelineWithValidationCheck.jenkins')
    assertThat(checks*.status).containsExactly('IN_PROGRESS', 'COMPLETED')
    assertThat(checks.last().conclusion).isEqualTo('SUCCESS')
  }

  @Test
  void validatesMergeQueuesWithoutPrMetadata() {
    binding.getVariable('env').BRANCH_NAME = 'gh-readonly-queue/master/pr-23-abc123'
    binding.getVariable('env').remove('CHANGE_ID')
    runScript('testResources/exampleJavaPipelineWithValidationCheck.jenkins')
    assertThat(checks.last().conclusion).isEqualTo('SUCCESS')
  }

  @Test
  void failsValidationForPipelineFailure() {
    helper.registerAllowedMethod('sectionBuildAndTest', [Map], { throw new IllegalStateException('build failed') })
    try {
      runScript('testResources/exampleJavaPipelineWithValidationCheck.jenkins')
      assert false: 'Expected build failure'
    } catch (IllegalStateException expected) {
      assertThat(expected.message).isEqualTo('build failed')
    }
    assertThat(checks.last().conclusion).isEqualTo('FAILURE')
  }

  @Test
  void cancelsValidationForAbortedPipeline() {
    def interruption = new FlowInterruptedException(Result.ABORTED, true)
    helper.registerAllowedMethod('sectionBuildAndTest', [Map], { throw interruption })
    try {
      runScript('testResources/exampleJavaPipelineWithValidationCheck.jenkins')
      assert false: 'Expected interruption'
    } catch (FlowInterruptedException expected) {
      assertThat(expected).isSameAs(interruption)
    }
    assertThat(checks.last().conclusion).isEqualTo('CANCELED')
  }

  @Test
  void setupFailureCannotLeaveSuccessfulValidation() {
    helper.registerAllowedMethod('httpRequest', [LinkedHashMap], { throw new IllegalStateException('setup failed') })
    try {
      runScript('testResources/exampleJavaPipelineWithValidationCheck.jenkins')
      assert false: 'Expected setup failure'
    } catch (IllegalStateException expected) {
      assertThat(expected.message).isEqualTo('setup failed')
    }
    assertThat(checks.last().conclusion).isEqualTo('FAILURE')
  }
}
