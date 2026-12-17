package withPipeline.onParallelTestTrack

import groovy.mock.interceptor.StubFor
import org.junit.After
import org.junit.Before
import org.junit.Test
import uk.gov.hmcts.contino.GradleBuilder
import uk.gov.hmcts.contino.YarnBuilder
import uk.gov.hmcts.pipeline.DeploymentControls
import withPipeline.BaseCnpPipelineTest

import static org.assertj.core.api.Assertions.assertThat

abstract class ParallelTestTrackTests extends BaseCnpPipelineTest {

  // The gate polls in Jenkins; here each wait is evaluated once and recorded.
  protected List gateChecks = []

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
    // Depending on test order, the pipeline gets the library loader's copy of the builder classes, whose
    // calls go through the helper's interceptor rather than StubFor. Registering the builder methods
    // makes them no-ops on that path too; otherwise the real YarnBuilder.setupToolVersion recurses forever.
    ["setupToolVersion", "build", "test", "securityCheck", "techStackMaintenance", "sonarScan",
     "smokeTest", "e2eTest", "functionalTest", "addVersionInfo"].each { name ->
      helper.registerAllowedMethod(name, [], {})
    }
    helper.registerAllowedMethod("checkContainerRuntimeVersion", [Object.class], {})
    helper.registerAllowedMethod("runConsumerTests", [String.class, String.class], {})
    helper.registerAllowedMethod("waitUntil", [Map.class, Closure.class], { Map ignored, Closure body -> gateChecks << body.call() })
  }

  // DeploymentControls caches the first deployment config it reads for the whole JVM. These tests
  // enable deployment, so the cache is cleared either side of them for the tests that don't.
  @Before
  void clearCachedDeploymentControlsBefore() {
    DeploymentControls.deploymentControls = null
  }

  @After
  void clearCachedDeploymentControlsAfter() {
    DeploymentControls.deploymentControls = null
  }

  protected void assertTracksRanInParallel(boolean expectedFailFast = true) {
    def parallelCalls = helper.callStack.findAll { it.methodName == 'parallel' && it.args[0] instanceof Map && it.args[0].containsKey('Build and deploy') }
    assertThat(parallelCalls).hasSize(1)
    Map tracks = parallelCalls[0].args[0]
    assertThat(tracks.failFast).isEqualTo(expectedFailFast)
    assertThat(tracks.keySet()).contains("Unit tests and Sonar scan", "Security Checks", "Build and deploy")

    def workspaces = helper.callStack.findAll { it.methodName == 'ws' }.collect { it.args[0].toString() }
    assertThat(workspaces.any { it.endsWith('-tests') }).isTrue()

    // Asserted from the pipeline steps rather than the stubbed builder, which StubFor doesn't always intercept
    // when the library classes come from another class loader.
    assertThat(helper.callStack.any { it.methodName == 'withSonarQubeEnv' }).isTrue()
    assertThat(helper.callStack.any { it.methodName == 'waitForQualityGate' }).isTrue()
  }

  protected List<String> stageNames() {
    return helper.callStack.findAll { it.methodName == "stage" }.collect { it.args[0].toString() }
  }

  // Pretends an earlier run of this commit promoted its image, as a split run whose tests failed after the
  // security checks passed does.
  protected void imageAlreadyPromoted(String commitTag) {
    def baseSh = helper.allowedMethodCallbacks.find { it.key.name == "sh" && it.key.args == [Map.class] }.value
    helper.registerAllowedMethod("sh", [Map.class], { Map m ->
      if (m.get('script')?.contains('acr repository show-tags')) {
        return "${commitTag}-abcdefg-${binding.getVariable('env').LAST_COMMIT_TIMESTAMP}"
      }
      return baseSh.call(m)
    })
    helper.registerAllowedMethod("when", [boolean, Closure.class], { boolean condition, Closure body ->
      if (condition) {
        body.call()
      }
    })
  }

  protected void assertRebuildRanTheTestsOnly(boolean expectedFailFast) {
    def skipEcho = helper.callStack.find { it.methodName == 'echo' && it.args[0].toString().contains('Checking if we should skip image build') }
    assertThat(skipEcho.args[0].toString()).contains('hasTag: true')

    def parallelCalls = helper.callStack.findAll { it.methodName == 'parallel' && it.args[0] instanceof Map && it.args[0].containsKey('Build and deploy') }
    assertThat(parallelCalls).hasSize(1)
    Map tracks = parallelCalls[0].args[0]
    assertThat(tracks.failFast).isEqualTo(expectedFailFast)
    assertThat(tracks.keySet()).contains("Unit tests and Sonar scan", "Build and deploy")
    assertThat(tracks.keySet()).doesNotContain("Security Checks")

    assertThat(helper.callStack.any { it.methodName == 'withSonarQubeEnv' }).isTrue()
    assertThat(helper.callStack.any { it.methodName == 'waitForQualityGate' }).isTrue()
    assertThat(stageNames()).contains('Unit tests and Sonar scan')
    assertThat(stageNames()).doesNotContain('Security Checks', 'Docker Build', 'Promote Docker Image')
  }

  protected StubFor looseBuilder(Class builderClass) {
    def stubBuilder = new StubFor(builderClass)
    stubBuilder.demand.with {
      setupToolVersion(0..2) {}
      addVersionInfo(0..2) {}
      build(0..2) {}
      test(0..2) {}
      securityCheck(0..2) {}
      techStackMaintenance(0..2) {}
      sonarScan(0..2) {}
      checkContainerRuntimeVersion(0..2) {}
      smokeTest(0..2) {}
      e2eTest(0..2) {}
      functionalTest(0..2) {}
    }
    return stubBuilder
  }

  protected void assertSplitStageLayout() {
    def stages = stageNames()
    assertThat(stages).doesNotContain("Static checks / Container build")
    assertThat(stages).contains("Security Checks", "Docker Build", "Tech Stack", "Unit tests and Sonar scan")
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
      setupToolVersion(0..2) {}
      addVersionInfo(0..2) {}
      build(0..2) {}
      test(0..2) {}
      securityCheck(0..2) {}
      techStackMaintenance(0..2) {}
      sonarScan(0..2) {}
      checkContainerRuntimeVersion(0..2) {}
      smokeTest(0..2) {}
      e2eTest(0..2) {}
      functionalTest(0..2) {}
    }

    binding.getVariable('env').putAt('CHANGE_URL', 'http://github.com/some-repo/pr/16')
    binding.getVariable('env').putAt('CHANGE_TITLE', 'Some change')
    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    stubBuilder.expect.verify()
    assertTracksRanInParallel()
    assertThat(helper.callStack.any { it.methodName == 'stage' && it.args[0] == 'Promote Docker Image' }).isTrue()
    assertSplitStageLayout()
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
      setupToolVersion(0..2) {}
      addVersionInfo(0..2) {}
      build(0..2) {}
      test(0..2) {}
      securityCheck(0..2) {}
      techStackMaintenance(0..2) {}
      sonarScan(0..2) {}
      checkContainerRuntimeVersion(0..2) {}
      smokeTest(0..2) {}
      e2eTest(0..2) {}
      functionalTest(0..2) {}
    }

    binding.getVariable('env').putAt('CHANGE_URL', 'http://github.com/some-repo/pr/16')
    binding.getVariable('env').putAt('CHANGE_TITLE', 'Some change')
    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    stubBuilder.expect.verify()
    assertTracksRanInParallel()
    assertSplitStageLayout()
  }
}

