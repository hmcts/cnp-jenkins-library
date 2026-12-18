import uk.gov.hmcts.contino.AngularPipelineType
import uk.gov.hmcts.contino.DockerImage
import uk.gov.hmcts.contino.Environment
import uk.gov.hmcts.contino.MetricsPublisher
import uk.gov.hmcts.contino.NodePipelineType
import uk.gov.hmcts.contino.RubyPipelineType
import uk.gov.hmcts.contino.PipelineType
import uk.gov.hmcts.contino.ProjectBranch
import uk.gov.hmcts.contino.PythonPipelineType
import uk.gov.hmcts.contino.SpringBootPipelineType
import uk.gov.hmcts.contino.Subscription
import uk.gov.hmcts.contino.AppPipelineConfig
import uk.gov.hmcts.contino.AppPipelineDsl
import uk.gov.hmcts.contino.PipelineCallbacksConfig
import uk.gov.hmcts.contino.PipelineCallbacksRunner
import uk.gov.hmcts.pipeline.AKSSubscriptions
import uk.gov.hmcts.pipeline.AgentSelector
import uk.gov.hmcts.pipeline.TeamConfig
import uk.gov.hmcts.contino.GithubAPI
import uk.gov.hmcts.pipeline.DeprecationConfig
import uk.gov.hmcts.pipeline.LibraryBranchControls
import org.jenkinsci.plugins.workflow.steps.FlowInterruptedException

def call(type, String product, String component, Closure body) {

  def branch = new ProjectBranch(env.BRANCH_NAME)
  env.COMPONENT = component

  def deploymentNamespace = branch.deploymentNamespace()
  def deploymentProduct = deploymentNamespace ? "$deploymentNamespace-$product" : product

  def pipelineTypes = [
    java  : new SpringBootPipelineType(this, product, component),
    nodejs: new NodePipelineType(this, product, component),
    angular: new AngularPipelineType(this, product, component),
    ruby: new RubyPipelineType(this, product, component),
    python: new PythonPipelineType(this, product, component)
  ]

  Subscription subscription = new Subscription(env)
  AKSSubscriptions aksSubscriptions = new AKSSubscriptions(this)

  def pipelineType

  if (type instanceof PipelineType) {
    pipelineType = type
  } else {
    pipelineType = pipelineTypes.get(type)
  }

  assert pipelineType != null

  MetricsPublisher metricsPublisher = new MetricsPublisher(this, currentBuild, product, component)
  def pipelineConfig = new AppPipelineConfig()
  def callbacks = new PipelineCallbacksConfig()
  def callbacksRunner = new PipelineCallbacksRunner(callbacks)

  callbacks.registerAfterAll { stage ->
    metricsPublisher.publish(stage)
  }

  def dsl = new AppPipelineDsl(this, callbacks, pipelineConfig)
  body.delegate = dsl
  body.call() // register pipeline config

  withValidationCheck(pipelineConfig) {
    runPipeline(product, component, branch, deploymentProduct, pipelineType, subscription, aksSubscriptions, metricsPublisher, pipelineConfig, callbacksRunner, dsl)
  }
}

