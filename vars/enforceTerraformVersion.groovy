import hudson.util.VersionNumber
import uk.gov.hmcts.pipeline.DeprecationConfig
import uk.gov.hmcts.pipeline.deprecation.WarningCollector

import java.time.LocalDate

def call(String repoUrl = null) {
  String output = sh(script: 'terraform --version', returnStdout: true).trim()
  echo output

  def config = repoUrl ?
    new DeprecationConfig(this).getDeprecationConfig(repoUrl) :
    new DeprecationConfig(this).getDeprecationConfig()
  Map policy = config.terraform?.terraform ?: [:]

  if (!policy.version && !policy.maximum_version) {
    return
  }

  def versionMatch = output =~ /(?m)^Terraform v([^\s]+)/
  if (!versionMatch.find()) {
    echo 'Skipping Terraform version enforcement because the installed version could not be identified'
    return
  }

  String installedVersion = versionMatch.group(1)
  VersionNumber installed = new VersionNumber(installedVersion)

  if (policy.version && installed.compareTo(new VersionNumber(policy.version)) < 0) {
    WarningCollector.addPipelineWarning(
      'updated_tf_versions',
      "`terraform` - minimum required: *${policy.version}*.",
      policy.date_deadline ? LocalDate.parse(policy.date_deadline) : null
    )
  }

  if (policy.maximum_version && installed.compareTo(new VersionNumber(policy.maximum_version)) > 0) {
    error "Terraform ${installedVersion} exceeds the maximum allowed version ${policy.maximum_version}"
  }
}