abstract class ReversedParallelTestTrackTests extends ParallelTestTrackTests {

  ReversedParallelTestTrackTests(String branchName, String jenkinsFile) {
    super(branchName, jenkinsFile)
    registerParallel(["Build and deploy", "Security Checks", "Unit tests and Sonar scan"])
  }

  protected void registerParallel(List<String> order) {
    helper.registerAllowedMethod("parallel", [Map.class], { Map branches ->
      def failures = []
      def names = branches.keySet().findAll { it != "failFast" }.sort { a, b -> order.indexOf(a) <=> order.indexOf(b) }
      names.collect { branches[it] }.each {
        try {
          it.call()
        } catch (err) {
          failures << err
        }
      }
      if (failures) {
        throw failures.first()
      }
    })
  }

  protected StubFor stubGradleBuilder() {
    def stubBuilder = new StubFor(GradleBuilder)
    stubBuilder.demand.with {
      setupToolVersion(0..2) {}
      addVersionInfo(0..2) {}
      build(0..2) {}
      test(0..2) {}
      securityCheck(0..2) {}
      techStackMaintenance(0..2) {}
      sonarScan(0..2) {}
      checkContainerRuntimeVersion(0..2) {}
      runConsumerTests(0..2) { a, b -> }
      smokeTest(0..2) {}
      e2eTest(0..2) {}
      functionalTest(0..2) {}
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
    assertTracksRanInParallel(false)
    assertSplitStageLayout()

    int parallelIdx = indexOf { it.methodName == 'parallel' && it.args[0] instanceof Map && it.args[0].containsKey('Build and deploy') }
    int publishIdx = indexOf { it.methodName == 'stage' && it.args[0] == 'Publish Helm chart' }
    int sonarIdx = lastIndexOf { it.methodName == 'waitForQualityGate' }
    int releaseIdx = indexOf { it.methodName == 'stage' && it.args[0] == 'Create release' }
    int prodIdx = indexOf { it.methodName == 'sectionSyncBranchesWithMaster' }
    int prodDeployIdx = lastIndexOf { it.methodName == 'sectionDeployToEnvironment' }

    // the deploy track ran first: its docker build did not wait for the security checks, and it reached the gate pending
    def stages = stageNames()
    assertThat(stages.indexOf("Docker Build")).isLessThan(stages.indexOf("Security Checks"))
    assertThat(stages.indexOf("Security Checks")).isLessThan(stages.indexOf("Tech Stack"))
    assertThat(gateChecks.first()).isEqualTo(false)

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
      doneAtDeploy << p.parallelTracks.hasPactsPublished()
    })
    def stubBuilder = stubGradleBuilder()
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

class withJavaPipelineWithParallelTestTrackFailureOnMasterTests extends ReversedParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrack.jenkins"

