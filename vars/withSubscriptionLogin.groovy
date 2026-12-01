#!groovy
import uk.gov.hmcts.pipeline.AgentSelector

/**
 * Simple login to Azure for the correct subscription
 * @param subscription the subscription short name, i.e. sandbox, qa, nonprod, prod
 * @param body the body to execute after logged in
 */
def call(String subscription, Closure body) {
  call(subscription, false, body)
}

def call(String subscription, boolean scopeEnv, Closure body) {
  if ((env.IS_NIGHTLY_PIPELINE ?: '').toString() == 'true') {
    loginOnCurrentAgent(subscription, scopeEnv, body)
    return
  }

  String targetEnvironment = AgentSelector.normaliseEnvironment(subscription)
  if (AgentSelector.isEnvironmentLikeSubscription(targetEnvironment)) {
    String product = env.PRODUCT ?: env.RAW_PRODUCT_NAME ?: ''
    String agentLabel = AgentSelector.labelForEnvironment(targetEnvironment, env, product) ?: "ubuntu-${targetEnvironment}"
    if (!AgentSelector.currentAgentMatchesLabel(env, agentLabel)) {
      withEnvironmentAgent(targetEnvironment, product, agentLabel) {
        loginOnCurrentAgent(subscription, scopeEnv, body)
      }
      return
    }
  }

  loginOnCurrentAgent(subscription, scopeEnv, body)
}

def loginOnCurrentAgent(String subscription, Closure body) {
  loginOnCurrentAgent(subscription, false, body)
}

def loginOnCurrentAgent(String subscription, boolean scopeEnv, Closure body) {
  Closure az = { cmd -> return sh(script: "env AZURE_CONFIG_DIR=/opt/jenkins/.azure-$subscription az $cmd", returnStdout: true).trim() }

  echo "Azure login: /opt/jenkins/.azure-${subscription}"
  az 'login --identity'

  withAzureKeyvault([
    [$class: 'AzureKeyVaultSecret', secretType: 'Secret', name: "${subscription}-subscription-id", version: '', envVariable: 'ARM_SUBSCRIPTION_ID']
  ]) {
    sh(script: "env AZURE_CONFIG_DIR=/opt/jenkins/.azure-$subscription az account set --subscription \$ARM_SUBSCRIPTION_ID", returnStdout: true)
    def tenantId = az "account show --query tenantId -o tsv"
    if (scopeEnv) {
      withEnv([
        "SUBSCRIPTION_NAME=${subscription}",
        "ARM_TENANT_ID=${tenantId}",
        "CURRENT_ARM_SUBSCRIPTION_ID=${env.ARM_SUBSCRIPTION_ID}"
      ]) {
        body.call()
      }
      return
    }
    env.SUBSCRIPTION_NAME = subscription
    env.ARM_TENANT_ID = tenantId
    env.CURRENT_ARM_SUBSCRIPTION_ID = env.ARM_SUBSCRIPTION_ID
    body.call()
  }
}
