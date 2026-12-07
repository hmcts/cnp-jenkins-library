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

  void setSecurityPassed() {
    securityStatus = PASSED
  }

  void setSecurityFailed() {
    securityStatus = FAILED
  }

  boolean isSecurityDone() {
    return securityStatus != PENDING
  }

  boolean hasSecurityFailed() {
    return securityStatus == FAILED
  }

  void setPactsPublished() {
    published = true
  }

  boolean hasPactsPublished() {
    return published
  }
}
