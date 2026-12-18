package uk.gov.hmcts.pipeline

import uk.gov.hmcts.contino.ProjectBranch

class SonarProperties implements Serializable {
  static String get(steps) {
    def env = steps.env

    def branch = new ProjectBranch(env.BRANCH_NAME)
    if (branch.isMergeQueue()) {
      if (!env.GIT_COMMIT) {
        throw new IllegalStateException('GIT_COMMIT is required for merge queue Sonar analysis')
      }
      return """-Dsonar.branch.name=${env.BRANCH_NAME} \
      -Dsonar.scm.revision=${env.GIT_COMMIT}"""
    }

    if (branch.isPR()) {
      return """-Dsonar.pullrequest.key=${env.CHANGE_ID} \
      -Dsonar.pullrequest.base=${env.CHANGE_TARGET} \
      -Dsonar.pullrequest.branch=${env.CHANGE_BRANCH} \
      -Dsonar.pullrequest.provider=github"""
    } else {
      return ""
    }
  }
}
