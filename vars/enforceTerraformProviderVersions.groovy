import hudson.util.VersionNumber
import uk.gov.hmcts.pipeline.DeprecationConfig

def call(String repoUrl = null) {
  def config = repoUrl ?
    new DeprecationConfig(this).getDeprecationConfig(repoUrl) :
    new DeprecationConfig(this).getDeprecationConfig()
  Map maximumVersions = config.terraform_provider_maximum_versions ?: [:]

  if (!maximumVersions) {
    return
  }

  if (!fileExists('.terraform.lock.hcl')) {
    echo 'Skipping Terraform provider version enforcement because terraform init did not create .terraform.lock.hcl'
    return
  }

  Map<String, String> selectedVersions = providerVersions(readFile('.terraform.lock.hcl'))
  List<String> violations = []

  maximumVersions.each { String provider, details ->
    String maximumVersion = details instanceof Map ? details.version : details?.toString()
    String selectedVersion = selectedVersions[provider]

    if (maximumVersion && selectedVersion &&
      new VersionNumber(selectedVersion).compareTo(new VersionNumber(maximumVersion)) > 0) {
      violations << "${provider} ${selectedVersion} exceeds the maximum allowed version ${maximumVersion}"
    }
  }

  if (violations) {
    error "Blocked Terraform provider versions:\n- ${violations.join('\n- ')}"
  }
}

private Map<String, String> providerVersions(String lockFile) {
  Map<String, String> versions = [:]
  String currentProvider

  lockFile.eachLine { String line ->
    def providerMatch = line =~ /^\s*provider\s+"([^"]+)"\s*\{\s*$/
    if (providerMatch.matches()) {
      currentProvider = providerMatch[0][1]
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
