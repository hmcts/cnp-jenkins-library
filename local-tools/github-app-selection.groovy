import uk.gov.hmcts.contino.RateLimitedGithub

String repositories = System.getProperty('repositoryList')
String credentialId = System.getProperty('credentialId')

if (!repositories) {
  throw new IllegalArgumentException('repositoryList is required')
}
if (!credentialId) {
  throw new IllegalArgumentException('credentialId is required')
}

def steps = new Expando(
  env: [:],
  echo: { String message -> }
)
def selector = new RateLimitedGithub(steps)

repositories.split(',').each { String repository ->
  String repositoryName = repository.trim()
  if (!repositoryName) {
    return
  }

  String distributionKey = repositoryName.startsWith('http://') ||
    repositoryName.startsWith('https://') ||
    repositoryName.startsWith('git@') ?
    repositoryName :
    "https://github.com/HMCTS/${repositoryName}.git"

  steps.env.GIT_URL = distributionKey
  String selected = selector.getDistributedCredentialId(credentialId)
  println "${distributionKey} ${selected}"
}