  withJavaPipelineWithParallelTestTrackFailureOnMasterTests() {
    super("master", jenkinsFile)
  }

  @Test
  void FailedTestTrackStopsReleaseAndProdButNotAat() {
    helper.registerAllowedMethod("waitForQualityGate", { [status: 'ERROR'] })
    helper.registerAllowedMethod("error", [String.class], { String msg -> throw new RuntimeException(msg) })

    def stubBuilder = stubGradleBuilder()
    boolean failed = false
    stubBuilder.use {
      try {
        runScript("testResources/$jenkinsFile")
      } catch (Exception ignored) {
        failed = true
      }
    }

    assertThat(failed).isTrue()
    assertThat(indexOf { it.methodName == 'sectionDeployToAKS' }).isGreaterThanOrEqualTo(0)
    assertThat(stageNames()).doesNotContain('Create release')
    assertThat(indexOf { it.methodName == 'sectionSyncBranchesWithMaster' }).isEqualTo(-1)
  }
}

class withJavaPipelineWithParallelTestTrackRetryTests extends ReversedParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrackAndPact.jenkins"

  withJavaPipelineWithParallelTestTrackRetryTests() {
    super("master", jenkinsFile)
  }

  @Test
  void PactFlagLeftFalseByAnAttemptDoesNotLeakIntoARetry() {
    def doneAtDeploy = []
    int attempt = 0
    helper.registerAllowedMethod("sectionDeployToAKS", [Map.class], { Map p ->
      doneAtDeploy << p.parallelTracks?.hasPactsPublished()
      // the retry does not split, so it has no tracks to wait on
      p.appPipelineConfig.onlyDeploy = true
    })
    helper.registerAllowedMethod("retry", [LinkedHashMap.class, Closure.class], { Map ignored, Closure body ->
      body.call()
      body.call()
    })
    // first attempt: only the deploy track runs, leaving the flag false
    helper.registerAllowedMethod("parallel", [Map.class], { Map branches ->
      if (branches.containsKey("Build and deploy")) {
        attempt++
        branches["Build and deploy"].call()
      }
    })

    def stubBuilder = stubGradleBuilder()
    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    assertThat(attempt).isEqualTo(1)
    assertThat(doneAtDeploy).containsExactly(false, null)
  }
}

