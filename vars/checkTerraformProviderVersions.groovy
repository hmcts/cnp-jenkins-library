import hudson.util.VersionNumber
import uk.gov.hmcts.pipeline.DeprecationConfig
import uk.gov.hmcts.pipeline.deprecation.WarningCollector

import java.time.LocalDate

def call(String repoUrl = null) {
  if (!fileExists('.terraform.lock.hcl')) {
    return
  }

  Map policies = terraformConfig(repoUrl)
  Map<String, String> selectedVersions = providerVersions(readFile('.terraform.lock.hcl'))
  List<String> violations = []

  selectedVersions.each { String provider, String selectedVersion ->
    if (!policies.containsKey(provider)) {
      violations << "${provider} is not listed in the Terraform provider policy"
      return
    }

    if (!selectedVersion) {
      return
    }

    Map policy = policies[provider] ?: [:]
    if (isBelow(selectedVersion, policy.version)) {
      WarningCollector.addPipelineWarning(
        'updated_tf_versions',
        "`${provider}` - minimum required: *${policy.version}*.",
        policy.date_deadline ? LocalDate.parse(policy.date_deadline) : null
      )
    }

    if (isAbove(selectedVersion, policy.maximum_version)) {
      violations <<
        "${provider} ${selectedVersion} exceeds the maximum allowed version ${policy.maximum_version}"
    }
  }

  if (violations) {
    error "Blocked Terraform providers:\n- ${violations.join('\n- ')}"
  }
}

private Map terraformConfig(String repoUrl) {
  def config = repoUrl ?
    new DeprecationConfig(this).getDeprecationConfig(repoUrl) :
    new DeprecationConfig(this).getDeprecationConfig()
  return config.terraform ?: [:]
}

private boolean isBelow(String currentVersion, String minimumVersion) {
  return minimumVersion && compare(currentVersion, minimumVersion) < 0
}

private boolean isAbove(String currentVersion, String maximumVersion) {
  return maximumVersion && compare(currentVersion, maximumVersion) > 0
}

private int compare(String firstVersion, String secondVersion) {
  return new VersionNumber(firstVersion).compareTo(new VersionNumber(secondVersion))
}

private Map<String, String> providerVersions(String lockFile) {
  Map<String, String> versions = [:]
  String currentProvider

  lockFile.eachLine { String line ->
    def providerMatch = line =~ /^\s*provider\s+"([^"]+)"\s*\{\s*$/
    if (providerMatch.matches()) {
      currentProvider = providerMatch[0][1]
      versions[currentProvider] = null
      return
    }

    if (currentProvider) {
      def versionMatch = line =~ /^\s*version\s*=\s*"([^"]+)"\s*$/
      if (versionMatch.matches()) {
        versions[currentProvider] = versionMatch[0][1]
      } else if (line.trim() == '}') {
        currentProvider = null
      }
    }
  }

  return versions
}
