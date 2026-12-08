import hudson.util.VersionNumber
import uk.gov.hmcts.pipeline.DeprecationConfig

def call(String repoUrl = null) {
  String output = sh(script: 'terraform --version', returnStdout: true).trim()
  echo output

  def config = repoUrl ?
    new DeprecationConfig(this).getDeprecationConfig(repoUrl) :
    new DeprecationConfig(this).getDeprecationConfig()
  String maximumVersion = config.terraform?.terraform?.maximum_version

  if (!maximumVersion) {
    return
  }

  def versionMatch = output =~ /(?m)^Terraform v([^\s]+)/
  if (!versionMatch.find()) {
    echo 'Skipping Terraform version enforcement because the installed version could not be identified'
    return
  }

  String installedVersion = versionMatch.group(1)
  if (new VersionNumber(installedVersion).compareTo(new VersionNumber(maximumVersion)) > 0) {
    error "Terraform ${installedVersion} exceeds the maximum allowed version ${maximumVersion}"
  }
}
