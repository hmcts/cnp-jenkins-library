package uk.gov.hmcts.contino

class RateLimitedGithub implements Serializable {

  // List of various Github Apps to distribute requests across, these must exist as credentials within Jenkins!
  // Tag credentials to be used after this is done: https://hmcts.atlassian.net/browse/DTSPO-36370
  // SSH credentials to be used after this is done: https://hmcts.atlassian.net/browse/DTSPO-36530
  private static final Map<String, List<String>> POOLS = [
    'sds': [
      'hmcts-jenkins-sds',
      'hmcts-jenkins-sds-2',
      'hmcts-jenkins-sds-3'
    ],
    'a-to-c': [
      'hmcts-jenkins-a-to-c',
      'hmcts-jenkins-a-to-c-2',
      'hmcts-jenkins-a-to-c-3'
    ],
    'd-to-i': [
      'hmcts-jenkins-d-to-i',
      'hmcts-jenkins-d-to-i-2',
      'hmcts-jenkins-d-to-i-3'
    ],
    'j-to-z': [
      'hmcts-jenkins-j-to-z',
      'hmcts-jenkins-j-to-z-2',
      'hmcts-jenkins-j-to-z-3'
    ]
  ]

  private final def steps

  RateLimitedGithub(def steps) {
    this.steps = steps
  }

  String getDistributedCredentialId(String credentialsId) {
    List<String> pool = resolvePool(credentialsId)
    if (pool.isEmpty()) {
      this.steps?.echo("Selected Github App credential: '${credentialsId}'")
      return credentialsId
    }
    String selectedCredentialId = pool[chooseDistributedCredentialIndex(credentialsId, pool.size())]
    this.steps?.echo("Selected Github App credential: '${selectedCredentialId}'")
    return selectedCredentialId
  }

  protected int chooseDistributedCredentialIndex(String credentialsId, int poolSize) {
    String key = this.steps?.env?.GIT_URL ? this.steps.env.GIT_URL.toString() : (this.steps?.env?.JOB_NAME ?: credentialsId).toString()
    this.steps?.echo("GitHub credential distribution key: '${key}'")

    return new BigInteger(
      /* Take identifiers like pipeline names, repo namnes or even the credential name and turn it into a pseudo-random sha-256 key
         Because it is pseudo-randomly distributed it should spread be spread evenly, so e.g. for 3 values it should give one of them about 1/3 of the time
         This way we can distribute across each github app roughly 1/3 of the time and avoid having to implement complicated pool management
         So we effectively triple the rate limit from 15,000 to 45,000 per hour
         This coupled with dedicated SDS app and some checks specific apps should hopefully resolve rate limiting issues for a long time */
      java.security.MessageDigest.getInstance('SHA-256')
        .digest(key.getBytes('UTF-8'))
    ).abs().mod(BigInteger.valueOf(poolSize)).intValue()
  }

  def getWithDistributedCredentials(String credentialsId, Map params) {
    return requestWithRetry(credentialsId, params, 'GET')
  }

  def headWithDistributedCredentials(String credentialsId, Map params) {
    return requestWithRetry(credentialsId, params, 'HEAD')
  }

  def postWithDistributedCredentials(String credentialsId, Map params) {
    return requestWithNoRetry(credentialsId, params, 'POST')
  }

  def putWithDistributedCredentials(String credentialsId, Map params) {
    return requestWithNoRetry(credentialsId, params, 'PUT')
  }

  def patchWithDistributedCredentials(String credentialsId, Map params) {
    return requestWithNoRetry(credentialsId, params, 'PATCH')
  }

  def deleteWithDistributedCredentials(String credentialsId, Map params) {
    return requestWithNoRetry(credentialsId, params, 'DELETE')
  }

  private def requestWithNoRetry(String credentialsId, Map params, String method) {
    Map request = new LinkedHashMap(params)
    request.httpMode = method
    List<String> pool = resolvePool(credentialsId)
   if (pool.isEmpty()) {
     this.steps?.echo("No distributed credentials found for '${credentialsId}', using the provided credential directly.")
     request.authentication = credentialsId
   } else {
    this.steps?.echo("Using distributed credential from pool for '${credentialsId}'")
    request.authentication = getDistributedCredentialId(credentialsId)
   }
    request.validResponseCodes = '100:599'
    def response = this.steps.httpRequest(request)
    return validateResponse(response, params.validResponseCodes)
  }