def runPipeline(product, component, branch, deploymentProduct, pipelineType, subscription, aksSubscriptions, metricsPublisher, pipelineConfig, callbacksRunner, dsl) {

  dsl.onStageFailure() {
    currentBuild.result = "FAILURE"
  }

  Environment environment = new Environment(env)
  def autoDeployTarget = autoDeployEnvironment()
  String primaryEnvironment = branch.isPrOrMergeQueue() ? environment.previewName : (autoDeployTarget?.environmentName ?: environment.nonProdName)

  def teamConfig = new TeamConfig(this).setTeamConfigEnv(product)
  String agentType = AgentSelector.labelForEnvironment(primaryEnvironment, env, product) ?: env.BUILD_AGENT_TYPE
  String nodeSelector = agentType ? "${agentType} && !nightly" : '!nightly'
  def libraryBranchAllowed = new LibraryBranchControls(this).isBranchAllowed(pipelineConfig)
  def slackChannel = env.BUILD_NOTICES_SLACK_CHANNEL

  try {
    retry(conditions: [agent()], count: 2) {
      node(nodeSelector) {
        timeoutWithMsg(time: 180, unit: 'MINUTES', action: 'pipeline') {
          def attemptFailed = false
          if (!libraryBranchAllowed) {
            currentBuild.result = "FAILURE"
            return
          }
          try {
            echo "Using ${agentType} as primary pipeline agent for ${primaryEnvironment}"
            // These values also drive withEnvironmentAgent's no-op path and Az.az()'s env MI config-dir selection.
            env.BUILD_AGENT_TYPE = agentType
            env.DEPLOYMENT_ENVIRONMENT = primaryEnvironment
            dockerAgentSetup()
            env.PATH = "$env.PATH:/usr/local/bin"

            def deployBeforeProd = { boolean enabled, parallelTracks ->
              if (enabled) {
                if (new ProjectBranch(env.BRANCH_NAME).isPreview()) {
                  stageWithEnvironmentAgent('Publish Helm chart', product, environment.previewName) {
                    helmPublish(
                      appPipelineConfig: pipelineConfig,
                      subscription: subscription.previewName,
                      environment: environment.previewName,
                      product: product,
                      component: component
                    )
                  }

                  sectionPromoteBuildToStage(
                    appPipelineConfig: pipelineConfig,
                    pipelineCallbacksRunner: callbacksRunner,
                    pipelineType: pipelineType,
                    subscription: subscription.previewName,
                    product: product,
                    component: component,
                    stage: DockerImage.DeploymentStage.PREVIEW,
                    environment: environment.previewName
                  )
                }

                handlePRDeployment(branch, aksSubscriptions, subscription, environment, pipelineConfig, callbacksRunner, pipelineType, product, component, parallelTracks)
                handleMasterAatDeployment(subscription, environment, aksSubscriptions, pipelineConfig, callbacksRunner, pipelineType, product, component, parallelTracks)
                onAutoDeployBranch { subscriptionName, environmentName, aksSubscription ->
                  handleAutoDeployBranch(subscriptionName, environmentName, aksSubscription, pipelineConfig, callbacksRunner, pipelineType, product, component)
                }

                onPreview {
                  sectionDeployToEnvironment(
                    appPipelineConfig: pipelineConfig,
                    pipelineCallbacksRunner: callbacksRunner,
                    pipelineType: pipelineType,
                    subscription: subscription.previewName,
                    environment: environment.previewName,
                    product: deploymentProduct,
                    component: component,
                    aksSubscription: aksSubscriptions.preview,
                    tfPlanOnly: false
                  )
                }
              } // end approvedDeploymentRepository
            }

            // sectionBuildAndTest runs the non-prod deployments itself, alongside the tests when the parallel
            // test track is on, so prod only starts once both tracks have passed.
            def deploymentEnabled = sectionBuildAndTest(
              appPipelineConfig: pipelineConfig,
              pipelineCallbacksRunner: callbacksRunner,
              builder: pipelineType.builder,
              subscription: branch.isPrOrMergeQueue() ? subscription.previewName : (autoDeployTarget?.subscriptionName ?: subscription.nonProdName),
              environment: primaryEnvironment,
              product: product,
              component: component,
              afterBuild: deployBeforeProd
            )

            if (deploymentEnabled) {
              handleMasterProdDeployment(subscription, environment, aksSubscriptions, pipelineConfig, callbacksRunner, pipelineType, product, component)
            }
          } catch (FlowInterruptedException err) {
            throw err
          } catch (err) {
            if (err.message != null && err.message.startsWith('AUTO_ABORT')) {
              currentBuild.result = 'ABORTED'
              metricsPublisher.publish(err.message)
              return
            }
            attemptFailed = true
            throw err
          } finally {
            if (attemptFailed || (currentBuild.result ?: currentBuild.currentResult) == 'FAILURE') {
              archiveBuildOutputs()
            }
            if (env.KEEP_DIR_FOR_DEBUGGING != "true") {
              deleteDir()
            }
          }
          notifyBuildFixed channel: slackChannel

          callbacksRunner.call('onSuccess')
          metricsPublisher.publish('Pipeline Succeeded')
        }
      }
    }
  } catch (FlowInterruptedException err) {
    currentBuild.result = err.result.toString()
    throw err
  } catch (err) {
    currentBuild.result = "FAILURE"
    notifyBuildFailure channel: slackChannel
    metricsPublisher.publish('Pipeline Failed')
    callbacksRunner.call('onFailure')
    throw err
  } finally {
      notifyPipelineDeprecations(slackChannel, metricsPublisher)
      if ((currentBuild.result ?: currentBuild.currentResult) == 'FAILURE') {
        queueBuildArchive(product: product, component: component)
      }
  }
}

