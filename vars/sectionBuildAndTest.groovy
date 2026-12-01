#!groovy
import uk.gov.hmcts.contino.Builder
import uk.gov.hmcts.contino.PipelineCallbacksRunner
import uk.gov.hmcts.contino.AppPipelineConfig
import uk.gov.hmcts.contino.DockerImage
import uk.gov.hmcts.contino.ProjectBranch
import uk.gov.hmcts.contino.azure.Acr
import uk.gov.hmcts.contino.GithubAPI
import uk.gov.hmcts.contino.GradleAPI
import uk.gov.hmcts.pipeline.DeploymentControls

def call(params) {

  PipelineCallbacksRunner pcr = params.pipelineCallbacksRunner
  AppPipelineConfig config = params.appPipelineConfig
  def builder = params.builder
  def afterBuild = params.afterBuild

  def subscription = params.subscription
  def environment = params.environment
  def product = params.product
  def component = params.component
  def acr
  def dockerImage
  def projectBranch
  def imageRegistry
  def gradleAPI = new GradleAPI(this)
  boolean noSkipImgBuild = true
  boolean deploymentEnabled = false

  stageWithAgent('Checkout', product) {
    checkoutScm(pipelineCallbacksRunner: pcr)

    // This needs to be initialised after the checkoutScm as it relies on env.GIT_URL which is not populated until after checkout
    deploymentEnabled = new DeploymentControls(this).isDeployEnabled(env.GIT_URL, config)
    withAcrClient(subscription) {
      projectBranch = new ProjectBranch(env.BRANCH_NAME)
      imageRegistry = env.TEAM_CONTAINER_REGISTRY ?: env.REGISTRY_NAME
      acr = new Acr(this, subscription, imageRegistry, env.REGISTRY_RESOURCE_GROUP, env.REGISTRY_SUBSCRIPTION)
      dockerImage = new DockerImage(product, component, acr, projectBranch.imageTag(), env.GIT_COMMIT, env.LAST_COMMIT_TIMESTAMP)
      boolean hasTag = acr.hasTag(dockerImage)
      boolean envOverrideForSkip = env.NO_SKIP_IMG_BUILD?.trim()?.toLowerCase() == 'true'
      noSkipImgBuild = envOverrideForSkip || !hasTag
      echo("Checking if we should skip image build, tag: ${projectBranch.imageTag()}, git commit: ${env.GIT_COMMIT}, timestamp: ${env.LAST_COMMIT_TIMESTAMP}, hasTag: ${hasTag}, hasOverride: ${envOverrideForSkip}, result: ${!noSkipImgBuild}")
    }
    builder.setupToolVersion()
  }
  boolean dockerFileExists = fileExists('Dockerfile')
  warnAboutJitpackRemoval(product: product, component: component)

  def unitTestsAndSonar = {
    pcr.callAround('test') {
      timeoutWithMsg(time: 40, unit: 'MINUTES', action: 'test') {
        withAcrClient(subscription){
          acr.login()
          builder.test()
        }
      }
    }

    pcr.callAround('sonarscan') {
      pluginActive('sonar') {
        withSonarQubeEnv("SonarQube") {
          builder.sonarScan()
        }

        timeoutWithMsg(time: 30, unit: 'MINUTES', action: 'Sonar Scan') {
          def qg = waitForQualityGate()
          if (qg.status != 'OK') {
            error "Pipeline aborted due to quality gate failure: ${qg.status}"
          }
        }
      }
    }
  }

  def createRelease = {
    if (config.releaseOnMerge) {
      onMaster {
        stageWithAgent("Create release", product) {
          if (fileExists('build.gradle')) {
            String gradleVersion = gradleAPI.resolveGradleVersion()
            if (!gradleVersion) {
              echo('Skipping GitHub release creation: unable to resolve Gradle version')
              return
            }

            GithubAPI githubAPI = new GithubAPI(this)
            String project = githubAPI.currentProject()
            String latestReleaseVersion = githubAPI.getLatestReleaseVersion(project)

            if (latestReleaseVersion && gradleAPI.compareReleaseVersions(gradleVersion, latestReleaseVersion) <= 0) {
              echo("Skipping GitHub release creation: ${gradleVersion} is not greater than latest release ${latestReleaseVersion}")
              return
            }

            githubAPI.createGitHubRelease(project, gradleVersion, env.GIT_COMMIT)
          }
        }
      }
    }
  }

  def promoteDockerImage = {
    if (noSkipImgBuild && deploymentEnabled) {
      stageWithAgent("Promote Docker Image", product) {
        if (dockerFileExists) {
          def deploymentStage = DockerImage.DeploymentStage.STAGING
          def isOnPreview = new ProjectBranch(env.BRANCH_NAME).isPreview()
          if (isOnPreview) {
            deploymentStage = DockerImage.DeploymentStage.PREVIEW
          }
          onPR {
            deploymentStage = DockerImage.DeploymentStage.PR
          }
          withAcrClient(subscription) {
            acr.retagForStage(deploymentStage, dockerImage)
            acr.purgeOldTags(deploymentStage, dockerImage)
          }
        }
      }
    }
  }

  def pactConsumerVerification = {
    if (config.pactBrokerEnabled && config.pactConsumerTestsEnabled && !config.onlyDeploy) {
      stageWithAgent("Pact Consumer Verification", product) {
        timeoutWithMsg(time: 20, unit: 'MINUTES', action: 'Pact Consumer Verification') {
          def version = env.GIT_COMMIT.length() > 7 ? env.GIT_COMMIT.substring(0, 7) : env.GIT_COMMIT
          def isOnMaster = new ProjectBranch(env.BRANCH_NAME).isMaster()

          env.PACT_BRANCH_NAME = isOnMaster ? env.BRANCH_NAME : env.CHANGE_BRANCH
          env.PACT_BROKER_URL = env.PACT_BROKER_URL ?: 'https://pact-broker.platform.hmcts.net'
          env.PACT_BROKER_SCHEME = env.PACT_BROKER_SCHEME ?: 'https'
          env.PACT_BROKER_PORT = env.PACT_BROKER_PORT ?: '443'

          /*
        * These instructions have to be kept in order
        */
          pcr.callAround('pact-consumer-tests') {
            builder.runConsumerTests(env.PACT_BROKER_URL, version)
          }
        }
      }
    }
  }

  // Runs in its own workspace so its Gradle build can't block the build-and-deploy track. The name has no "@",
  // which Docker Compose rejects in the project name it derives from the directory.
  // Pact consumer tests go first because the track's can-i-deploy check waits for the published pacts.
  def testTrack = {
    stageWithAgent('Unit tests and Sonar scan', product) {
      ws("${env.WORKSPACE}-tests") {
        try {
          deleteDir()
          checkout scm
          def runTests = {
            pactConsumerVerification()
            config.pactConsumerTestsDone = true
            unitTestsAndSonar()
          }
          if (fileExists('yarn.lock')) {
            withBuildCache(config, false) {
              runTests()
            }
          } else {
            runTests()
          }
        } catch (err) {
          archiveBuildOutputs()
          throw err
        } finally {
          deleteDir()
        }
      }
    }
  }

  boolean testTrackSplit = false
  boolean afterBuildDone = false

  stage('ACR Migration Check') {
    warnAboutOldAcrReferences(env.GIT_URL ?: 'unknown')
  }

  onPathToLive {
    withEnvironmentAgent(environment, product) {
      stageWithAgent("Build", product) {
        onPR {
          if (config.deployableApp) {
            enforceChartVersionBumped product: product, component: component
            warnAboutAADIdentityPreviewHack product: product, component: component
          }
        }
        
        // always build master and demo as we currently do not deploy an image there
        boolean envSub = autoDeployEnvironment() != null
        when(noSkipImgBuild || projectBranch.isMaster() || envSub) {
          pcr.callAround('build') {
            withBuildCache(config) {
              timeoutWithMsg(time: 15, unit: 'MINUTES', action: 'build') {
                builder.build()
              }
            }
          }
        }
      }

      def branches = [failFast: false]
      if (!config.parallelTestTrack) {
        branches["Unit tests and Sonar scan"] = unitTestsAndSonar
      }
      branches["Security Checks"] = {
        pcr.callAround('securitychecks') {
          builder.securityCheck()
        }
      }
      branches["Tech Stack"] = {
        pcr.callAround('techstack') {
          builder.techStackMaintenance()
        }
      }

      if (dockerFileExists) {
        branches["Docker Build"] = {
          withAcrClient(subscription) {
            def acbTemplateFilePath = 'acb.tpl.yaml'

            pcr.callAround('dockerbuild') {
              // temporary whilst we have dual acr push enabled
              timeoutWithMsg(time: 80, unit: 'MINUTES', action: 'Docker build') {
                if (!fileExists('.dockerignore')) {
                  writeFile file: '.dockerignore', text: libraryResource('uk/gov/hmcts/.dockerignore_build')
                } else {
                  writeFile file: '.dockerignore_build', text: libraryResource('uk/gov/hmcts/.dockerignore_build')
                  sh script: """
                        # in case anyone doesn't have a trailing new line in their file
                        printf '\r\n' >> .dockerignore
                        cat .dockerignore_build >> .dockerignore
                      """
                }
                def buildArgs = projectBranch.isPR() ? " --build-arg DEV_MODE=true" : ""
                if (fileExists(acbTemplateFilePath)) {
                  acr.runWithTemplate(acbTemplateFilePath, dockerImage)
                } else {
                  acr.build(dockerImage, buildArgs)
                }
                builder.checkContainerRuntimeVersion(dockerImage)
              }
            }
          }
        }
      }

      onMaster {
        if (config.dockerTestBuild && fileExists('build.gradle') && dockerFileExists) {
          branches["Docker Test Build"] = {
            withAcrClient(subscription) {
              def dockerfileTest = 'Dockerfile_test'

              pcr.callAround('dockertestbuild') {
                timeoutWithMsg(time: 30, unit: 'MINUTES', action: 'Docker test build') {
                  writeFile file: 'Dockerfile_test.dockerignore', text: libraryResource('uk/gov/hmcts/gradle/.dockerignore_test')
                  writeFile file: 'runTests.sh', text: libraryResource('uk/gov/hmcts/gradle/runTests.sh')
                  if (!fileExists(dockerfileTest)) {
                    writeFile file: dockerfileTest, text: libraryResource('uk/gov/hmcts/gradle/Dockerfile_test')
                  }
                  def dockerImageTest = new DockerImage(product, "${component}-${DockerImage.TEST_REPO}", acr, projectBranch.imageTag(), env.GIT_COMMIT, env.LAST_COMMIT_TIMESTAMP)
                  acr.build(dockerImageTest, " -f ${dockerfileTest}")
                }
              }
            }
          }
        }
      }

      onPR {
        GithubAPI gitHubAPI = new GithubAPI(this)
        def testLabels = gitHubAPI.getLabelsbyPattern(env.BRANCH_NAME, 'enable_')
        if (testLabels.contains('enable_fortify_scan')) {
          branches["Fortify scan"] = {
            ws("${env.WORKSPACE}@fortify") {
              deleteDir()
              checkout scm
              withFortifySecrets(config.fortifyVaultName ?: "${product}-${params.environment}") {
                // The library FoD scan runner needs the Jenkins OAuth credential.
                withFortifyOAuthSecrets {
                  warnError('Failure in Fortify Scan') {
                    pcr.callAround('fortify-scan') {
                      builder.fortifyScan()
                    }
                  }

                  warnError('Failure in Fortify vulnerability report') {
                    fortifyVulnerabilityReport()
                  }

                  archiveArtifacts allowEmptyArchive: true, artifacts: 'Fortify Scan/FortifyScanReport.html,Fortify Scan/FortifyVulnerabilities.*'
                }
              }
            }
          }
        }
        echo 'Checking for only_deploy label to determine if we should skip build and tests'
        def onlyDeployLabels = gitHubAPI.getLabelsbyPattern(env.BRANCH_NAME, 'only_deploy')
        if (onlyDeployLabels.contains('only_deploy')) {
          echo 'only_deploy label found, skipping build and tests'
          config.onlyDeploy = true
        }      
      }

      if (config.fortifyScan && branches["Fortify scan"] == null) {
        branches["Fortify scan"] = {
          ws("${env.WORKSPACE}@fortify") {
            deleteDir()
            checkout scm
            withFortifySecrets(config.fortifyVaultName ?: "${product}-${params.environment}") {
              // The library FoD scan runner (fallback when the repo has no fortifyScan task/script)
              // needs the real OAuth client_id/secret, not just the vault username/password.
              withFortifyOAuthSecrets {
                warnError('Failure in Fortify Scan') {
                  pcr.callAround('fortify-scan') {
                    builder.fortifyScan()
                  }
                }

                warnError('Failure in Fortify vulnerability report') {
                  fortifyVulnerabilityReport()
                }
              }

              archiveArtifacts allowEmptyArchive: true, artifacts: 'Fortify Scan/FortifyScanReport.html,Fortify Scan/FortifyVulnerabilities.*'
            }
          }
        }
      }

    if (config.onlyDeploy) {
      branches.remove("Unit tests and Sonar scan")
      branches.remove("Fortify scan")
    }

      testTrackSplit = config.parallelTestTrack && noSkipImgBuild && !config.onlyDeploy

      def staticChecks = {
        stageWithAgent("Static checks / Container build", product) {
          when(noSkipImgBuild) {
            parallel branches

            // files related to dependency checking that are not needed for the rest of the pipeline
            // they can't be safely deleted in the parallel branches as docker build context will collect files
            // and then upload them, if any are missing it will error:
            // ERROR: [Errno 2] No such file or directory: './sorted-yarn-audit-issues'
            sh "rm -f new_vulnerabilities unneeded_suppressions sorted-yarn-audit-issues sorted-yarn-audit-known-issues active_suppressions unused_suppressions depsProc languageProc || true"
          }
        }
      }

      if (testTrackSplit) {
        config.pactConsumerTestsDone = !config.pactConsumerTestsEnabled || config.onlyDeploy || !config.pactBrokerEnabled
        def tracks = [failFast: true]
        tracks["Unit tests and Sonar scan"] = testTrack
        tracks["Build and deploy"] = {
          staticChecks()
          promoteDockerImage()
          afterBuildDone = true
          if (afterBuild) {
            afterBuild(deploymentEnabled)
          }
        }
        parallel tracks
        createRelease()
      } else {
        staticChecks()
        createRelease()
        promoteDockerImage()
      }
    }

    if (!testTrackSplit) {
      pactConsumerVerification()
    }
  }

  if (!afterBuildDone && afterBuild) {
    afterBuild(deploymentEnabled)
  }
  return deploymentEnabled
}