  private def requestWithRetry(String credentialsId, Map params, String method) {
    Map request = new LinkedHashMap(params)
    request.httpMode = method
    request.validResponseCodes = '100:599'
    List<String> pool = resolvePool(credentialsId)
    def response
    if (pool.isEmpty()) {
      this.steps?.echo("No distributed credentials found for '${credentialsId}', using the provided credential directly.")
      request.authentication = credentialsId
      response = this.steps.httpRequest(request)
    } else {
      def selectedCredential = getDistributedCredentialId(credentialsId)
      def selectedCredentialIndex = pool.indexOf(selectedCredential)

      for (int attempt = 0; attempt < pool.size(); attempt++) {
        /* use modulo to cycle through the pool of credentials after initial fails e.g. if pool size is 3 and selectedCredentialIndex is 0:
           attempt 0 -> (0 + 0) % 3 = 0
           attempt 1 -> (1 + 0) % 3 = 1
           attempt 2 -> (2 + 0) % 3 = 2
        */
        int retryCredentialIndex = (attempt + selectedCredentialIndex) % pool.size()
        String retryCredentialId = pool[retryCredentialIndex]
        request.authentication = retryCredentialId

        def attemptNumber = attempt + 1
        this.steps?.echo("Trying Github App credential: '${retryCredentialId}' (${attemptNumber} credential tried, out of ${pool.size()})")

        response = this.steps.httpRequest(request)
        def isLimitExhausted = isCoreRateLimitExhausted(response)
        this.steps?.echo("Response status: ${response.status}, Core rate limit exhausted: ${isLimitExhausted}")

        if (!isLimitExhausted) {
          break
        }
      }
    }
    return validateResponse(response, params.validResponseCodes)
  }

  private def validateResponse(def response, def validResponseCodes) {
    if (!isHttpError(response)) {
      return response
    }
    if (isStatusAllowed(response.status, validResponseCodes)) {
      return response
    }
    throw httpError(response)
  }

  List<String> resolvePool(String credentialsId) {
    for (List<String> pool : getPools().values()) {
      if (pool.contains(credentialsId)) {
        return pool
      }
    }
    return []
  }

  Map<String, List<String>> getPools() {
    return POOLS.collectEntries { key, value -> [key, Collections.unmodifiableList(new ArrayList<String>(value))] }
  }

  private boolean isHttpError(def response) {
    if (response == null) {
      return false
    }
    try {
      int status = response.status as int
      return status >= 400
    } catch (Exception ignored) {
      return false
    }
  }

  private boolean isCoreRateLimitExhausted(def response) {
    if (response == null || !isHttpError(response)) {
      return false
    }

    int status
    try {
      status = response.status as int
    } catch (Exception ignored) {
      return false
    }

    if (status != 403 && status != 429) {
      return false
    }

    if (headerValue(response, 'x-ratelimit-remaining') != '0') {
      return false
    }

    String rateLimitResourceName = headerValue(response, 'x-ratelimit-resource')
    return !rateLimitResourceName || rateLimitResourceName.equalsIgnoreCase('core')
  }

  private String headerValue(def response, String name) {
    def headers = response.headers
    if (headers instanceof Map) {
      for (entry in headers.entrySet()) {
        if (entry.key?.toString()?.equalsIgnoreCase(name)) {
          def value = entry.value
          if (value instanceof Collection) {
            return value ? value.first()?.toString()?.trim() : null
          } else if (value != null) {
            return value.toString().trim()
          }
        }
      }
    }
    return null
  }

  private boolean isStatusAllowed(def status, def validResponseCodes) {
    if (validResponseCodes == null) {
      return (status as int) >= 200 && (status as int) < 300
    }
    for (String part : validResponseCodes.toString().split(',')) {
      String value = part.trim()
      if (!value) {
        continue
      }
      if (value.contains(':')) {
        def range = value.split(':')
        int start = range[0] as int
        int end = range[1] as int
        if ((status as int) >= start && (status as int) <= end) {
          return true
        }
      } else if ((status as int) == (value as int)) {
        return true
      }
    }
    return false
  }

  private RuntimeException httpError(def response) {
    boolean exhausted = isCoreRateLimitExhausted(response)
    String resource = headerValue(response, 'x-ratelimit-resource')
    String remaining = headerValue(response, 'x-ratelimit-remaining')
    return new RuntimeException(
      "GitHub HTTP request failed with status ${response.status}" +
        (exhausted && resource ? " for resource '${resource}'" : '') +
        (exhausted && remaining != null ? " with remaining=${remaining}" : '')
    )
  }
}