void handlePRDeployment(branch, aksSubscriptions, subscription, environment, pipelineConfig, callbacksRunner, pipelineType, product, component, parallelTracks) {
    onPR {
      onTerraformChangeInPR(pipelineConfig) {
        // we always need a tf plan of aat (i.e. staging)
        sectionDeployToEnvironment(
          appPipelineConfig: pipelineConfig,
          pipelineCallbacksRunner: callbacksRunner,
          pipelineType: pipelineType,
          subscription: subscription.nonProdName,
          aksSubscription: aksSubscriptions.aat,
          environment: environment.nonProdName,
          product: product,
          component: component,
          tfPlanOnly: true
        )

        final String LABEL_NO_TF_PLAN_ON_PROD = "not-plan-on-prod"
        def githubApi = new GithubAPI(this)
        def targetBranch = githubApi.refreshPRCache() // e.g. demo, perftest, ithc, master, or non-standards
        def labelsCache = githubApi.refreshLabelCache()
        def topicsCache = githubApi.refreshTopicCache()
        def branchName = branch.branchName // e.g. PR-123
        def base_envs = ["demo", "perftest", "ithc"]

        println "labelsCache: ${labelsCache} \ntopicsCache: ${topicsCache}"
        // check if the PR has the label not-plan-on-prod
        boolean optOutTfPlanOnProdFound = githubApi.checkForLabel(branchName, LABEL_NO_TF_PLAN_ON_PROD)
        // check if the PR has the topic 'not-plan-on-prod' if it can not find the label `not-plan-on-prod`
        if (!optOutTfPlanOnProdFound) {
          optOutTfPlanOnProdFound = githubApi.checkForTopic(LABEL_NO_TF_PLAN_ON_PROD)
        }
        println "optOutTfPlanOnProdFound: " + optOutTfPlanOnProdFound.toString()

        // set the base environment to prod if the target branch is not in the list of base_envs
        // todo: need to find out if we need to deal with branches 'preview' and 'aat' for AksSubscriptions
        def base_env_name = targetBranch
        if (!base_envs.contains(targetBranch)) {
          base_env_name = "prod"
        }

        println "${branchName} being merged into: ${targetBranch}" + " base_env_name: " + base_env_name

        // deploy to environment, and run terraform plan against prod if the label/topic LABEL_NO_TF_PLAN_ON_PROD not found
        if (!optOutTfPlanOnProdFound) {
          println "Apply Terraform Plan against ${base_env_name}"
          sectionDeployToEnvironment(
            appPipelineConfig: pipelineConfig,
            pipelineCallbacksRunner: callbacksRunner,
            pipelineType: pipelineType,
            subscription: subscription."${base_env_name}Name",
            aksSubscription: aksSubscriptions."${base_env_name}",
            environment: environment."${base_env_name}Name",
            product: product,
            component: component,
            tfPlanOnly: true
          )
        } else {
          println "Skipping Terraform Plan against ${base_env_name} ... "
        }
      }

      sectionDeployToAKS(
        appPipelineConfig: pipelineConfig,
        pipelineCallbacksRunner: callbacksRunner,
        pipelineType: pipelineType,
        subscription: subscription.previewName,
        aksSubscription: aksSubscriptions.preview,
        environment: environment.previewName,
        product: product,
        component: component,
        parallelTracks: parallelTracks,
      )
    }
}

void handleMasterAatDeployment(subscription, environment, aksSubscriptions, pipelineConfig, callbacksRunner, pipelineType, product, component, parallelTracks) {
    onMaster {
      sectionDeployToEnvironment(
        appPipelineConfig: pipelineConfig,
        pipelineCallbacksRunner: callbacksRunner,
        pipelineType: pipelineType,
        subscription: subscription.nonProdName,
        aksSubscription: aksSubscriptions.aat,
        environment: environment.nonProdName,
        product: product,
        component: component,
        tfPlanOnly: false
      )

      highLevelDataSetup(
        appPipelineConfig: pipelineConfig,
        pipelineCallbacksRunner: callbacksRunner,
        builder: pipelineType.builder,
        environment: environment.nonProdName,
        product: product,
      )

      sectionDeployToAKS(
        appPipelineConfig: pipelineConfig,
        pipelineCallbacksRunner: callbacksRunner,
        pipelineType: pipelineType,
        subscription: subscription.nonProdName,
        aksSubscription: aksSubscriptions.aat,
        environment: environment.nonProdName,
        product: product,
        component: component,
        parallelTracks: parallelTracks,
      )

      stageWithAgent('Publish Helm chart', product) {
        callbacksRunner.callAround('Publish Helm chart') {
          helmPublish(
            appPipelineConfig: pipelineConfig,
            subscription: subscription.nonProdName,
            environment: environment.nonProdName,
            product: product,
            component: component
          )
        }
      }
    }
}

