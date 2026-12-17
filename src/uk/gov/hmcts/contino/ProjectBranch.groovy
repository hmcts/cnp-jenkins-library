package uk.gov.hmcts.contino

class ProjectBranch implements Serializable {

  String branchName

  ProjectBranch(String branchName) {
    this.branchName = Objects.requireNonNull(branchName)
  }

  boolean isMaster() {
    branchName == 'master'
  }

  boolean isPreview() {
    branchName == 'preview'
  }

  boolean isPR() {
    branchName.startsWith('PR')
  }

  boolean isPrOrMergeQueue() {
    isPR() || isMergeQueue()
  }

  boolean isMergeQueue() {
    branchName.startsWith('gh-readonly-queue/master/') ||
      branchName.startsWith('gh-readonly-queue/main/')
  }

  boolean isDemo() {
    branchName == 'demo'
  }

  boolean isPerftest() {
    branchName == 'perftest'
  }

  boolean isIthc() {
    branchName == 'ithc'
  }

  String deploymentNamespace() {
    // lowercase because some Azure resource names require lowercase
    return (isPrOrMergeQueue()) ? branchName.toLowerCase().replaceAll('/', '-') : ""
  }

  String imageTag() {
    if (isPrOrMergeQueue()) {
      return branchName.toLowerCase().replaceAll('/', '-')
    }
    return (branchName == 'master') ? 'staging' : this.branchName.replaceAll('/', '-')
  }

}
