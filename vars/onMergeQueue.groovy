import uk.gov.hmcts.contino.ProjectBranch

/**
 * onMergeQueue
 *
 * Runs the block of code if the current branch is a supported merge queue branch.
 *
 * onMergeQueue {
 *   ...
 * }
 */
def call(block) {
  if (new ProjectBranch(env.BRANCH_NAME).isMergeQueue()) {
    return block.call()
  }
}