void handleMasterProdDeployment(subscription, environment, aksSubscriptions, pipelineConfig, callbacksRunner, pipelineType, product, component) {
    onMaster {
      sectionDeployToEnvironment(
        appPipelineConfig: pipelineConfig,
        pipelineCallbacksRunner: callbacksRunner,
        pipelineType: pipelineType,
        subscription: subscription.prodName,
        environment: environment.prodName,
        product: product,
        component: component,
        aksSubscription: aksSubscriptions.prod,
        tfPlanOnly: false
      )

      highLevelDataSetup(
        appPipelineConfig: pipelineConfig,
        pipelineCallbacksRunner: callbacksRunner,
        builder: pipelineType.builder,
        environment: environment.prodName,
        product: product,
      )

      sectionPromoteBuildToStage(
        appPipelineConfig: pipelineConfig,
        pipelineCallbacksRunner: callbacksRunner,
        pipelineType: pipelineType,
        subscription: subscription.nonProdName,
        product: product,
        component: component,
        stage: DockerImage.DeploymentStage.PROD,
        environment: environment.nonProdName
      )

      sectionSyncBranchesWithMaster(
        branchestoSync: pipelineConfig.branchesToSyncWithMaster,
        product: product
      )
    }
}

void handleAutoDeployBranch(subscriptionName, environmentName, aksSubscription, pipelineConfig, callbacksRunner, pipelineType, product, component) {
    highLevelDataSetup(
      appPipelineConfig: pipelineConfig,
      pipelineCallbacksRunner: callbacksRunner,
      builder: pipelineType.builder,
      environment: environmentName,
      product: product,
    )

    sectionDeployToEnvironment(
      appPipelineConfig: pipelineConfig,
      pipelineCallbacksRunner: callbacksRunner,
      pipelineType: pipelineType,
      subscription: subscriptionName,
      environment: environmentName,
      product: product,
      component: component,
      aksSubscription: aksSubscription,
      tfPlanOnly: false
    )

    if ((pipelineConfig.performanceTestStages || pipelineConfig.gatlingLoadTests) && environmentName in pipelineConfig.performanceTestEnvironments) {
      runPerformanceTests(environmentName, aksSubscription, subscriptionName, pipelineConfig, callbacksRunner, product, component)
    }
}

