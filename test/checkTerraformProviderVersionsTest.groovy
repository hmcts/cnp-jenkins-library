import com.lesfurets.jenkins.unit.BasePipelineTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import uk.gov.hmcts.pipeline.DeprecationConfig
import uk.gov.hmcts.pipeline.SlackBlockMessage
import uk.gov.hmcts.pipeline.deprecation.WarningCollector

import static org.assertj.core.api.Assertions.assertThat
import static org.assertj.core.api.Assertions.assertThatCode
import static org.assertj.core.api.Assertions.assertThatThrownBy

class checkTerraformProviderVersionsTest extends BasePipelineTest {

  def script
  boolean lockFileExists = true
  String lockFile = '''
provider "registry.terraform.io/hashicorp/azuread" {
  version = "3.10.0"
  hashes = []
}

provider "registry.terraform.io/hashicorp/azurerm" {
  version = "5.16.0"
  hashes = []
}

provider "registry.terraform.io/hashicorp/random" {
  version = "3.9.1"
  hashes = []
}
'''

  @Override
  @Before
  void setUp() {
    super.setUp()
    WarningCollector.pipelineWarnings.clear()
    WarningCollector.slackMessage = new SlackBlockMessage()
    DeprecationConfig.deprecationConfigInternal = [
      terraform: [
        terraform: [version: '1.3.4', maximum_version: '1.17.3'],
        'registry.terraform.io/hashicorp/azuread': [
          version: '3.9.0', date_deadline: '2099-01-01'
        ],
        'registry.terraform.io/hashicorp/azurerm': [
          version: '4.0.0', date_deadline: '2099-01-01'
        ]
      ],
      terraform_provider_maximum_versions: [
        'registry.terraform.io/hashicorp/azuread': [version: '3.10.0'],
        'registry.terraform.io/hashicorp/azurerm': [version: '5.16.0'],
        'registry.terraform.io/hashicorp/random': [version: '3.9.1']
      ]
    ]
    helper.registerAllowedMethod('fileExists', [String.class], { lockFileExists })
    helper.registerAllowedMethod('readFile', [String.class], { lockFile })
    helper.registerAllowedMethod('error', [String.class], { String message ->
      throw new IllegalStateException(message)
    })
    script = loadScript('vars/checkTerraformProviderVersions.groovy')
  }

  @After
  void tearDown() {
    DeprecationConfig.deprecationConfigInternal = null
    WarningCollector.pipelineWarnings.clear()
  }

  @Test
  void 'allows provider versions within their configured bounds'() {
    assertThatCode { script.call('https://github.com/hmcts/example') }.doesNotThrowAnyException()
    assertThat(WarningCollector.pipelineWarnings).isEmpty()
  }

  @Test
  void 'adds the existing deprecation warning below a provider minimum'() {
    lockFile = lockFile.replace('version = "3.10.0"', 'version = "3.8.0"')

    script.call()

    assertThat(WarningCollector.pipelineWarnings).hasSize(1)
    assertThat(WarningCollector.pipelineWarnings.first().warningMessage)
      .isEqualTo('`registry.terraform.io/hashicorp/azuread` - minimum required: *3.9.0*.')
  }

  @Test
  void 'fails with every provider version above its configured maximum'() {
    lockFile = lockFile
      .replace('version = "3.10.0"', 'version = "3.11.0"')
      .replace('version = "5.16.0"', 'version = "5.17.0"')

    assertThatThrownBy { script.call() }
      .isInstanceOf(IllegalStateException)
      .hasMessageContaining('registry.terraform.io/hashicorp/azuread 3.11.0 exceeds the maximum allowed version 3.10.0')
      .hasMessageContaining('registry.terraform.io/hashicorp/azurerm 5.17.0 exceeds the maximum allowed version 5.16.0')
  }

  @Test
  void 'fails for a versioned provider missing from the maximum-version policy'() {
    lockFile += '''
provider "registry.terraform.io/example/provider" {
  version = "99.0.0"
  hashes = []
}

provider "registry.example.com/example/unversioned" {
  hashes = []
}
'''

    assertThatThrownBy { script.call() }
      .isInstanceOf(IllegalStateException)
      .hasMessageContaining('registry.terraform.io/example/provider is not listed')
      .hasMessageNotContaining('registry.example.com/example/unversioned is not listed')
  }

  @Test
  void 'fails when the maximum-version policy has no entries'() {
    DeprecationConfig.deprecationConfigInternal.terraform_provider_maximum_versions = [:]

    assertThatThrownBy { script.call() }
      .isInstanceOf(IllegalStateException)
      .hasMessageContaining('registry.terraform.io/hashicorp/azuread is not listed')
  }

  @Test
  void 'fails when a provider maximum-version entry has no version'() {
    DeprecationConfig.deprecationConfigInternal.terraform_provider_maximum_versions[
      'registry.terraform.io/hashicorp/azuread'
    ] = [:]

    assertThatThrownBy { script.call() }
      .isInstanceOf(IllegalStateException)
      .hasMessageContaining('registry.terraform.io/hashicorp/azuread is not listed')
  }

  @Test
  void 'continues if a listed provider has no selected version or version bounds'() {
    lockFile = lockFile.replace('  version = "3.10.0"\n', '')
    DeprecationConfig.deprecationConfigInternal.terraform[
      'registry.terraform.io/hashicorp/azurerm'
    ] = null
    DeprecationConfig.deprecationConfigInternal.terraform[
      'registry.terraform.io/hashicorp/not-used'
    ] = [version: '1.0.0', date_deadline: '2099-01-01']

    assertThatCode { script.call('https://github.com/hmcts/example') }.doesNotThrowAnyException()
    assertThat(WarningCollector.pipelineWarnings).isEmpty()
  }

  @Test
  void 'continues when terraform init does not produce a lock file'() {
    lockFileExists = false

    assertThatCode { script.call() }.doesNotThrowAnyException()
  }
}
