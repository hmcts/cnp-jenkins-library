import uk.gov.hmcts.contino.ProjectBranch
import org.jenkinsci.plugins.workflow.steps.FlowInterruptedException

/**
 * Publishes an additional whole-pipeline check, without changing SCM notifications
 * or the check context used by stage/test publishers.
 */
def call(config, Closure body) {
  boolean enabled = false
  if (config.validationCheckEnabled && env.BRANCH_NAME && new ProjectBranch(env.BRANCH_NAME).isPrOrMergeQueue()) {
    pluginActive('github-checks') {
      enabled = true
    }
  }
  if (!enabled) {
    return body.call()
  }

  // publishChecks uses this Run's SCMRevisionAction and GitHub App credentials.
  // Its check-run ID is stored on this Run, so other builds cannot update it.
  // Do not use withChecks: its inherited context would rename stage/test checks.
  def check = [name: 'continuous-integration/jenkins/validation', detailsURL: env.BUILD_URL]
  publishChecks(check + [status: 'IN_PROGRESS'])

  String conclusion = 'FAILURE'
  try {
    def value = body.call()
    def result = currentBuild.result ?: currentBuild.currentResult ?: 'SUCCESS'
    conclusion = result == 'SUCCESS' ? 'SUCCESS' : (result == 'ABORTED' ? 'CANCELED' : 'FAILURE')
    return value
  } catch (FlowInterruptedException interruption) {
    conclusion = interruption.result.toString() == 'ABORTED' ? 'CANCELED' : 'FAILURE'
    throw interruption
  } finally {
    publishChecks(check + [status: 'COMPLETED', conclusion: conclusion])
  }
}
