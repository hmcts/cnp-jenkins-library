package uk.gov.hmcts.contino

abstract class CommonPipelineDsl implements Serializable {
  def final callbacks
  def final config
  def final steps

  CommonPipelineDsl(steps, callbacks, config) {
    this.callbacks = callbacks
    this.config = config
    this.steps = steps
  }

  // Publish the pipeline outcome to GitHub; this does not add validation steps.
  void publishValidationCheck() {
    config.validationCheckEnabled = true
  }

  void afterCheckout(Closure body) {
    after('checkout', body)
  }

  void before(String stage, Closure body) {
    callbacks.registerBefore(stage, body)
  }

  void after(String stage, Closure body) {
    callbacks.registerAfter(stage, body)
  }

  void afterSuccess(String stage, Closure body) {
    callbacks.registerAfter(stage, 'success', body)
  }

  void afterFailure(String stage, Closure body) {
    callbacks.registerAfter(stage, 'failure', body)
  }

  void afterAlways(String stage, Closure body) {
    callbacks.registerAfter(stage, 'always', body)
  }

  void onStageFailure(Closure body) {
    callbacks.registerOnStageFailure(body)
  }

  void onFailure(Closure body) {
    callbacks.registerOnFailure(body)
  }

  void onSuccess(Closure body) {
    callbacks.registerOnSuccess(body)
  }

  void enableSlackNotifications(String slackChannel) {
    config.slackChannel = slackChannel
    steps.env.BUILD_NOTICE_SLACK_CHANNEL = slackChannel
  }

  void syncBranchesWithMaster(List<String> branches) {
    config.branchesToSyncWithMaster = branches
  }

  void expires(String expiresAfter) {
    config.expiryDate = expiresAfter
  }

  void alwaysTerraformPlanOnPR(boolean always = true) {
    config.alwaysTerraformPlanOnPR = always
  }
}
