package uk.gov.hmcts.pipeline

import hudson.model.Result
import org.jenkinsci.plugins.workflow.steps.FlowInterruptedException
import spock.lang.Specification
import uk.gov.hmcts.contino.AppPipelineConfig
import uk.gov.hmcts.contino.AppPipelineDsl
import uk.gov.hmcts.contino.InfraPipelineConfig
import uk.gov.hmcts.contino.InfraPipelineDsl
import uk.gov.hmcts.contino.PipelineCallbacksConfig

class ValidationCheckTest extends Specification {
  def checks = []
  def build = [result: null, currentResult: 'SUCCESS']
  def env = [BRANCH_NAME: 'PR-23', BUILD_URL: 'https://jenkins.example/job/service/23/']
  def config = new AppPipelineConfig()
  boolean pluginAvailable = true

  def wrapper() {
    def script = new GroovyShell(new Binding([
      env: env, currentBuild: build,
      pluginActive: { String id, Closure body -> if (pluginAvailable) { body.call() } },
      publishChecks: { Map check -> checks << new LinkedHashMap(check) }
    ])).parse(new File('vars/withValidationCheck.groovy'))
    return [call: { Closure body -> script.call(config, body) }]
  }

  def setup() {
    new AppPipelineDsl(null, new PipelineCallbacksConfig(), config).publishValidationCheck()
  }

  def "default configuration disables validation regardless of the environment"() {
    given:
    config = new AppPipelineConfig()
    env.ENABLE_PIPELINE_VALIDATION = 'true'

    expect:
    wrapper().call { 'pipeline result' } == 'pipeline result'
    checks.empty
  }

  def "application and infrastructure DSLs can opt in without changing the environment"() {
    given:
    config = pipelineConfig
    def dsl = infrastructure ?
      new InfraPipelineDsl(null, new PipelineCallbacksConfig(), config) :
      new AppPipelineDsl(null, new PipelineCallbacksConfig(), config)

    when:
    dsl.publishValidationCheck()
    wrapper().call {}

    then:
    checks*.status == ['IN_PROGRESS', 'COMPLETED']
    checks.last().conclusion == 'SUCCESS'
    !env.containsKey('ENABLE_PIPELINE_VALIDATION')

    where:
    pipelineConfig             | infrastructure
    new AppPipelineConfig()    | false
    new InfraPipelineConfig()  | true
  }

  def "PR and queue builds publish in progress before work and success after all work"() {
    given:
    env.BRANCH_NAME = branchName

    when:
    def value = wrapper().call {
      assert checks*.status == ['IN_PROGRESS']
      assert !checks.any { it.conclusion == 'SUCCESS' }
      // No dependency on workspace metadata, CHANGE_ID, or another checkout's GIT_COMMIT.
      env.GIT_COMMIT = 'unrelated-checkout'
      return 'pipeline result'
    }

    then:
    value == 'pipeline result'
    checks*.name == ['continuous-integration/jenkins/validation'] * 2
    checks*.status == ['IN_PROGRESS', 'COMPLETED']
    checks.last().conclusion == 'SUCCESS'
    checks*.detailsURL == [env.BUILD_URL] * 2

    where:
    branchName << ['PR-23', 'gh-readonly-queue/master/pr-23-abc123', 'gh-readonly-queue/main/pr-23-abc123']
  }

  def "non-successful build results never publish success on normal return"() {
    when:
    wrapper().call { build.result = result }

    then:
    checks.last().conclusion == conclusion
    !checks.any { it.conclusion == 'SUCCESS' }

    where:
    result      | conclusion
    'FAILURE'   | 'FAILURE'
    'UNSTABLE'  | 'FAILURE'
    'ABORTED'   | 'CANCELED'
    'NOT_BUILT' | 'FAILURE'
  }

  def "exceptions including failures in final cleanup fail validation and propagate"() {
    given:
    def failure = new IllegalStateException('cleanup failed')

    when:
    wrapper().call {
      try { return 'stages passed' } finally { throw failure }
    }

    then:
    def caught = thrown(IllegalStateException)
    caught.is(failure)
    checks.last().conclusion == 'FAILURE'
  }

  def "aborts and timeouts cancel validation even before currentBuild is updated"() {
    given:
    def interruption = new FlowInterruptedException(Result.ABORTED, actualInterruption)

    when:
    wrapper().call { throw interruption }

    then:
    def caught = thrown(FlowInterruptedException)
    caught.is(interruption)
    checks.last().conclusion == 'CANCELED'
    !checks.any { it.conclusion == 'SUCCESS' }

    where:
    actualInterruption << [true, false]
  }

  def "ordinary branches and Jenkins without the Checks plugin retain their behavior"() {
    given:
    env.BRANCH_NAME = branchName
    pluginAvailable = available

    expect:
    wrapper().call { 'value' } == 'value'
    checks.empty

    where:
    branchName                                      | available
    'master'                                        | true
    'feature/test'                                  | true
    'gh-readonly-queue/develop/pr-23-abc123'          | true
    'PR-23'                                         | false
  }

  def "overlapping builds keep publication local to each build"() {
    given:
    def first = wrapper()
    def secondChecks = []
    def second = new GroovyShell(new Binding([
      env: [BRANCH_NAME: 'PR-24', BUILD_URL: 'https://jenkins.example/job/service/24/'],
      currentBuild: [result: 'UNSTABLE'],
      pluginActive: { String id, Closure body -> body.call() },
      publishChecks: { Map check -> secondChecks << new LinkedHashMap(check) }
    ])).parse(new File('vars/withValidationCheck.groovy'))

    when:
    first.call {
      second.call(config) {}
      assert checks*.status == ['IN_PROGRESS']
    }

    then:
    checks.last().conclusion == 'SUCCESS'
    secondChecks.last().conclusion == 'FAILURE'
    checks*.detailsURL.every { it.endsWith('/23/') }
    secondChecks*.detailsURL.every { it.endsWith('/24/') }
  }
}
