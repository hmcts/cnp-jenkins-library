#!groovy
import uk.gov.hmcts.contino.Builder
import uk.gov.hmcts.contino.PipelineCallbacksRunner
import uk.gov.hmcts.contino.AppPipelineConfig
import uk.gov.hmcts.contino.DockerImage
import uk.gov.hmcts.contino.ParallelTracks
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
  boolean runsPactConsumerTests = false
  boolean testTrackSplit = false
  def branches = [failFast: false]
  def parallelTracks = null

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

  // CPS ignores default values on closure parameters, so callers always pass scopeSubscriptionEnv.
  def unitTestsAndSonar = { boolean scopeSubscriptionEnv ->
    pcr.callAround('test') {
      timeoutWithMsg(time: 40, unit: 'MINUTES', action: 'test') {
        withAcrClient(subscription, scopeSubscriptionEnv) {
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
    if (runsPactConsumerTests) {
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

  // The test track runs in its own workspace so its Gradle build can't block the deploy track. The name has no "@",
  // which Docker Compose rejects in the project name it derives from the directory.
  // Pact consumer tests go first because the deploy track's can-i-deploy check waits for the published pacts.
  def testTrack = {
    try {
      withEnvironmentAgent(environment, product) {
        withDockerAgent(product) {
          ws("${env.WORKSPACE}-tests") {
            try {
              deleteDir()
              checkout scm
              builder.addVersionInfo()
              def runTests = {
                try {
                  pactConsumerVerification()
                } finally {
                  parallelTracks.setPactsPublished()
                }
                stageWithAgent('Unit tests and Sonar scan', product) {
                  unitTestsAndSonar(true)
                }
                if (branches['Fortify scan']) {
                  stageWithAgent('Fortify scan', product, branches['Fortify scan'])
                }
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
              if (env.KEEP_DIR_FOR_DEBUGGING != "true") {
                deleteDir()
              }
            }
          }
        }
      }
    } finally {
      parallelTracks.setPactsPublished()
    }
  }

  // Runs beside the docker build, which uploads the main workspace as its context, so it must not delete the
  // dependency-check files itself. The deploy track does that once both have finished.
  def securityTrack = {
    try {
      withEnvironmentAgent(environment, product) {
        stageWithAgent('Security Checks', product, branches['Security Checks'])
        parallelTracks.setSecurityPassed()
        stageWithAgent('Tech Stack', product, branches['Tech Stack'])
      }
    } catch (err) {
      if (!parallelTracks.isSecurityDone()) {
        parallelTracks.setSecurityFailed()
      }
      throw err
    }
  }

  def deployTrack = {
    withEnvironmentAgent(environment, product) {
      if (branches['Docker Build']) {
        stageWithAgent('Docker Build', product, branches['Docker Build'])
      }
      if (branches['Docker Test Build']) {
        stageWithAgent('Docker Test Build', product, branches['Docker Test Build'])
      }

      timeoutWithMsg(time: 15, unit: 'MINUTES', action: 'Waiting for Security Checks') {
        waitUntil(initialRecurrencePeriod: 5000, quiet: true) { parallelTracks.isSecurityDone() }
      }
      if (parallelTracks.hasSecurityFailed()) {
        error 'Security Checks failed, not deploying'
      }

      // files related to dependency checking that are not needed for the rest of the pipeline
      // they must be gone before the docker build context is uploaded, and only now is the build finished
      sh "rm -f new_vulnerabilities unneeded_suppressions sorted-yarn-audit-issues sorted-yarn-audit-known-issues active_suppressions unused_suppressions depsProc languageProc || true"
      promoteDockerImage()
    }
    afterBuild(deploymentEnabled, parallelTracks)
  }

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
      branches["Unit tests and Sonar scan"] = { unitTestsAndSonar(false) }
      branches["Security Checks"] = {
        pcr.callAround('securitychecks') {
          withCveDashboardSecretsIfEnabled(config, product, params.environment) {
            builder.securityCheck()
          }
        }
      }
      branches["Tech Stack"] = {
        pcr.callAround('techstack') {
          builder.techStackMaintenance()
        }
      }

      // An existing commit tag means this commit's image is already built and promoted, so it isn't built again.
      if (dockerFileExists && noSkipImgBuild) {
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
        if (config.dockerTestBuild && fileExists('build.gradle') && dockerFileExists && noSkipImgBuild) {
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

      testTrackSplit = config.parallelTestTrack && !config.onlyDeploy
      runsPactConsumerTests = config.pactBrokerEnabled && config.pactConsumerTestsEnabled && !config.onlyDeploy

      if (!testTrackSplit) {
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
        createRelease()
        promoteDockerImage()
      }
    }

    if (testTrackSplit) {
      parallelTracks = new ParallelTracks(runsPactConsumerTests)

      // On master and auto-deploy branches the deploy track must finish its non-prod work even if the tests fail:
      // aborting it mid terraform apply or helm upgrade would leave the environment half deployed.
      def tracks = [failFast: projectBranch.isPR() || projectBranch.isPreview()]
      tracks["Unit tests and Sonar scan"] = testTrack
      if (noSkipImgBuild) {
        tracks["Security Checks"] = securityTrack
      } else {
        // Only promotion creates the commit tag (Promote Docker Image, or the preview branch's promotion before
        // it deploys), and in the split both run once the security checks have passed, so an existing tag means
        // they passed for this commit; the tests may not have.
        parallelTracks.setSecurityPassed()
      }
      tracks["Build and deploy"] = deployTrack
      parallel tracks

      withEnvironmentAgent(environment, product) {
        createRelease()
      }
    } else {
      pactConsumerVerification()
    }
  }

  if (!testTrackSplit && afterBuild) {
    afterBuild(deploymentEnabled, null)
  }
  return deploymentEnabled
}
def withCveDashboardSecretsIfEnabled(AppPipelineConfig config, String product, String environment, Closure body) {
  if (!shouldPublishCveDashboardSnapshot(config)) {
    body.call()
    return
  }

  def dashboardEnvironment = environment?.trim()
  def vaultName = config.cveDashboardVaultName?.trim() ?: "ccd-${dashboardEnvironment}"
  def keyVaultUrl = "https://${vaultName}.vault.azure.net/"
  def secrets = [
    [secretType: 'Secret', name: 'cve-dashboard-cve-intake-api-key', version: '', envVariable: 'CVE_DASHBOARD_API_KEY']
  ]

  withEnv([
    "CVE_DASHBOARD_URL=https://cve-dashboard.${dashboardEnvironment}.platform.hmcts.net",
    "CVE_DASHBOARD_PUBLISH_BRANCHES=${normaliseCveDashboardBranches(config.cveDashboardIngestionBranches).join(',')}"
  ]) {
    withAzureKeyvault(azureKeyVaultSecrets: secrets, keyVaultURLOverride: keyVaultUrl) {
      body.call()
    }
  }
}

def shouldPublishCveDashboardSnapshot(AppPipelineConfig config) {
  if (!config.cveDashboardIngestion) {
    return false
  }

  def branchName = env.BRANCH_NAME?.trim()
  branchName && normaliseCveDashboardBranches(config.cveDashboardIngestionBranches).contains(branchName)
}

private List<String> normaliseCveDashboardBranches(branches) {
  def normalised = (branches instanceof Collection ? branches : [])
    .collect { it?.toString()?.trim() }
    .findAll { it }
    .unique()

  normalised ?: ['master']
}
