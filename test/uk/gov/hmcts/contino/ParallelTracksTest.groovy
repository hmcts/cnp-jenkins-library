package uk.gov.hmcts.contino

import spock.lang.Specification

class ParallelTracksTest extends Specification {

  def "security is pending until a result is recorded"() {
    given:
      def tracks = new ParallelTracks(false)
    expect:
      !tracks.isSecurityDone()
      !tracks.didSecurityFail()
  }

  def "security passing is done and not failed"() {
    given:
      def tracks = new ParallelTracks(false)
    when:
      tracks.securityPassed()
    then:
      tracks.isSecurityDone()
      !tracks.didSecurityFail()
  }

  def "security failing is done and failed"() {
    given:
      def tracks = new ParallelTracks(false)
    when:
      tracks.securityFailed()
    then:
      tracks.isSecurityDone()
      tracks.didSecurityFail()
  }

  def "pacts to publish are unpublished until marked"() {
    given:
      def tracks = new ParallelTracks(true)
    expect:
      !tracks.arePactsPublished()
    when:
      tracks.pactsPublished()
    then:
      tracks.arePactsPublished()
  }

  def "nothing to publish counts as published"() {
    expect:
      new ParallelTracks(false).arePactsPublished()
  }

  def "instances do not share state"() {
    given:
      def first = new ParallelTracks(true)
      def second = new ParallelTracks(true)
    when:
      first.pactsPublished()
      first.securityFailed()
    then:
      !second.arePactsPublished()
      !second.isSecurityDone()
  }
}