class withJavaPipelineWithParallelTestTrackSecurityFailureOnMasterTests extends ReversedParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrack.jenkins"

  withJavaPipelineWithParallelTestTrackSecurityFailureOnMasterTests() {
    super("master", jenkinsFile)
    registerParallel(["Security Checks", "Unit tests and Sonar scan", "Build and deploy"])
    helper.registerAllowedMethod("securityCheck", [], { throw new RuntimeException("vulnerabilities") })
    helper.registerAllowedMethod("error", [String.class], { String msg -> throw new RuntimeException(msg) })
  }

  @Test
  void FailedSecurityChecksStopPromotionAndDeployment() {
    def stubBuilder = new StubFor(GradleBuilder)
    stubBuilder.demand.with {
      setupToolVersion(0..2) {}
      addVersionInfo(0..2) {}
      build(0..2) {}
      test(0..2) {}
      securityCheck(0..2) { throw new RuntimeException("vulnerabilities") }
      techStackMaintenance(0..2) {}
      sonarScan(0..2) {}
      checkContainerRuntimeVersion(0..2) {}
      runConsumerTests(0..2) { a, b -> }
    }

    boolean failed = false
    stubBuilder.use {
      try {
        runScript("testResources/$jenkinsFile")
      } catch (Exception ignored) {
        failed = true
      }
    }

    assertThat(failed).isTrue()
    def stages = stageNames()
    assertThat(stages).contains('Docker Build')
    assertThat(stages).doesNotContain('Tech Stack', 'Promote Docker Image', 'Create release')
    assertThat(gateChecks).containsExactly(true)
    assertThat(indexOf { it.methodName == 'sectionDeployToAKS' }).isEqualTo(-1)
    assertThat(indexOf { it.methodName == 'sectionSyncBranchesWithMaster' }).isEqualTo(-1)
  }
}

class withJavaPipelineWithParallelTestTrackRebuildOnPreviewTests extends ParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrack.jenkins"

  withJavaPipelineWithParallelTestTrackRebuildOnPreviewTests() {
    super("PR-999", jenkinsFile)
  }

  @Test
  void RebuildOfACommitWhoseImageWasPromotedStillRunsTheTests() {
    imageAlreadyPromoted("pr-999")
    binding.getVariable('env').putAt('CHANGE_URL', 'http://github.com/some-repo/pr/16')
    binding.getVariable('env').putAt('CHANGE_TITLE', 'Some change')

    looseBuilder(GradleBuilder).use {
      runScript("testResources/$jenkinsFile")
    }

    assertRebuildRanTheTestsOnly(true)
  }
}

class withNodeJsPipelineWithParallelTestTrackRebuildOnPreviewTests extends ParallelTestTrackTests {
  final static jenkinsFile = "exampleNodeJsPipelineWithParallelTestTrack.jenkins"

  withNodeJsPipelineWithParallelTestTrackRebuildOnPreviewTests() {
    super("PR-999", jenkinsFile)
  }

  @Test
  void RebuildOfACommitWhoseImageWasPromotedStillRunsTheTests() {
    imageAlreadyPromoted("pr-999")
    binding.getVariable('env').putAt('CHANGE_URL', 'http://github.com/some-repo/pr/16')
    binding.getVariable('env').putAt('CHANGE_TITLE', 'Some change')

    looseBuilder(YarnBuilder).use {
      runScript("testResources/$jenkinsFile")
    }

    assertRebuildRanTheTestsOnly(true)
  }
}

class withJavaPipelineWithParallelTestTrackRebuildOnMasterTests extends ReversedParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrack.jenkins"

  withJavaPipelineWithParallelTestTrackRebuildOnMasterTests() {
    super("master", jenkinsFile)
  }

  @Test
  void RebuildOfACommitWhoseImageWasPromotedRunsTheTestsBeforeProd() {
    imageAlreadyPromoted("staging")

    looseBuilder(GradleBuilder).use {
      runScript("testResources/$jenkinsFile")
    }

    assertRebuildRanTheTestsOnly(false)
    // the deploy track runs first here, so prod coming after the quality gate means it waited for the tests
    int sonarIdx = lastIndexOf { it.methodName == 'waitForQualityGate' }
    int prodIdx = lastIndexOf { it.methodName == 'sectionDeployToEnvironment' }
    assertThat(prodIdx).isGreaterThan(sonarIdx)
  }
}
