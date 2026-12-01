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
    assertThat(workspaces.any { it.endsWith('@tests') }).isTrue()
  }

  protected void assertStageOrder(List<String> stages) {
    def seen = helper.callStack.findAll { it.methodName == 'stage' }.collect { it.args[0].toString() }
    def positions = stages.collect { seen.indexOf(it) }
    assertThat(positions).doesNotContain(-1)
    assertThat(positions).isSorted()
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
    assertStageOrder(['Promote Docker Image'])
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

class withJavaPipelineWithParallelTestTrackOnMasterTests extends ParallelTestTrackTests {
  final static jenkinsFile = "exampleJavaPipelineWithParallelTestTrack.jenkins"

  withJavaPipelineWithParallelTestTrackOnMasterTests() {
    super("master", jenkinsFile)
  }

  @Test
  void ProdDeploymentStartsAfterBothTracks() {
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

    stubBuilder.use {
      runScript("testResources/$jenkinsFile")
    }

    stubBuilder.expect.verify()
    assertTracksRanInParallel()

    def calls = helper.callStack
    int parallelIdx = calls.findIndexOf { it.methodName == 'parallel' && it.args[0] instanceof Map && it.args[0].containsKey('Build and deploy') }
    def publishIdx = calls.findIndexOf { it.methodName == 'stage' && it.args[0] == 'Publish Helm chart' }
    def prodIdx = calls.findIndexOf { it.methodName == 'sectionSyncBranchesWithMaster' }
    assertThat(publishIdx).isGreaterThan(parallelIdx)
    assertThat(prodIdx).isGreaterThan(publishIdx)
  }
}
