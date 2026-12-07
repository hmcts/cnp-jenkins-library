package uk.gov.hmcts.contino

class AppPipelineConfig extends CommonPipelineConfig implements Serializable {
  Map<String, List<Map<String, Object>>> vaultSecrets = [:]
  Map<String, String> vaultEnvironmentOverrides = ['preview':'aat', 'dev':'stg']
  String vaultName
  boolean migrateDb = false
  String dbMigrationVaultName
  String securityScanUrlExclusions
  String securityScanType
  String securityScanAlertFilters
  String securityScanCookieIgnoreList

  boolean performanceTest = false
  boolean apiGatewayTest = false
  boolean crossBrowserTest = false
  List<String> parallelCrossBrowsers = []
  boolean mutationTest = false
  boolean fullFunctionalTest = false
  boolean e2eTest = false
  boolean securityScan = false
  boolean serviceApp = true
  boolean smokeTestSecrets = true
  boolean deployableApp = true
  boolean releaseOnMerge = false
  boolean libraryBranchAllowed = false
  boolean aksStagingDeployment = false
  boolean legacyDeployment = true
  Set<String> legacyDeploymentExemptions = []
  boolean pactBrokerEnabled = false
  boolean pactProviderVerificationsEnabled = false
  boolean pactConsumerTestsEnabled = false
  boolean pactConsumerCanIDeployEnabled = false
  boolean highLevelDataSetup = false
  boolean fortifyScan = false
  boolean fortifyScanParallel = false
  boolean clearHelmReleaseOnFailure = true
  String fortifyVaultName
  String s2sServiceName
  String highLevelDataSetupKeyVaultName
  boolean dockerTestBuild = false
  boolean buildCache = true
<<<<<<< HEAD
<<<<<<< HEAD
<<<<<<< HEAD
  boolean buildRecovery = true
=======
>>>>>>> 14135f0c (feat: let a pipeline run its tests alongside the build and deploy (#1615))
=======
>>>>>>> 14135f0c (feat: let a pipeline run its tests alongside the build and deploy (#1615))
=======
>>>>>>> 14135f0c (feat: let a pipeline run its tests alongside the build and deploy (#1615))
  boolean parallelTestTrack = false
  boolean onlyDeploy = false
  boolean skipHighLevelDataSetupProd = false
  boolean alwaysTerraformPlanOnPR = false

  int crossBrowserTestTimeout
  int perfTestTimeout = 15
  int apiGatewayTestTimeout
  int mutationTestTimeout
  int fullFunctionalTestTimeout = 30
  int securityScanTimeout = 120

  //For Performance Test Pipelines
  boolean perfGatlingAlerts = false
  boolean perfRerunOnFail = false
  String perfSlackChannel = "#performance-alerts"

  // Performance test stages configuration
  boolean performanceTestStages = false
  int performanceTestStagesTimeout
  String performanceTestConfigPath
  List<String> performanceTestEnvironments = ['preview', 'aat', 'perftest']


  // Site Reliability Guardian configuration
  boolean srgEvaluation = false
  String srgServiceName = null  // Explicit SRG service name in Dynatrace
  String srgFailureBehavior = 'warn' // 'fail', 'warn', 'ignore'

  // Gatling load test configuration
  boolean gatlingLoadTests = false
  int gatlingLoadTestTimeout = 10
  String gatlingRepo
  String gatlingBranch = 'master'
  String gatlingSimulation

  // IDAM test user creation configuration
  boolean idamTestUser = false
  String idamTestUserEmail
  String idamTestUserForename
  String idamTestUserSurname
  String idamTestUserPassword
  List<String> idamTestUserRoles = []

  boolean legacyDeploymentForEnv(String environment) {
    return legacyDeployment && !legacyDeploymentExemptions.contains(environment)
  }
}
