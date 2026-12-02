def call(String subscription, Closure block) {
  call(subscription, false, block)
}

// scopeSubscriptionEnv keeps the login's SUBSCRIPTION_NAME and ARM_* variables out of the global env, which
// parallel branches share.
def call(String subscription, boolean scopeSubscriptionEnv, Closure block) {
  withSubscriptionLogin(subscription, scopeSubscriptionEnv) {
    withRegistrySecrets {
      block.call()
    }
  }
}
