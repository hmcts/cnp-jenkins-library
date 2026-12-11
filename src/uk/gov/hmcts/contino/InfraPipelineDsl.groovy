package uk.gov.hmcts.contino

class InfraPipelineDsl extends CommonPipelineDsl implements Serializable {

  def final config
  def final steps

  InfraPipelineDsl(steps, callbacks, config) {
    super(steps, callbacks, config)
    this.config = config
    this.steps = steps
  }

  void additionalPlanEnvironments(String... environments) {
    def supported = ['aat', 'prod', 'demo', 'preview', 'perftest', 'ithc', 'stg', 'test', 'dev']
    if (environments == null || environments.any { !supported.contains(it) }) {
      throw new IllegalArgumentException("additionalPlanEnvironments accepts only: ${supported.join(', ')}")
    }
    config.additionalPlanEnvironments = environments.toList().unique()
  }

}
