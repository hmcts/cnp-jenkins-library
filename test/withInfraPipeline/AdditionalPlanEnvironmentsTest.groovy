package withInfraPipeline

import org.junit.Test
import uk.gov.hmcts.contino.MockJenkins
import uk.gov.hmcts.contino.MockJenkinsPlugin
import uk.gov.hmcts.contino.MockJenkinsPluginManager
import withPipeline.BaseCnpPipelineTest
import static org.junit.Assert.*

class AdditionalPlanEnvironmentsTest extends BaseCnpPipelineTest {
  List<Map> builds = []
  String target = 'master'
  boolean optOut = false

  AdditionalPlanEnvironmentsTest() {
    super('PR-123', 'exampleInfraPipeline.jenkins')
    helper.registerAllowedMethod('sectionInfraBuild', [Map.class], { Map args -> builds << args })
    helper.registerAllowedMethod('httpRequest', [LinkedHashMap.class], { Map args ->
      if (args.url.contains('/pulls/')) return [status: 200, content: '{"base":{"ref":"' + target + '"}}']
      if (args.url.endsWith('/labels')) return [status: 200, content: optOut ? '[{"name":"not-plan-on-prod"}]' : '[]']
      if (args.url.endsWith('/topics')) return [status: 200, content: '{"names":[]}']
      if (args.url.endsWith('/team-config.yml')) return uk.gov.hmcts.pipeline.TeamConfigTest.response
      if (args.url == new uk.gov.hmcts.pipeline.LibraryBranchControls(null).getConfigRepoUrl().toString()) return withPipeline.LibraryBranchAllowlistTest.response
      return withPipeline.DefaultHttpResponseTest.response
    })
    helper.registerAllowedMethod('notifyPipelineDeprecations', [Object.class, uk.gov.hmcts.contino.MetricsPublisher.class], { a, b -> })
    helper.registerAllowedMethod('sectionSyncBranchesWithMaster', [Map.class], { Map args -> })
  }

  void runPipeline(Closure config) {
    // Keep team/allowlist setup in the shared harness; only external build sections are intercepted.
    binding.setVariable('pipelineBody', config)
    runScript('testResources/additionalPlanEnvironments.jenkins')
  }

  @Test void validationCanBeEnabledInInfrastructureConfiguration() {
    binding.setVariable('Jenkins', [instance: new MockJenkins(new MockJenkinsPluginManager([
      new MockJenkinsPlugin('github-checks', true)
    ] as MockJenkinsPlugin[]))])
    def checks = []
    helper.registerAllowedMethod('publishChecks', [Map.class], { Map check ->
      checks << new LinkedHashMap(check)
    })

    runPipeline { publishValidationCheck() }

    assertEquals(['IN_PROGRESS', 'COMPLETED'], checks*.status)
    assertEquals('SUCCESS', checks.last().conclusion)
    assertFalse(binding.env.containsKey('ENABLE_PIPELINE_VALIDATION'))
  }

  @Test void defaultPlansUnchanged() {
    runPipeline { }
    assertEquals(['aat', 'prod'], builds*.environment)
  }

  @Test void addsPlansWithCorrectSubscriptionsAndRemovesDuplicates() {
    binding.env.ITHC_SUBSCRIPTION_NAME = 'custom-qa'
    binding.env.ITHC_ENVIRONMENT_NAME = 'custom-ithc'
    runPipeline { additionalPlanEnvironments('ithc', 'demo', 'ithc', 'aat', 'prod'); expires('3000-01-01') }
    assertEquals(['aat', 'prod', 'custom-ithc', 'demo'], builds*.environment)
    assertEquals(['nonprod', 'prod', 'custom-qa', 'nonprod'], builds*.subscription)
    assertTrue(builds.every { it.planOnly == true && it.component == 'component' && it.product == 'product' })
    assertEquals('3000-01-01', builds.last().expires)
    assertNotNull(builds.last().pipelineCallbacksRunner)
  }

  @Test void singleTargetDoesNotDuplicateDefaultTarget() {
    target = 'ithc'
    runPipeline { additionalPlanEnvironments('ithc') }
    assertEquals(['aat', 'ithc'], builds*.environment)
  }

  @Test void explicitProdPlanRunsDespiteAutomaticOptOut() {
    optOut = true
    runPipeline { additionalPlanEnvironments('prod') }
    assertEquals(['aat', 'prod'], builds*.environment)
  }

  @Test void extraPlansOnlyRunOnPRs() {
    ['master', 'demo'].each { branch ->
      binding.env.BRANCH_NAME = branch
      builds.clear()
      runPipeline { additionalPlanEnvironments('ithc') }
      assertEquals(branch == 'master' ? ['aat', 'prod'] : ['demo'], builds*.environment)
      assertFalse(builds.any { it.planOnly })
    }
  }

  @Test void invalidNamesFailBeforeBuilding() {
    ['', 'unknown', null].each { name ->
      try {
        runPipeline { additionalPlanEnvironments(name as String) }
        fail('Expected invalid environment to be rejected')
      } catch (IllegalArgumentException expected) {
        assertTrue(expected.message.contains('additionalPlanEnvironments'))
      }
    }
    assertTrue(builds.empty)
  }
}
