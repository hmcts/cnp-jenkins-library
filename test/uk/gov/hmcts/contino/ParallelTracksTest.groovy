package uk.gov.hmcts.contino

import spock.lang.Specification

class ParallelTracksTest extends Specification {

  def "security is pending until a result is recorded"() {
    given:
      def tracks = new ParallelTracks(false)
    expect:
      !tracks.isSecurityDone()
      !tracks.hasSecurityFailed()
  }

  def "security passing is done and not failed"() {
    given:
      def tracks = new ParallelTracks(false)
    when:
      tracks.setSecurityPassed()
    then:
      tracks.isSecurityDone()
      !tracks.hasSecurityFailed()
  }

  def "security failing is done and failed"() {
    given:
      def tracks = new ParallelTracks(false)
    when:
      tracks.setSecurityFailed()
    then:
      tracks.isSecurityDone()
      tracks.hasSecurityFailed()
  }

  def "pacts to publish are unpublished until marked"() {
    given:
      def tracks = new ParallelTracks(true)
    expect:
      !tracks.hasPactsPublished()
    when:
      tracks.setPactsPublished()
    then:
      tracks.hasPactsPublished()
  }

  def "nothing to publish counts as published"() {
    expect:
      new ParallelTracks(false).hasPactsPublished()
  }

  def "instances do not share state"() {
    given:
      def first = new ParallelTracks(true)
      def second = new ParallelTracks(true)
    when:
      first.setPactsPublished()
      first.setSecurityFailed()
    then:
      !second.hasPactsPublished()
      !second.isSecurityDone()
  }
}
