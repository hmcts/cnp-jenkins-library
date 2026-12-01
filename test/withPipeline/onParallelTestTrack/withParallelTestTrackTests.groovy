package withPipeline.onParallelTestTrack

import groovy.mock.interceptor.StubFor
import org.junit.Test
import uk.gov.hmcts.contino.GradleBuilder
import uk.gov.hmcts.contino.YarnBuilder
import withPipeline.BaseCnpPipelineTest

import static org.assertj.core.api.Assertions.assertThat

abstract class ParallelTestTrackTests extends BaseCnpPipelineTest {

  ParallelTestTrackTests(String branchName, String jenkinsFile) {
    super(branchName, jenkinsFile)
    helper.registerAllowedMethod("retry", [LinkedHashMap.class, Closure.class], { Map ignored, Closure body -> body.call() })
    def baseReadYaml = helper.allowedMethodCallbacks.find { it.key.name == "readYaml" }.value
    helper.registerAllowedMethod("readYaml", [Map.class], { Map c ->
      def parsed = baseReadYaml.call(c)
      return parsed ? parsed : [repositories: [[repo: "https://github.com/hmcts/cnp-plum-recipes-service.git", "deployment-enabled": true]]]
    })
    ["sectionDeployToEnvironment", "sectionDeployToAKS", "sectionPromoteBuildToStage", "highLevelDataSetup", "sectionSyncBranchesWithMaster"].each { name ->
      helper.registerAllowedMethod(name, [Map.class], {})
    }
  }

  protected void assertTracksRanInParallel() {
    def parallelCalls = helper.callStack.findAll { it.methodName == 'parallel' && it.args[0] instanceof Map && it.args[0].containsKey('Build and deploy') }
    assertThat(parallelCalls).hasSize(1)
    Map tracks = parallelCalls[0].args[0]
    assertThat(tracks.failFast).isEqualTo(true)
    assertThat(tracks.keySet()).contains('Unit tests and Sonar scan', 'Build and deploy')

    def workspaces = helper.callStack.findAll { it.methodName == 'ws' }.collect { it.args[0].toString() }
    assertThat(workspaces.any { it.endsWith('-tests') }).isTrue()
  }
}

class withJavaPipelineWithParallelTestTrackOnPreviewTests extends ParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrack.jenkins"

  withJavaPipelineWithParallelTestTrackOnPreviewTests() {
    super("PR-999", jenkinsFile)
  }

  @Test
  void PipelineRunsTestsAndDeploymentInParallel() {
    def stubBuilder = new StubFor(GradleBuilder)
    stubBuilder.demand.with {
      setupToolVersion(1) {}
      build(1) {}
      test(1) {}
      securityCheck(1) {}
      techStackMaintenance(1) {}
      sonarScan(1) {}
      checkContainerRuntimeVersion(1) {}
      smokeTest(0..1) {}
      e2eTest(0..1) {}
      functionalTest(0..1) {}
    }

    binding.getVariable('env').putAt('CHANGE_URL', 'http://github.com/some-repo/pr/16')
    binding.getVariable('env').putAt('CHANGE_TITLE', 'Some change')
    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    stubBuilder.expect.verify()
    assertTracksRanInParallel()
    assertThat(helper.callStack.any { it.methodName == 'stage' && it.args[0] == 'Promote Docker Image' }).isTrue()
  }
}

class withNodeJsPipelineWithParallelTestTrackOnPreviewTests extends ParallelTestTrackTests {
  final static jenkinsFile = "exampleNodeJsPipelineWithParallelTestTrack.jenkins"

  withNodeJsPipelineWithParallelTestTrackOnPreviewTests() {
    super("PR-999", jenkinsFile)
  }

  @Test
  void PipelineRunsTestsAndDeploymentInParallel() {
    def stubBuilder = new StubFor(YarnBuilder)
    stubBuilder.demand.with {
      setupToolVersion(1) {}
      build(1) {}
      test(1) {}
      securityCheck(1) {}
      techStackMaintenance(1) {}
      sonarScan(1) {}
      checkContainerRuntimeVersion(1) {}
      smokeTest(0..1) {}
      e2eTest(0..1) {}
      functionalTest(0..1) {}
    }

    binding.getVariable('env').putAt('CHANGE_URL', 'http://github.com/some-repo/pr/16')
    binding.getVariable('env').putAt('CHANGE_TITLE', 'Some change')
    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    stubBuilder.expect.verify()
    assertTracksRanInParallel()
  }
}

abstract class ReversedParallelTestTrackTests extends ParallelTestTrackTests {