void runPerformanceTests(environmentName, aksSubscription, subscriptionName, pipelineConfig, callbacksRunner, product, component) {
    // Set aksUrl from TEST_URL for performance test stages
    def aksUrl = env.TEST_URL

    // Helper method to set test environment variables (only used within performance stages)
    def testEnv = { String testUrl, block ->
      def testEnvVariables = ["TEST_URL=${testUrl}","ENVIRONMENT_NAME=${environmentName}"]

      withEnv(testEnvVariables) {
        echo "Using TEST_URL: ${env.TEST_URL}"
        echo "Using ENVIRONMENT_NAME: ${env.ENVIRONMENT_NAME}"
        block.call()
      }
    }

    def pcr = callbacksRunner

    // Load performance test secrets once for all stages
    def perfKeyVaultUrl = "https://rpe-shared-perftest.vault.azure.net/"
    def perfSecrets = [
      [$class: 'AzureKeyVaultSecret', secretType: 'Secret', name: 'perf-synthetic-monitor-token', version: '', envVariable: 'PERF_SYNTHETIC_MONITOR_TOKEN'],
      [$class: 'AzureKeyVaultSecret', secretType: 'Secret', name: 'perf-metrics-token', version: '', envVariable: 'PERF_METRICS_TOKEN'],
      [$class: 'AzureKeyVaultSecret', secretType: 'Secret', name: 'perf-event-token', version: '', envVariable: 'PERF_EVENT_TOKEN'],
      [$class: 'AzureKeyVaultSecret', secretType: 'Secret', name: 'perf-synthetic-update-token', version: '', envVariable: 'PERF_SYNTHETIC_UPDATE_TOKEN']
    ]

    withAzureKeyvault(
      azureKeyVaultSecrets: perfSecrets,
      keyVaultURLOverride: perfKeyVaultUrl
    ) {
      // Stage 1: Dynatrace Setup
      // Run setup for any performance testing (synthetic or gatling) to ensure DT events/metrics are sent
      stageWithAgent("Dynatrace Performance Setup - ${environmentName}", product) {
        testEnv(aksUrl) {
          try {
            pcr.callAround("dynatracePerformanceSetup:${environmentName}") {
              timeoutWithMsg(time: 5, unit: 'MINUTES', action: "Dynatrace Performance Setup - ${environmentName}") {
                dynatracePerformanceSetup([
                  product: product,
                  component: component,
                  environment: environmentName,
                  testUrl: env.TEST_URL,
                  secrets: pipelineConfig.vaultSecrets,
                  configPath: pipelineConfig.performanceTestConfigPath
                ])
              }
            }
          } catch (err) {
            echo "Dynatrace setup failed: ${err.message}"
          }
        }
      }

      // Stage 2: Run performance tests in parallel or sequential
      def testStages = [:]

      if (pipelineConfig.performanceTestStages) {
        testStages['Dynatrace Synthetic Tests'] = {
          stageWithAgent("Dynatrace Synthetic Tests - ${environmentName}", product) {
            testEnv(aksUrl) {
              try {
                pcr.callAround("dynatraceSyntheticTest:${environmentName}") {
                  timeoutWithMsg(time: pipelineConfig.performanceTestStagesTimeout, unit: 'MINUTES', action: "Dynatrace Synthetic Tests - ${environmentName}") {
                    dynatraceSyntheticTest([
                      product: product,
                      component: component,
                      environment: environmentName,
                      testUrl: env.TEST_URL,
                      secrets: pipelineConfig.vaultSecrets,
                      configPath: pipelineConfig.performanceTestConfigPath,
                      performanceTestStagesEnabled: pipelineConfig.performanceTestStages,
                      gatlingLoadTestsEnabled: pipelineConfig.gatlingLoadTests
                    ])
                  }
                }
              } catch (err) {
                throw err
              }
            }
          }
        }
      }

      if (pipelineConfig.gatlingLoadTests) {
        testStages['Gatling Load Tests'] = {
          stageWithAgent("Gatling Load Tests - ${environmentName}", product) {
            testEnv(aksUrl) {
              try {
                pcr.callAround("gatlingLoadTests:${environmentName}") {
                  timeoutWithMsg(time: pipelineConfig.gatlingLoadTestTimeout, unit: 'MINUTES', action: "Gatling Load Tests - ${environmentName}") {
                    gatlingExternalLoadTest([
                      product: product,
                      component: component,
                      environment: environmentName,
                      subscription: subscriptionName,
                      gatlingRepo: pipelineConfig.gatlingRepo,
                      gatlingBranch: pipelineConfig.gatlingBranch,
                      gatlingSimulation: pipelineConfig.gatlingSimulation
                    ])
                  }
                }
              } catch (err) {
                throw err
              }
            }
          }
        }
      }

      if (testStages.size() > 1) {
        echo "Running Dynatrace Synthetic Tests and Gatling Load Tests in parallel..."
        parallel(testStages)
      } else if (testStages.size() == 1) {
        echo "Running single performance test stage..."
        testStages.values().first().call()
      }

      // Stage 3: Site Reliability Guardian Evaluation (if enabled)
      if (pipelineConfig.srgEvaluation) {
        stageWithAgent("Site Reliability Guardian Evaluation - ${environmentName}", product) {
          testEnv(aksUrl) {
            try {
              pcr.callAround("srgEvaluation:${environmentName}") {
                evaluateDynatraceSRG([
                  environment: environmentName,
                  srgServiceName: pipelineConfig.srgServiceName,
                  performanceTestStartTime: env.PERF_TEST_START_TIME,
                  performanceTestEndTime: env.PERF_TEST_END_TIME,
                  gatlingTestStartTime: env.GATLING_TEST_START_TIME,
                  gatlingTestEndTime: env.GATLING_TEST_END_TIME,
                  srgFailureBehavior: pipelineConfig.srgFailureBehavior,
                  product: product,
                  component: component
                ])
              }
            } catch (Exception e) {
              echo "SRG evaluation stage failed: ${e.message}"
              if (pipelineConfig.srgFailureBehavior == 'fail') {
                throw e
              }
            }
          }
        }
      }
    }
}
