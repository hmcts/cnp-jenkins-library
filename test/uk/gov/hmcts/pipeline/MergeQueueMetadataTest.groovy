package uk.gov.hmcts.pipeline

import spock.lang.Specification

class MergeQueueMetadataTest extends Specification {
  def "queue Sonar analysis targets the queue branch and checked out commit without PR metadata"() {
    given:
    def steps = [env: [BRANCH_NAME: branchName, GIT_COMMIT: 'abcdef0123456789abcdef0123456789abcdef01']]

    expect:
    SonarProperties.get(steps).tokenize() == [
      "-Dsonar.branch.name=${branchName}".toString(),
      '-Dsonar.scm.revision=abcdef0123456789abcdef0123456789abcdef01'
    ]

    where:
    branchName << ['gh-readonly-queue/master/pr-23-abc123', 'gh-readonly-queue/main/pr-23-abc123']
  }

  def "queue Sonar analysis requires the checked out commit"() {
    when:
    SonarProperties.get([env: [BRANCH_NAME: 'gh-readonly-queue/master/pr-23-abc123']])

    then:
    def exception = thrown(IllegalStateException)
    exception.message == 'GIT_COMMIT is required for merge queue Sonar analysis'
  }

  def "ordinary branches retain their existing Sonar arguments"() {
    expect:
    SonarProperties.get([env: [BRANCH_NAME: branchName]]) == ''

    where:
    branchName << ['master', 'main', 'preview', 'feature/test']
  }

  def "PR Sonar analysis retains its PR number"() {
    expect:
    SonarProperties.get([env: [BRANCH_NAME: 'PR-23', CHANGE_ID: '23',
                              CHANGE_TARGET: 'master', CHANGE_BRANCH: 'feature']])
      .contains('-Dsonar.pullrequest.key=23')
  }

  def "PR and merge queue wrappers run shared work once for eligible branches"() {
    given:
    def shell = new GroovyShell(new Binding([env: [BRANCH_NAME: branchName]]))
    def prScript = shell.parse(new File('vars/onPR.groovy'))
    def queueScript = shell.parse(new File('vars/onMergeQueue.groovy'))
    int calls = 0
    def work = { calls++ }

    when:
    prScript.call(work)
    queueScript.call(work)

    then:
    calls == expected

    where:
    branchName                                | expected
    'PR-23'                                   | 1
    'gh-readonly-queue/master/pr-23-abc123'     | 1
    'gh-readonly-queue/main/pr-23-abc123'       | 1
    'master'                                  | 0
    'feature/test'                            | 0
  }

  def "PR metadata wrappers skip queue builds without CHANGE variables"() {
    given:
    def script = new GroovyShell(new Binding([env: [BRANCH_NAME: branchName]]))
      .parse(new File("vars/${wrapper}.groovy"))
    boolean called = false

    when:
    script.call { called = true }

    then:
    !called

    where:
    wrapper     | branchName
    'onPR'      | 'gh-readonly-queue/master/pr-23-abc123'
    'onPR'      | 'gh-readonly-queue/main/pr-23-abc123'
    'onPreview' | 'gh-readonly-queue/master/pr-23-abc123'
    'onPreview' | 'gh-readonly-queue/main/pr-23-abc123'
  }
}
