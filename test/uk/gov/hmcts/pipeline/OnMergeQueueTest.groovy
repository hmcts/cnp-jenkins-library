package uk.gov.hmcts.pipeline

import spock.lang.Specification

class OnMergeQueueTest extends Specification {
  def "runs the block and returns its result only for supported merge queues"() {
    given:
    def script = new GroovyShell(new Binding([env: [BRANCH_NAME: branchName]]))
      .parse(new File('vars/onMergeQueue.groovy'))
    int calls = 0

    when:
    def result = script.call {
      calls++
      return 'queue result'
    }

    then:
    calls == expectedCalls
    result == expectedResult

    where:
    branchName                                     | expectedCalls | expectedResult
    'gh-readonly-queue/master/pr-23-abc123'          | 1             | 'queue result'
    'gh-readonly-queue/main/pr-23-abc123'            | 1             | 'queue result'
    'PR-23'                                        | 0             | null
    'master'                                       | 0             | null
    'main'                                         | 0             | null
    'feature/test'                                 | 0             | null
    'gh-readonly-queue/develop/pr-23-abc123'         | 0             | null
    'gh-readonly-queue/master-other/pr-23-abc123'    | 0             | null
  }
}