  ReversedParallelTestTrackTests(String branchName, String jenkinsFile) {
    super(branchName, jenkinsFile)
    helper.registerAllowedMethod("parallel", [Map.class], { Map branches ->
      def failFast = branches.failFast
      branches.findAll { it.key != 'failFast' }.entrySet().toList().reverse().each { it.value.call() }
    })
  }

  protected StubFor stubGradleBuilder(int consumerTests = 0) {
    def stubBuilder = new StubFor(GradleBuilder)
    stubBuilder.demand.with {
      setupToolVersion(1) {}
      build(1) {}
      test(1) {}
      securityCheck(1) {}
      techStackMaintenance(1) {}
      sonarScan(1) {}
      checkContainerRuntimeVersion(1) {}
      runConsumerTests(consumerTests) { a, b -> }
      smokeTest(0..1) {}
      e2eTest(0..1) {}
      functionalTest(0..1) {}
    }
    return stubBuilder
  }

  protected int indexOf(Closure matcher, int from = 0) {
    def calls = helper.callStack
    for (int i = from; i < calls.size(); i++) {
      if (matcher(calls[i])) {
        return i
      }
    }
    return -1
  }

  protected int lastIndexOf(Closure matcher) {
    return helper.callStack.findLastIndexOf(matcher)
  }
}

class withJavaPipelineWithParallelTestTrackOnMasterTests extends ReversedParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrack.jenkins"

  withJavaPipelineWithParallelTestTrackOnMasterTests() {
    super("master", jenkinsFile)
  }

  @Test
  void ProdDeploymentWaitsForTestTrackAndStartsAfterRelease() {
    def stubBuilder = stubGradleBuilder()
    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    stubBuilder.expect.verify()
    assertTracksRanInParallel()

    int parallelIdx = indexOf { it.methodName == 'parallel' && it.args[0] instanceof Map && it.args[0].containsKey('Build and deploy') }
    int publishIdx = indexOf { it.methodName == 'stage' && it.args[0] == 'Publish Helm chart' }
    int sonarIdx = lastIndexOf { it.methodName == 'waitForQualityGate' || it.methodName == 'sonarScan' }
    int releaseIdx = indexOf { it.methodName == 'stage' && it.args[0] == 'Create release' }
    int prodIdx = indexOf { it.methodName == 'sectionSyncBranchesWithMaster' }
    int prodDeployIdx = lastIndexOf { it.methodName == 'sectionDeployToEnvironment' }

    // the reversed parallel runs the deploy track first, so AAT publishing precedes the tests
    assertThat(publishIdx).isGreaterThan(parallelIdx)
    assertThat(sonarIdx).isGreaterThan(publishIdx)
    assertThat(releaseIdx).isGreaterThan(sonarIdx)
    assertThat(prodDeployIdx).isGreaterThan(releaseIdx)
    assertThat(prodIdx).isGreaterThan(prodDeployIdx)
  }

  @Test
  void CreateReleaseIsNotOnTheBuildAndDeployTrack() {
    def stubBuilder = stubGradleBuilder()
    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    int releaseIdx = indexOf { it.methodName == 'stage' && it.args[0] == 'Create release' }
    int promoteIdx = indexOf { it.methodName == 'stage' && it.args[0] == 'Promote Docker Image' }
    int aatDeployIdx = indexOf { it.methodName == 'sectionDeployToAKS' }
    assertThat(releaseIdx).isGreaterThan(promoteIdx)
    assertThat(releaseIdx).isGreaterThan(aatDeployIdx)
  }
}

class withJavaPipelineWithParallelTestTrackAndPactOnMasterTests extends ReversedParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrackAndPact.jenkins"

  withJavaPipelineWithParallelTestTrackAndPactOnMasterTests() {
    super("master", jenkinsFile)
  }

  @Test
  void CanIDeployWaitsUntilConsumerPactsArePublished() {
    def doneAtDeploy = []
    helper.registerAllowedMethod("sectionDeployToAKS", [Map.class], { Map p ->
      doneAtDeploy << p.appPipelineConfig.pactConsumerTestsDone
    })
    def stubBuilder = stubGradleBuilder(1)
    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    stubBuilder.expect.verify()
    // the deploy track ran first, before the test track had published the pacts
    assertThat(doneAtDeploy).isNotEmpty()
    assertThat(doneAtDeploy.first()).isEqualTo(false)

    int pactIdx = indexOf { it.methodName == 'stage' && it.args[0] == 'Pact Consumer Verification' }
    int testIdx = indexOf { it.methodName == 'withSonarQubeEnv' }
    assertThat(pactIdx).isGreaterThanOrEqualTo(0)
    assertThat(pactIdx).isLessThan(testIdx)
  }
}
