package uk.gov.hmcts.contino

class CommonPipelineConfig implements Serializable {
  boolean validationCheckEnabled = false

  String slackChannel

  Set<String> branchesToSyncWithMaster

  String expiryDate

}
