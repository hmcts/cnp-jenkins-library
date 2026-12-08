import com.lesfurets.jenkins.unit.BasePipelineTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import uk.gov.hmcts.pipeline.DeprecationConfig

import static org.assertj.core.api.Assertions.assertThatCode
import static org.assertj.core.api.Assertions.assertThatThrownBy

class enforceTerraformProviderVersionsTest extends BasePipelineTest {

  def script
  boolean lockFileExists = true
  String lockFile = '''
provider "registry.terraform.io/hashicorp/azuread" {
  version     = "3.10.0"
  constraints = "3.10.0"
  hashes = []
}

provider "registry.terraform.io/hashicorp/azurerm" {
  version     = "5.16.0"
  constraints = "~> 5.0"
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
    DeprecationConfig.deprecationConfigInternal = [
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
    script = loadScript('vars/enforceTerraformProviderVersions.groovy')
  }

  @After
  void tearDown() {
    DeprecationConfig.deprecationConfigInternal = null
  }

  @Test
  void 'allows provider versions at or below their configured maximums'() {
    lockFile = lockFile.replace('version     = "3.10.0"', 'version     = "3.9.0"')

    assertThatCode { script.call('https://github.com/hmcts/example') }.doesNotThrowAnyException()
  }

  @Test
  void 'fails with every provider version above its configured maximum'() {
    lockFile = lockFile
      .replace('version     = "3.10.0"', 'version     = "3.11.0"')
      .replace('version     = "5.16.0"', 'version     = "5.17.0"')

    assertThatThrownBy { script.call('https://github.com/hmcts/example') }
      .isInstanceOf(IllegalStateException)
      .hasMessageContaining('registry.terraform.io/hashicorp/azuread 3.11.0 exceeds the maximum allowed version 3.10.0')
      .hasMessageContaining('registry.terraform.io/hashicorp/azurerm 5.17.0 exceeds the maximum allowed version 5.16.0')
  }

  @Test
  void 'ignores providers without a configured maximum'() {
    lockFile += '''
provider "registry.terraform.io/example/provider" {
  version = "99.0.0"
  hashes = []
}
'''

    assertThatCode { script.call() }.doesNotThrowAnyException()
  }

  @Test
  void 'fails when terraform init does not produce a lock file'() {
    lockFileExists = false

    assertThatThrownBy { script.call() }
      .isInstanceOf(IllegalStateException)
      .hasMessageContaining('terraform init did not create .terraform.lock.hcl')
  }

  @Test
  void 'does not require a lock file when no maximum versions are configured'() {
    DeprecationConfig.deprecationConfigInternal = [:]
    lockFileExists = false

    assertThatCode { script.call() }.doesNotThrowAnyException()
  }
}
