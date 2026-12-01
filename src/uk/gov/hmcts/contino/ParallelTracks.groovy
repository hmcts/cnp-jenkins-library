package uk.gov.hmcts.contino

/**
 * State shared by the tracks of one parallel test track run: whether the security checks have finished and
 * whether the consumer pacts the deploy track's can-i-deploy check needs have been published. A new instance
 * is created for every pipeline attempt, so nothing carries over a retry.
 */
class ParallelTracks implements Serializable {

  private static final String PENDING = 'pending'
  private static final String PASSED = 'passed'
  private static final String FAILED = 'failed'

  private String securityStatus = PENDING
  private boolean published

  ParallelTracks(boolean pactsToPublish) {
    this.published = !pactsToPublish
  }

  void securityPassed() {
    securityStatus = PASSED
  }

  void securityFailed() {
    securityStatus = FAILED
  }

  boolean isSecurityDone() {
    return securityStatus != PENDING
  }

  boolean didSecurityFail() {
    return securityStatus == FAILED
  }

  void pactsPublished() {
    published = true
  }

  boolean arePactsPublished() {
    return published
  }
}
