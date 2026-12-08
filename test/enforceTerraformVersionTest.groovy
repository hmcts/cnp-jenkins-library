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

class enforceTerraformVersionTest extends BasePipelineTest {

  def script
  String versionOutput = 'Terraform v1.17.3\non linux_amd64'

  @Override
  @Before
  void setUp() {
    super.setUp()
    WarningCollector.pipelineWarnings.clear()
    WarningCollector.slackMessage = new SlackBlockMessage()
    DeprecationConfig.deprecationConfigInternal = [
      terraform: [terraform: [version: '1.3.4', maximum_version: '1.17.3', date_deadline: '2099-01-01']]
    ]
    helper.registerAllowedMethod('sh', [Map.class], { versionOutput })
    helper.registerAllowedMethod('error', [String.class], { String message ->
      throw new IllegalStateException(message)
    })
    script = loadScript('vars/enforceTerraformVersion.groovy')
  }

  @After
  void tearDown() {
    DeprecationConfig.deprecationConfigInternal = null
    WarningCollector.pipelineWarnings.clear()
  }

  @Test
  void 'allows Terraform at or below the configured maximum'() {
    assertThatCode { script.call() }.doesNotThrowAnyException()

    versionOutput = 'Terraform v1.16.0'
    assertThatCode { script.call() }.doesNotThrowAnyException()
  }

  @Test
  void 'fails when Terraform is above the configured maximum'() {
    versionOutput = 'Terraform v1.18.0'

    assertThatThrownBy { script.call('https://github.com/hmcts/example') }
      .isInstanceOf(IllegalStateException)
      .hasMessage('Terraform 1.18.0 exceeds the maximum allowed version 1.17.3')
  }

  @Test
  void 'adds the existing deprecation warning below the Terraform minimum'() {
    versionOutput = 'Terraform v1.2.0'

    script.call()

    assertThat(WarningCollector.pipelineWarnings).hasSize(1)
    assertThat(WarningCollector.pipelineWarnings.first().warningMessage)
      .isEqualTo('`terraform` - minimum required: *1.3.4*.')
  }

  @Test
  void 'continues when the Terraform version cannot be identified'() {
    versionOutput = 'OpenTofu v1.17.4'

    assertThatCode { script.call() }.doesNotThrowAnyException()
  }

  @Test
  void 'continues when no maximum Terraform version is configured'() {
    DeprecationConfig.deprecationConfigInternal = [:]
    versionOutput = 'Terraform v99.0.0'

    assertThatCode { script.call() }.doesNotThrowAnyException()
  }
}
