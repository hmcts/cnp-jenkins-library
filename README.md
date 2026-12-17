# Shared Jenkins Library for Code and Infrastructure pipelines

## Table of Contents

- [How is this used?](#how-is-this-used)
- [Library versioning](#library-versioning)
  - [Environment specific agents](#environment-specific-agents)
  - [Versioning](#versioning)
  - [Automated updates](#automated-updates)
  - [Changelogs](#changelogs)
- [Opinionated app pipeline](#opinionated-app-pipeline)
- [Opinionated infrastructure pipeline](#opinionated-infrastructure-pipeline)
- [Application specific infrastructure](#application-specific-infrastructure)
- [Nightly pipeline](#nightly-pipeline)
- [PR label behaviour](#pr-label-behaviour)
- [Performance Testing with Dynatrace and Gatling](#performance-testing-with-dynatrace-and-gatling)
- [Non-Deployable App](#non-deployable-app)
- [Release on merge](#release-on-merge)
- [Building and Testing](#building-and-testing)
- [Tool versions](#tool-versions)
- [Contract testing with Pact](#contract-testing-with-pact)
- [Troubleshooting](#troubleshooting)
- [Recovery After Failed Builds](#recovery-after-failed-builds)
- [Library controls](#library-controls)
- [Contributing](#contributing)

## How is this used?
Code in this library are loaded at runtime by Jenkins.
Jenkins is already configured to point to this repository.
See [Jenkins Shared Libraries](https://jenkins.io/doc/book/pipeline/shared-libraries/)

To get an understanding of the directory structure within this repository, please refer to [Directory Structure](https://www.jenkins.io/doc/book/pipeline/shared-libraries/#directory-structure)

To use this pipeline in your repo, you must import it in a Jenkinsfile

```groovy
  @Library('Infrastructure')
```

## Library versioning

Always pin this library to a released version in your Jenkinsfile. `@Library('Infrastructure')` with no version resolves to the `master` branch, which moves as new features land — an unpinned pipeline can break without any change on your side. See [Versioning](#versioning) for how to pin.

The most significant recent change is **environment-specific agents and managed identities**. This replaces the previous model, where a single shared identity was implicitly available to any pipeline stage on any agent, regardless of which environment it was targeting or what kind of work it was doing.

### Environment specific agents

Azure work is now routed to agents scoped to the relevant environment, which authenticate using the managed identity for that environment — rather than inheriting broad access simply from where a pipeline stage happens to run.

In practice:

- The opinionated pipelines (`withPipeline`, `withInfraPipeline`, `withNightlyPipeline`) place their own stages on the correct agent automatically, starting on the agent for the branch's target environment (`preview` for a PR build, `aat` for `master`, or the branch's own environment for `demo`/`perftest`/`ithc`). Deployment/infrastructure stages hop onto the agent for whichever environment they're deploying to.
- A stage scheduled onto one environment's agent authenticates as that environment's identity. A stage deploying to AAT runs on, and authenticates as, the AAT identity — not a broad identity that can also reach production.
- Agent labels default to `ubuntu-<environment>`. This can be overridden per environment, or per product for the app pipeline (`withInfraPipeline` honours environment-level overrides only), if your team needs a different agent pool — check with plat ops before doing this.

You only need to act where your Jenkinsfile calls Azure directly, outside of the sections the opinionated pipeline already manages for you.

For temporary workspace-stash diagnostics, set the Jenkins environment variable `STASH_DIAGNOSTICS=true`. Before each environment-agent workspace stash, the library logs the total matching file count and recursive counts per top-level folder, with root files counted separately. The scan uses the stash's include/exclude patterns and requires the Pipeline Utility Steps `findFiles` step. It adds a workspace scan for each stash; unset the variable after testing. Stash contents are unchanged.

#### withSubscription

`withSubscription` now takes the product and the target environment, so the library can schedule the block onto the right agent and authenticate with the right identity:

```groovy
withSubscription(subscription, product, params.ENVIRONMENT) {
  // az / terraform commands run here, on an agent scoped to params.ENVIRONMENT,
  // authenticated as that environment's managed identity
}
```

### Versioning

The library is consumed via the standard Jenkins Shared Library mechanism:

```groovy
@Library('Infrastructure') _
```

With no version pin, this resolves to the `master` branch. Don't rely on that — `master` moves as features land, and your pipeline can break without any change on your side.

Pin an explicit release tag instead. Pinning means a change to the library cannot alter your pipeline until you merge a version bump:

```groovy
@Library('Infrastructure@2.8.0') _
```

Released versions are tagged on this repository — see the [tags list](https://github.com/hmcts/cnp-jenkins-library/tags). Existing tags up to `2.8.0` have no prefix; new releases from the automated release process (see [Changelogs](#changelogs)) are tagged `X.Y.Z`, e.g. `@Library('Infrastructure@2.9.0')`. You do not need to raise the bumps yourself — see [Automated updates](#automated-updates).

You can also point at a branch while testing a change to the library itself:

```groovy
@Library('Infrastructure@<your-branch-name>') _
```

Branch usage is validated against an allow-list, see [Library controls](#library-controls). This validation is skipped on Sandbox Jenkins; every other Jenkins instance, including Production, enforces it.

### Automated updates

This repository uses [Renovate](https://github.com/renovatebot/renovate) to keep its own dependencies current. The configuration extends the shared HMCTS config:

```json
{
  "extends": ["local>hmcts/.github:renovate-config"]
}
```

Custom managers are also configured to track specific Docker image references used within pipeline stages, such as the ZAP proxy images used by the security scan.

If your repository is configured for Renovate to manage Jenkins Shared Library versions, it can raise a pull request when a new version of this library is released — check with your team whether that manager is set up before relying on it, and review the linked release notes before merging.

### Changelogs

Every push to `master` drafts (or updates) a GitHub Release using [Release Drafter](https://github.com/release-drafter/release-drafter). Release notes are compiled automatically from the titles and labels of the pull requests merged since the last release, grouped into categories (breaking changes, features, fixes, dependency updates, documentation, maintenance).

Nothing is tagged on push. `CHANGELOG.md` is updated from the draft's notes on each push to `master` that resolves a new version, ahead of any tag being cut. A maintainer publishes the draft release separately, when a version is ready to cut — publishing is what creates the `X.Y.Z` tag that pipelines can pin to.

**If you consume the library:** check the [releases page](https://github.com/hmcts/cnp-jenkins-library/releases) before taking a version bump. Breaking changes are called out in their own section of the notes.

**If you contribute to the library:** the version bump and the changelog entry both come from your PR, so the title and labels matter.

| Label             | Version bump |
| ----------------- | ------------ |
| `breaking-change` | major        |
| `enhancement`     | minor        |
| `bug`             | patch        |
| `dependencies`    | patch        |
| `documentation`   | patch        |
| `chore`           | patch        |
| _(no label)_      | patch        |

Add `skip-changelog` to keep a PR out of the release notes entirely.

Write PR titles as the release note you want teams to read, because they are published verbatim.

`CHANGELOG.md` is generated by the release workflow, which prepends a section per version (creating the file on its first run). Leave it to the workflow rather than editing it by hand.

## Opinionated app pipeline

This library contains a complete opinionated pipeline that can build, test and deploy Java,
NodeJS and Python applications. The pipeline contains the following stages:

* Checkout
* Build
* Unit Test
* Security Checks
* Lint (nodejs only)
* Sonar Scan
* Docker build (for AKS deployments, optional ACR steps)
* Contract testing
* Deploy Dev
* High Level Data Setup - Dev
* Smoke Tests - Dev
* (Optional) API (gateway) Tests - Dev
* Deploy Prod
* High Level Data Setup - Production
* Smoke Tests - Production
* (Optional) API (gateway) Tests - Production

In this version, Java apps must use Gradle for builds and contain the `gradlew` wrapper
script and dependencies in source control. NodeJS apps must use Yarn. Python apps must use
[uv](https://docs.astral.sh/uv/) for package management and include a `.python-version` file
at the root of the repository.

The opinionated app pipeline supports Slack notifications when the build fails or is fixed - your team build channel should be provided.

Example `Jenkinsfile` to use the opinionated pipeline:
```groovy
#!groovy

@Library("Infrastructure")

def type = "java"          // supports "java", "nodejs", "angular" and "python"

def product = "rhubarb"

def component = "recipe-backend" // must match infrastructure module name

withPipeline(type, product, component) {
  enableSlackNotifications('#my-team-builds')
}
```

#### Build dependency caching

Dependency caching is enabled by default for Gradle and Yarn during the Build stage in the library version `2.9.0` or later.

It can be disabled with:
```groovy
withPipeline(type, product, component) {
  disableBuildCache()
}
```

#### Branch and Environment Mapping
The opinionated pipeline uses the following branch mapping to deploy applications to different environments.

Branch | Environment
--- | ---
`master` | `aat` then `prod`
`demo` | `demo`
`perftest` | `perftest`
PR branch| `preview`

#### Run Terraform plans against Production
By default terraform plans against production are executed on Pull Requests that have any terraform changes. Application teams
can opt out of this by:
1. For all PRs. Manually adding a topic `not-plan-on-prod` to the repo.
2. For a specific PR. Manually adding a label `not-plan-on-prod` to that PR.

If the Pull Request is being merged into these branches `demo`, `perftest`, and `ithc`. Terraform Plan will run against the corresponding environment NOT production.

Plans will only run against production on the Production Jenkins. It will NOT work on the Sandbox Jenkins as its “production” environment is sandbox.

#### Running tests through Azure Front Door

If you want tests in AAT / Stg environments to run via Azure Front Door, you must add configuration for your application to front door. Have a look at the [HMCTS Way](https://hmcts.github.io/cloud-native-platform/path-to-live/front-door.html#front-door-configuration).

Add a CNAME for your application that points to front door to [azure-private-dns](https://github.com/hmcts/azure-private-dns) and ensure it ends with `-staging`. See [example](https://github.com/hmcts/azure-private-dns/commit/8a2c978d5a07d17b2b138f62c488f89bdce70e51).

If a CNAME is not created in private DNS, Jenkins will create an A record and connect to your application on it's private IP instead.

For the Dev and Preview environments, you will also need to prevent External DNS from creating an A record in their respective DNS zones. To do this, update your helm values to add an annotation telling external-dns to ignore your ingress:

```
java:
  ingressAnnotations:
    external-dns.alpha.kubernetes.io/exclude: "true"
```

#### Secrets for functional / smoke testing
If your tests need secrets to run, e.g. a smoke test user for production then:

`${env}` will be replaced by the pipeline with the environment that it is being run in. In order to use this feature you **must use single quotes** around your string to prevent Groovy from resolving the variable immediately.

```groovy
def secrets = [
  'your-app-${env}': [
    secret('idam-client-secret', 'IDAM_CLIENT_SECRET')
  ],
  's2s-${env}'      : [
    secret('microservicekey-your-app', 'S2S_SECRET')
  ]
]

static LinkedHashMap<String, Object> secret(String secretName, String envVar) {
  [ $class: 'AzureKeyVaultSecret',
    secretType: 'Secret',
    name: secretName,
    version: '',
    envVariable: envVar
  ]
}

withPipeline(type, product, component) {
  ...
  loadVaultSecrets(secrets)
}
```

##### Overriding vault environment

In some instances vaults from a different environment could be needed. This is for example the case when deploying to `preview` environments, which should use `aat` vaults.

When enabled, `${env}` will be replaced by the overridden vault environment.

```groovy
def vaultOverrides = [
  'preview': 'aat',
  'spreview': 'saat'
]

def secrets = [
  'your-app-${env}': [
    secret('idam-client-secret', 'IDAM_CLIENT_SECRET')
  ],
  's2s-${env}'      : [
    secret('microservicekey-your-app', 'S2S_SECRET')
  ]
]

static LinkedHashMap<String, Object> secret(String secretName, String envVar) {
  [ $class: 'AzureKeyVaultSecret',
    secretType: 'Secret',
    name: secretName,
    version: '',
    envVariable: envVar
  ]
}

withPipeline(type, product, component) {
  ...
  overrideVaultEnvironments(vaultOverrides)
  loadVaultSecrets(secrets)
}
```

#### tf output for functional / smoke testing
Any outputs you add to `output.tf` are available as environment variable which can be used in smoke and functional tests.

If your functional tests require an environmental variable S2S_URL you can pass it in to functional test by adding it as a `output.tf`
````
output "s2s_url" {
  value = "http://${var.s2s_url}-${local.local_env}.service.core-compute-${local.local_env}.internal"
}
````
this output will be transposed to Uppercase s2s_url => S2S_URL and can then be used by functional and smoke test.

#### Security Checks

Calls `yarn test:nsp` so this command must be implemented in package.json

#### Smoke tests

To check that the app is working as intended you should implement smoke tests which call your app and check that the appropriate response is received.
This should, ideally, check the entire happy path of the application. Currently, the pipeline only supports Yarn to run smoketests and will call `yarn test:smoke`
so this must be implemented as a command in package.json. The pipeline exposes the appropriate application URL in the
`TEST_URL` environment variable and this should be used by the smoke tests you implement. The smoke test stage is
called after each deployment to each environment.

The smoke tests are to be non-destructive (i.e. have no data impact, such as not creating accounts) and a subset of component level functional tests.

If a smoke test only uses `TEST_URL` and does not require the secrets configured by `loadVaultSecrets`, it can avoid loading them for that stage:

```groovy
withPipeline(type, product, component) {
  loadVaultSecrets(secrets)
  disableSmokeTestSecrets()
}
```

The configured secrets remain available to deployment, functional and other test stages.

#### Docker test build for continuous functional and smoke tests

An application can configure running continuous smoke/functional tests on java app deployments managed through flux.

https://github.com/hmcts/chart-java/#smoke-and-functional-tests

To build docker images for this, add `enableDockerTestBuild()` in `Jenkinsfile_CNP`. `Static Checks/Container Build` stage in the pipeline will execute, including a test docker image.

A Docker test build was previously built by default however has been made optional for pipeline speed and reliability.

#### High level data setup

This can be used to import data required for the application.
The most common example is importing a CCD definition, but data requirements of a similar nature can be included using the same functionality.
Smoke and functional tests in non-production environments will run after the import allowing automated regression testing of the change.

By adding `enableHighLevelDataSetup()` to the Jenkinsfile, `High Level Data Setup` stages will be added to the pipeline.

```
#!groovy

@Library("Infrastructure")

def type = "java"
def product = "rhubarb"
def component = "recipe-backend"

withPipeline(type, product, component) {
  enableHighLevelDataSetup()
}

```

The opinionated pipeline uses the following branch mapping to import definition files to different environments.

Branch | HighDataSetup Stage
--- | ---
`master` | `aat` then `prod`
`PR` | `aat`
`perftest` | `perftest`
`demo` | `demo`
`ithc` | `ithc`

If your service is not yet built on prod, you can disable prod HighLevelDataSetup by setting `skipHighLevelDataSetupProd` flag to `true`.

```
  enableHighLevelDataSetup("", true)
```

#### Extending the opinionated pipeline

It is not possible to remove stages from the pipeline but it is possible to _add_ extra steps to the existing stages.

You can use the `before(stage)` and `after<Condition>(stage)` within the `withPipeline` block to add extra steps at the beginning or end of a named stage.

Conditions are:

* Success
* Failure
* Always

Valid values for the `stage` variable are as follows where `ENV` must be replaced by the [short environment name](#branch-and-environment-mapping)

 * checkout
 * build
 * test
 * securitychecks
 * sonarscan
 * deploy:ENV
 * smoketest:ENV
 * functionalTest:ENV
 * buildinfra:ENV
 * planinfra:ENV

E.g.

```groovy
withPipeline(type, product, component) {

  ...

  afterSuccess('checkout') {
    echo 'Checked out'
  }

  afterSuccess('build') {
    sh 'yarn setup'
  }
}
```

Extra steps run on the agent for the stage they're attached to, and authenticate as that stage's environment identity (see [Environment specific agents](#environment-specific-agents)). If a step needs to reach a *different* environment than the stage it's attached to, wrap it in `withSubscription` with the target product and environment so it hops onto the right agent.

#### API (gateway) tests

If your service contains an API (in Azure Api Management Service), you need to implement
tests for that API. For the pipeline to run those tests, do the following:

 - define `apiGateway` task (gradle/yarn) in you application
 - from your Jenkinsfile_CNP/Jenkinsfile_parameterized instruct the pipeline to run that gradle task:

  ```
  withPipeline(type, product, component) {
    ...
    enableApiGatewayTest()
    ...
  }
  ```

The API tests run after smoke tests.

#### E2E Tests on master branch

E2E tests can be enabled to run on the `master` branch after deployment to AKS environments (AAT and Production). To enable E2E tests, add `enableE2eTest()` to your `withPipeline` block:

```
withPipeline(type, product, component) {
  ...
  enableE2eTest()
  ...
}
```

E2E tests require the appropriate task to be defined in your application's build configuration:
- For Java: `e2eTest` task in build.gradle

The tests run after deployment to each environment (AAT and Production) on the master branch, after smoke tests and API gateway tests (if enabled).

#### Clear Helm Release

- By default your Helm resources are uninstalled to free up resources on the cluster.
- You can keep these resources by adding the **enable_keep_helm** label on your PR.
- If you want to keep the resources for master build, you can add the below flag to Jenkinsfile_CNP
  ```
  withPipeline(type, product, component) {
  ...
    disableCleanupOfHelmReleaseOnFailure()
  ...
  }
  ```

Please note that Pod logs are saved as artefacts in Jenkins before the Helm release is cleared.

#### Preview-only chart dependencies

Helm bundles every dependency into the published chart, including ones that are disabled by default. If your chart depends on other charts only so that a preview can deploy them alongside it, list them in the `hmcts.github.io/skip-publish` annotation and they are left out of the chart published to ACR and `hmcts-charts`:

```yaml
annotations:
  hmcts.github.io/skip-publish: ccd-core, ccd-definition-store-api
dependencies:
  - name: java
    version: 5.3.0
    repository: 'oci://hmctsprod.azurecr.io/helm'
  - name: ccd-core
    version: 9.3.0
    repository: 'oci://hmctsprod.azurecr.io/helm'
    condition: ccd-core.enabled
  - name: ccd-definition-store-api
    version: 1.6.31
    repository: 'oci://hmctsprod.azurecr.io/helm'
    condition: ccd-core.enabled
```

Use a dependency's alias if it has one, otherwise its name. Preview deploys are unaffected. The publish fails if an entry matches no dependency.

### Opinionated infrastructure pipeline

For infrastructure-only repositories e.g. "shared infrastructure" the library provides an opinionated infrastructure pipeline which will build Terraform files in the root of the repository.

The opinionated infrastructure pipeline supports Slack notifications when the build fails or is fixed - your team build channel should be provided.

It uses a similar branch --> environment strategy as the app pipeline but with some differences for PRs

Branch | Environment
--- | ---
`master` | `aat` then `prod`
`demo` | `demo`
`perftest` | `perftest`
PR branch| `aat` (plan only)


Example `Jenkinsfile` to use the opinionated infrastructure pipeline:
```groovy
#!groovy

@Library("Infrastructure") _

def product = "rhubarb"

withInfraPipeline(product) {

  enableSlackNotifications('#my-team-builds')

}
```

#### Optional parameters for the opinionated infratructure pipeline

You have the ability to pass extra parameters to the `withInfraPipeline`.

These parameters include:
| parameter name | description |
| --- | --- |
| component | https://hmcts.github.io/glossary/#component |
| expires | https://github.com/hmcts/terraform-module-common-tags#expiresafter |
| alwaysTerraformPlanOnPR | Always run a terraform plan, even if no terraform code changes detected |
| additionalPlanEnvironments | Extra environments to plan against on PR builds, e.g. `additionalPlanEnvironments('ithc', 'demo')` |

Example `Jenkinsfile` to use the opinionated infrastructure pipeline:
```groovy
#!groovy

@Library("Infrastructure") _

def product = "rhubarb"

//Optional
def component = "extra-detail"
def expiresAfter = "YYYY-MM-DD"

withInfraPipeline(product, component) {

  enableSlackNotifications('#my-team-builds')
  expires(expiresAfter)
  alwaysTerraformPlanOnPR()

}
```

The expiresAfter parameter is used in the **Sandbox environment** to tag resources with an end date after which they are no longer needed. They will then be automatically deleted after this date.

By default the tag value will be `now() + 14 days`.

If you want your resources to remain for longer than 14 days, you can override the parameter manually in your Jenkinsfile by specifying the `expiresAfter` parameter as a date in the format shown above.

For resources that must remain permanently, specify a value of `"3000-01-01"`

```
def expiresAfter = "3000-01-01"
```

`alwaysTerraformPlanOnPR` is designed to force terraform plan to run when targeting the AAT/Prod environment environment on a pull request.

By default, terraform plan will only run if changes are made to the terraform code.

This value forces a terraform plan on every run. This will add up to a minute to pipeline runtime but it will help detect terraform changes that might result from non-terraform code related changes such as library version changes or changes made manually to Azure resources in the portal.

Use `additionalPlanEnvironments('ithc')` inside `withInfraPipeline` to request extra
plan-only stages on PR builds. Multiple environments can be passed as separate
arguments: `additionalPlanEnvironments('ithc', 'demo')`. Supported names are
`aat`, `prod`, `demo`, `preview`, `perftest` and `ithc`; existing environment and
subscription overrides are honoured. Duplicate plans are skipped. Explicitly
requested plans run even when `not-plan-on-prod` disables the automatic target
plan. Terraform change detection still applies. Other branches keep their
existing deployment behaviour.

#### Extending the opinionated infratructure pipeline

It is not possible to remove stages from the pipeline but it is possible to _add_ extra steps to the existing stages.

You can use the `before(stage)` and `after<Condition>(stage)` within the `withInfraPipeline` block to add extra steps at the beginning or end of a named stage.

Conditions are:

* Success
* Failure
* Always

Valid values for the `stage` variable are as follows where `ENV` should be replaced by the short environment name:

 * checkout
 * buildinfra:ENV
 * planinfra:ENV

E.g.

```groovy
withInfraPipeline(product) {

  ...

  afterSuccess('checkout') {
    echo 'Checked out'
  }

  before('buildinfra:aat') {
    echo 'About to build infra in AAT'
  }
}
```

## Application specific infrastructure
It is possible for applications to build their specific infrastructure elements by providing `infrastructure` folder in application home directory containing terraform scripts to build that

For both app and infrastructure pipelines, plan-only infrastructure runs invoke `planinfra:ENV` callbacks, while plan-and-apply runs invoke `buildinfra:ENV` callbacks. This applies to `before`, `afterSuccess`, `afterFailure`, `afterAlways`, and deprecated `after` hooks. Previously, both modes used `buildinfra:ENV`; move any hooks intentionally needed during plan-only runs to `planinfra:ENV`. A successful plan must not trigger deployment hooks such as production BPMN uploads. Global failure handling and after-all reporting still run for plans.

The app pipeline retains its primary agent and workspace while infrastructure stages run on another environment's agent. These stages transfer only `infrastructure/**` and the root `.terraform-version`, using the usual stash exclusions. Source, coverage reports and dependency caches stay on the primary agent. The infrastructure workspace is not copied back; the named Terraform plan stash is still used between plan and apply. Terraform inputs and local dependencies must be under `infrastructure` or the transfer patterns must be extended. Infrastructure-only pipelines and other agent transfers are unchanged.

In case your infrastructure includes database creation there is a Flyway migration step available that will be triggered only if it's enabled inside `withPipeline` block via `enableDbMigration()` function. By default this step is disabled

## Nightly pipeline

The intent of the Nightly Pipeline is to run dependency checks on a nightly basis against the AAT environment as well as some optional tests.

Example block to enable tests:
```
withNightlyPipeline(type, product, component) {

  // add this!
  enableCrossBrowserTest()
  enableFortifyScan()
}
```

Dependency checks are mandatory and will be included in all pipelines. The tests stages are all 'opt-in' and can be added or removed based on your needs.

In the nightly pipeline `enableFortifyScan()` runs the Fortify scan before the test stages, which wait for it to finish. Use `enableFortifyScan('', true)` (or `enableFortifyScan('<vault>', true)`) instead to run it alongside the test stages, in a separate `@fortify` workspace with a fresh checkout. `fortify-scan` callbacks then run in that workspace, so they cannot rely on build output or files from other stages.

You can also call `enableFortifyScan()` inside a `withPipeline` block. When enabled there, the Fortify scan runs in parallel with the other static checks in the `Static checks / Container build` stage of the regular pipeline and, by default, does not fail the pipeline.

When Fortify completes, the pipeline archives:
- `Fortify Scan/FortifyScanReport.html` (summary produced by the Fortify client)
- `Fortify Scan/FortifyVulnerabilities.html` and `Fortify Scan/FortifyVulnerabilities.json` (per-issue details fetched from FoD)

If your repo does not already provide a `fortifyScan` script/task, the library falls back to a built-in FoD API runner (zips the workspace, starts a static scan, and writes `Fortify Scan/FortifyScanReport.html`). The scan runner resolves `releaseId` from `FORTIFY_RELEASE_ID`, `config/fortify-client.properties`, or by looking up a FoD release whose name matches the repository name (derived from `GIT_URL`).

To force the built-in scan runner (even if the repo has its own `fortifyScan` hook), set `FORTIFY_SCAN_RUNNER=library`. Default is `auto` (use repo hook if present, otherwise library runner).

Authentication for the per-issue vulnerability fetch uses FoD OAuth `client_credentials` with `FORTIFY_OAUTH_CLIENT_ID`/`FORTIFY_OAUTH_CLIENT_SECRET` (client id/secret).

`withFortifySecrets(...)` loads Fortify scan credentials from Azure Key Vault secrets `fortify-on-demand-username`/`fortify-on-demand-password` and exports them as `FORTIFY_USER_NAME`/`FORTIFY_PASSWORD`.

`withFortifyOAuthSecrets(...)` binds the Jenkins `usernamePassword` credential `fortify-on-demand-oauth` (override via `FORTIFY_OAUTH_CREDENTIALS_ID`) and exports it as `FORTIFY_OAUTH_CLIENT_ID`/`FORTIFY_OAUTH_CLIENT_SECRET`.


The standard AKS functional-test timeout defaults to 40 minutes, with a maximum of
120 minutes (2 hours). Values above this maximum are rejected. Override it in
your `Jenkinsfile` using `functionalTestTimeout`:

```groovy
withPipeline('java', product, component) {
  functionalTestTimeout(65) // minutes
}
```

Full functional tests use the separate `enableFullFunctionalTest(timeout)` setting.

All available test stages are detailed in the table below:

TestName | How to enable | Example
--- | --- | ---
 CrossBrowser | Add package.json file with "test:crossbrowser" : "Your script to run browser tests" and call enableCrossBrowserTest()| [CrossBrowser example](https://github.com/hmcts/nfdiv-frontend/blob/aea2aa8429d3c7495226ee6b5178bde6f0b639e4/package.json#L31)
 FortifyScan | Call enableFortifyScan() | [Java example](https://github.com/hmcts/ccd-user-profile-api/pull/409/files) <br>[Node example](https://github.com/hmcts/ccd-case-management-web/pull/1102/files)
 Performance* | Add Gatling config and call enablePerformancetest() | [Example Gatling config](https://github.com/hmcts/sscs-performance/tree/64168f527add681d8a2853791a0508b7997fbb1b/src/gatling)
 SecurityScan | Call enableSecurityScan() | [Web Application example](https://github.com/hmcts/sds-toffee-frontend/pull/119) <br>[API example](https://github.com/hmcts/sds-toffee-recipes-service/pull/135)
 Mutation | Add package.json file with "test:mutation": "Your script to run mutation tests" and call enableMutationTest() | [Mutation example](https://github.com/hmcts/pcq-frontend/blob/77d59f2143c91502bec4a1690609b5195cc78908/package.json#L30)
 FullFunctional | Call enableFullFunctionalTest() | [FullFunctional example](https://github.com/hmcts/nfdiv-frontend/blob/aea2aa8429d3c7495226ee6b5178bde6f0b639e4/Jenkinsfile_nightly#L48)
 E2eTest | Call enableE2eTest() | [E2eTest Example](https://github.com/hmcts/cnp-jenkins-library/blob/4443f834ae16c5eab4e081a8553f0c5829e5ef5b/testResources/exampleAngularNightlyPipeline.jenkins#L14)

*Performance tests use Gatling. You can find more information about the tool on their website https://gatling.io/.

You can customise the zap proxy scans of your application by passing through options to the security scanning scripts using the `urlExclusions` parameter in your Jenkinsfile.

Pass this parameter to the `enableSecurityScan` block to customise the zap proxy scans.

```
properties([
    parameters([
        string(name: 'ZAP_URL_EXCLUSIONS', defaultValue: "-config globalexcludeurl.url_list.url\\(1\\).regex=\\'.*jquery-3.5.1.min.js${'$'}\\' -config globalexcludeurl.url_list.url\\(2\\).regex=\\'.*/assets/images.*\\' -config globalexcludeurl.url_list.url\\(3\\).regex=\\'.*/assets/stylesheets.*\\' -config globalexcludeurl.url_list.url\\(4\\).regex=\\'.*/assets/javascripts.*\\' -config globalexcludeurl.url_list.url\\(5\\).regex=\\'.*/ruxitagentjs_.*\\' -config globalexcludeurl.url_list.url\\(6\\).regex=\\'.*/terms-and-conditions.*\\' -config globalexcludeurl.url_list.url\\(7\\).regex=\\'.*/privacy-policy.*\\' -config globalexcludeurl.url_list.url\\(8\\).regex=\\'.*/contact-us.*\\' -config globalexcludeurl.url_list.url\\(9\\).regex=\\'.*/login.*\\' -config globalexcludeurl.url_list.url\\(10\\).regex=\\'.*/cookies.*\\' -config globalexcludeurl.url_list.url\\(11\\).regex=\\'.*/cookie-preferences.*\\' -config globalexcludeurl.url_list.url\\(12\\).regex=\\'.*jquery-3.4.1.min.js${'$'}\\'")
    ])
])

def urlExclusions = params.ZAP_URL_EXCLUSIONS

withNightlyPipeline(type, product, component) {

  // add this!
  enableSecurityScan(
    urlExclusions: urlExclusions
  )
}
```

You can find an example in [idam-web-public](https://github.com/hmcts/idam-web-public/blob/717c9755f33780f91f5006337c57fca4e0acf897/Jenkinsfile_nightly)

The current state of the Nightly Pipeline is geared towards testing both frontend and backend applications served by NodeJS, AngularJS and Java APIs.

The pipeline will automatically detect whether your application is node based or gradle based and run the appropriate security tests based on that.

Gradle based applications are more commonly used in the backend but if your frontend application is gradle based, you can pass `scanType: "frontend"` to indicate this is the case and run the frontend specific security script instead of the default backend specific script.

```
withNightlyPipeline(type, product, component) {
  enableSecurityScan(
    scanType: "frontend"
  )
}
```

If you have a requirement to customise the security script, you can place your own script in a folder called `ci` in your repo. Make sure to call the script `security.sh`.

The pipeline contains stages for application checkout, build and list of testing types. Jenkins triggers the build based on the Jenkins file configuration. In order to enable the Jenkins Nightly Pipeline, a file named `Jenkinsfile_nightly` must be included in the repository.

Create the `Jenkinsfile_Nightly`, import the Infrastructure library and use the `withNightlyPipeline` block.

When initially setting up the nightly pipeline for use in your repo, you should make use of the `nightly-dev` branch. You should also utilise this branch when debugging any issues that arise in the nightly pipeline.

#### Extending the test pipeline

You can use the `before(stage)` and `after<Condition>(stage)` within the `withNightlyPipeline` block to add extra steps at the beginning or end of a named stage.

Conditions are:

* Success
* Failure
* Always

```
withNightlyPipeline(type, product, component) {
  enableCrossBrowserTest()
  enableFullFunctionalTest()
  loadVaultSecrets(secrets)

  before('crossBrowserTest') {
    yarnBuilder.smokeTest()
  }

  afterAlways('crossBrowserTest') {
    steps.archiveArtifacts allowEmptyArchive: true, artifacts: 'functional-output/crossbrowser/reports/**/*'
  }

  afterAlways('fullFunctionalTest') {
    steps.archiveArtifacts allowEmptyArchive: true, artifacts: 'functional-output/functional/reports/**/*'
  }
}
```



## Enabling nightly checks on pull requests

It is possible to trigger optional full functional tests, performance tests, fortify scans and security scans on your PRs. To trigger a test, add the appropriate label(s) to your pull request in GitHub:

- `enable_full_functional_tests`
- `enable_performance_test`
- `enable_e2e_test`
- `enable_fortify_scan`
- `enable_security_scan`

#### If you add a label for a test which is not configured within your application, the build will fail.

Some tests may require additional configuration - copy this from your `Jenkinsfile_nightly` to your `Jenkinsfile_CNP`.

The fortify scan will be triggered in parallel as part of the Tests/Checks/Container Build stage.

## PR label behaviour

### `only_deploy`

Add `only_deploy` to a PR when you want to deploy to preview quickly without running the full set of tests and checks.

Behaviour:
- Skips `Unit tests`, `Sonar scan`, `Fortify scan`, and `Pact tests`.
- Leaves deployment in place by skipping Helm uninstall
- Above tests must still pass to enable merge to master/main

### `pr-values:<name>`

Add labels in the format `pr-values:<name>` to include extra Helm values files during PR deployments.

Behaviour:
- For each matching label, the pipeline looks for:
  - `charts/<product>-<component>/values.<name>.<environment>.template.yaml`
- If found, it renders and includes that values file in the Helm install/upgrade for the PR deployment.

Example:
- Label: `pr-values:nightly`
- File expected: `charts/product-component/values.nightly.preview.template.yaml`

### PR labels
The following labels do not require additional configuration and can be used to change pipeline behaviour.

Label/Topic | Effect | Applies to
--- | --- | ---
`enable_keep_helm` | Keeps deployed Helm release/resources instead of uninstalling at end of PR run. | PR pipelines
`only_deploy` | Skips tests and checks including unit, sonar, fortify, pact; keeps deployment up and intentionally fails to prevent merge. | PR pipelines
`pr-values:<name>` | Includes `values.<name>.<environment>.template.yaml` in PR Helm deployment values when present. | PR pipelines
`not-plan-on-prod` (label) | Skips extra Terraform plan against prod/base environment. | PR and infra PR pipelines
`not-plan-on-prod` (repo topic) | Same as label above, applied repo-wide. | PR and infra PR pipelines

## Performance Testing extension for Smart Slack Alerts & Automatic Rerun on Fail
Additional parameters have been added to enablePerformanceTest as follows:
- enablePerformanceTest(timeout=30, perfGatlingAlerts=true, perfRerunOnFail=true)
- *perfGatlingAlerts will activate alerts to slack channel performance-alerts if a test fails more than 3 days in a row.
- *perfRerunOnFail will activate 1 rerun of a failed test which will start a new stage on the pipeline test.

The above features utilise 2 reusable functions:
- performanceCheckIfTestFailed({Slack channel name}) - This alerts a slack channel of 3 or more fails in a row.
- sendSlackMessage({user}, {colour}, {body})
- *user is the slack channel
- *colour can be warning or danger
- *body is any text

## Performance Testing with Dynatrace and Gatling

The pipeline supports running performance tests as part of your deployment to AAT or perftest environments. There are two types of performance tests available:

### Dynatrace Synthetic Tests
Dynatrace synthetic tests are browser-based tests that monitor your application from the user's perspective. These run in Dynatrace and check response times, availability, and functional correctness.

### External Gatling Load Tests
Gatling tests run load tests against your application from a separate Git repository. This lets teams maintain centralised performance test suites that can be reused across multiple services.

### Enabling Performance Tests

Add the following to your `Jenkinsfile_CNP`:

```groovy
withPipeline(type, product, component) {

  // Enable Dynatrace synthetic tests
  enablePerformanceTestStages(
    timeout: 15,
    configPath: 'src/test/performance/config/config.groovy'
  )

  // Enable Gatling load tests from external repo
  enableGatlingLoadTests(
    repo: 'https://github.com/hmcts/your-performance-tests.git',
    branch: 'main',
    simulation: 'uk.gov.hmcts.yourapp.simulation.LoadTest',
    timeout: 10
  )

  // Optionally enable Site Reliability Guardian evaluation
  enableSrgEvaluation(
    serviceName: 'your-service-name',
    failureBehavior: 'warn'  // 'fail', 'warn', or 'ignore'
  )

  // Optionally create IDAM test user for performance tests
  enableIdamTestUser(
    email: 'perf.test.caseworker@testmail.com',
    forename: 'Performance',
    surname: 'Tester',
    password: 'PerfTest1!',
    roles: ['caseworker', 'caseworker-employment', 'caseworker-employment-englandwales']
  )
}
```

### Performance Test Configuration

For Dynatrace tests, create a config file in your service repo (default location: `src/test/performance/config/config.groovy`):

```groovy
// config.groovy

// ====== Set up default values ======
this.dynatraceMetricType = 'service-application'
this.dynatraceMetricTag = 'namespace:'

//Preview Config
this.dynatraceSyntheticTestPreview = "SYNTHETIC_TEST-ABC123"
this.dynatraceDashboardIdPreview = "DASHBOARD-123"
this.dynatraceDashboardURLPreview = "https://your-preview-dashboard-url"
this.dynatraceEntitySelectorPreview = 'type(service),tag(\\"[Kubernetes]namespace:\\"),tag(\\"Environment:PREVIEW\\"),entityId(\\"\\")'

//AAT Config
this.dynatraceSyntheticTestAAT = "SYNTHETIC_TEST-ABC123"
this.dynatraceDashboardIdAAT = "DASHBOARD-123"
this.dynatraceDashboardURLAAT = "https://your-aat-dashboard-url"
this.dynatraceEntitySelectorAAT = 'type(service),tag(\\"[Kubernetes]namespace:\\"),tag(\\"Environment:AAT\\"),entityId(\\"\\")'

//Perftest Config
this.dynatraceSyntheticTestPerfTest = "SYNTHETIC_TEST-ABC123"
this.dynatraceDashboardIdPerfTest = "DASHBOARD-123"
this.dynatraceDashboardURLPerfTest = "https://your-perftest-dashboard-url"
this.dynatraceEntitySelectorPerfTest = 'type(service),tag(\\"[Kubernetes]namespace:\\"),tag(\\"Environment:PERF\\"),entityId(\\"\\")'
```

### Gatling Test Repository

Your external Gatling repository must:
- Have Gradle with `gatling-gradle-plugin` or `gradle-gatling-plugin`
- Read `TEST_URL` from the environment to target the correct deployment
- Define test parameters (users, duration, ramp) in `build.gradle` rather than the pipeline

Example Gatling `build.gradle`:
```gradle
gatling {
  simulations = {
    include 'uk/gov/hmcts/**/*.scala'
  }
}
```

### Secrets Required

Performance tests require Dynatrace API tokens stored in Azure KeyVault (`et-perftest` or your product-specific vault):
- `perf-synthetic-monitor-token` - For triggering and monitoring synthetic tests
- `perf-metrics-token` - For sending release metrics
- `perf-event-token` - For posting build events
- `perf-synthetic-update-token` - For enabling/disabling synthetic tests

These are automatically loaded by the pipeline from the shared perftest vault.

### When Tests Run

Performance test stages run:
- **Preview environment**: After deployment (for PR branches)
- **AAT environment**: After deployment (for master branch)
- **Perftest environment**: After deployment (for perftest branch)

Tests can run in parallel (Dynatrace and Gatling at the same time) or individually depending on which you've enabled.

### Site Reliability Guardian (SRG)

SRG evaluates performance test results against quality gates you define in Dynatrace. You can configure what happens when tests fail:
- `fail` - Pipeline fails if SRG thresholds are breached
- `warn` - Pipeline marked as unstable (default)
- `ignore` - Results logged but build continues

Note: SRG evaluation is not yet fully implemented - the structure is in place for future use.

### Test Reports

Gatling test reports are automatically uploaded to Azure Blob Storage and CosmosDB. You can view them at:
```
https://buildlog-storage-account.blob.core.windows.net/performance/{product}-{component}/{environment}
```

For external Gatling tests, reports are uploaded to:
```
https://buildlog-storage-account.blob.core.windows.net/performance/perfInBuildPipeline/{product}-{component}/{environment}
```

### Creating IDAM Test Users

For performance testing, you can create test users in IDAM using the `createIdamTestUsers` pipeline function.

**Important**: This function only runs in **AAT and Preview environments** (both use AAT IDAM). In other environments, it logs a message and returns null without creating users.

#### Prerequisites

1. Store the full IDAM testing-support URL in KeyVault as `idam-test-support-url`
2. This is already added to the shared rpe-shared-perftest KV which the performance stages load secrets from

#### Usage Example

```groovy
def secrets = [
  secret('idam-test-support-url', 'IDAM_TEST_SUPPORT_URL')
]

withAzureKeyvault(azureKeyVaultSecrets: secrets, keyVaultURLOverride: 'https://your-vault-aat.vault.azure.net/') {
  def testUser = createIdamTestUsers(
    email: 'caseworker@testmail.com',
    forename: 'Case',
    surname: 'Worker',
    password: 'Caseworker1!',
    roles: ['caseworker', 'caseworker-employment', 'caseworker-employment-englandwales']
  )

  // Store credentials for use in tests
  if (testUser) {
    env.TEST_USER_EMAIL = testUser.email
  }
}
```

#### Password Requirements

IDAM requires passwords to have:
- Minimum 8 characters
- At least one uppercase letter
- At least one lowercase letter
- At least one number
- At least one special character

#### Idempotent User Creation

If a user already exists (409 Conflict), the function will **continue the build** and use the existing user. This makes user creation idempotent - you can safely call it multiple times with the same email without failing the build.

The response will include `existed: true` to indicate the user already existed:
```groovy
def user = createIdamTestUsers(email: 'existing@testmail.com', ...)
if (user.existed) {
  echo "Using existing user: ${user.email}"
} else {
  echo "Created new user: ${user.email}"
}
```

#### Environment Behaviour

The function automatically checks the environment:

- **AAT/Preview**: User creation proceeds (both use AAT IDAM)
- **Other environments**: Returns `null` and logs a message - build continues normally

This means you can safely call it in any environment without conditional logic:

```groovy
def testUser = createIdamTestUsers(email: 'test@example.com', ...)

if (testUser) {
  echo "Test user available: ${testUser.email}"
} else {
  echo "Test user creation skipped (not AAT/Preview)"
}
```

#### Integration with Performance Tests

The recommended approach is to use `enableIdamTestUser()` in your pipeline configuration (see [Performance Testing](#performance-testing-with-dynatrace-and-gatling) section above). This automatically creates the test user during the Dynatrace Performance Setup stage and makes credentials available via environment variables:

```groovy
withPipeline(type, product, component) {
  enablePerformanceTestStages(
    configPath: 'src/test/performance/config/config.groovy'
  )

  enableIdamTestUser(
    email: 'perf.test.caseworker@testmail.com',
    forename: 'Performance',
    surname: 'Tester',
    password: 'PerfTest1!',
    roles: ['caseworker', 'caseworker-employment']
  )
}
```

The test user is created automatically, and credentials are stored in:
- `TEST_USER_EMAIL` - The user's email address
- `TEST_USER_PASSWORD` - The user's password

Your Gatling tests or functional tests can access these environment variables directly.

## Cron Jobs
You need to add `nonServiceApp()` method in `withPipeline` block to skip service specific steps in the pipeline.

```groovy
#!groovy

@Library("Infrastructure")

withPipeline(type, product, component) {
    nonServiceApp()
}
```

## Non-Deployable App
You need to add `nonDeployableApp()` method in `withPipeline` block to skip deployments.

```groovy
#!groovy

@Library("Infrastructure")

withPipeline(type, product, component) {
  nonDeployableApp()
}
```

## Release on merge
You need to add `releaseOnMerge()` method in `withPipeline` to automatically trigger a release pipeline when changes are merged to master if the gradle version number has been updated.

```groovy
#!groovy

@Library("Infrastructure")

withPipeline(type, product, component) {
  releaseOnMerge()
}
```

## Building and Testing
This is a Groovy project, and gradle is used to build and test.

Run
```bash
$ ./gradlew build
$ ./gradlew test
```

Alternatively, you can use the gradle tasks from within a container using the following script:

```bash
$ ./start-docker-groovy-env
```

Then you can run the build and test tasks as described above.

## Container build

If you use AKS deployments, a docker image is built and pushed remotely to ACR.

You can optionally make this build faster by using explicit ACR tasks, in a `acb.tpl.yaml` file located at the root of your project (watch out, the extension is .yaml, not .yml).

This is particularly effective for nodejs projects pulling loads of npm packages.

Here is a sample file, assuming you use docker multi stage build:

```yaml
# ./acb.tpl.yaml
version: 1.0-preview-1
steps:
  # Pull previous build images
  # This is used to leverage on layers re-use for the next steps
  - id: pull-base
    cmd: docker pull {{.Run.Registry}}/product/component/base:latest || true
    when: ["-"]
    keep: true
  # (Re)create base image
  - id: base
    build: >
      -t {{.Run.Registry}}/product/component/base
      --cache-from {{.Run.Registry}}/product/component/base:latest
      --target base
      .
    when:
      - pull-base
    keep: true
  # Create runtime image
  - id: runtime
    build: >
      -t {{.Run.Registry}}/{{CI_IMAGE_TAG}}
      --cache-from {{.Run.Registry}}/product/component/base:latest
      --target runtime
      .
    when:
      - base
    keep: true
  # Push to registry
  - id: push-images
    push:
      - "{{.Run.Registry}}/product/component/base:latest"
      - "{{.Run.Registry}}/{{CI_IMAGE_TAG}}"
    when:
      - runtime
```

Properties expanded by Jenkins:

| Property matcher    |                                                                                                            |
| ------------------- | ---------------------------------------------------------------------------------------------------------- |
| `{{CI_IMAGE_TAG}}`  | is the stadard name of the runtime image                                                                   |
| `{{REGISTRY_NAME}}` | is the registry name, e.g. hmcts of hmctssandbox. Useful if you want to pass it as `--build-arg` parameter |


If you want to learn more about ACR tasks, [here is the documentation](https://docs.microsoft.com/en-gb/azure/container-registry/container-registry-tasks-reference-yaml).

## Tool versions

Some basic versions of tools are installed on the [Jenkins agent VM images](https://github.com/hmcts/jenkins-packer/blob/master/jenkins-agent-centos-7.4-x86_64.json) but we try to use version managers where possible, so that applications can update independently and aren't stuck using old versions forever.

### Java
Java 11 is installed on the Jenkins agent.

### Node.JS
[nvm](https://github.com/nvm-sh/nvm) is used, place a `.nvmrc` file at the root of your repo containing the version you want. If it isn't present we fallback to whatever is on the Jenkins agent, currently the latest 8.x version.

### Python
[uv](https://docs.astral.sh/uv/) is used for package management. Place a `.python-version` file at the root of your repo containing the Python version you want (e.g. `3.13`). The pipeline enforces the use of supported Python versions — currently `3.13`. The `.python-version` file is also read by uv locally.

### Terraform
[tfenv](https://github.com/tfutils/tfenv) is used, place a `.terraform-version` file in your infrastructure folder for app pipelines, and at the root of your repo for infra pipelines. If this file isn't present we fallback to v0.11.7.

## Camunda Deployments from separate Camunda Process repo

#### Usage

You can activate the testing and deployment of Camunda files using the `withCamundaOnlyPipeline()` method
This particular method is designed to be used with a separate Camunda repo, as opposed to Camunda files in the app repo.
It has been configured to find BPMN and DMN files in the repo, and create the deployment in Camunda if there are changes.

It will run unit and security tests on PRs, and will upload these DMN/BPMN files to Camunda once merged.

Example of usage
```groovy

/* … */
def s2sServiceName = "wa_task_configuration_api"

withCamundaOnlyPipeline(type, product, component, s2sServiceName, tenantId) {
  /* … */
}
```

These s2s Service Names can be found in the camunda-bpm repo: https://github.com/hmcts/camunda-bpm/blob/d9024d0fe21592b39cd77fd6dbd5c2e585e56c59/src/main/resources/application.yaml#L58, eg. unspec-service, wa_task_configuration_api etc.

Tenant ID can also be checked from the camunda-bpm repo: https://github.com/hmcts/camunda-bpm/blob/master/src/main/resources/application.yaml#L47 eg. wa, ia, civil-unspecified etc.


## Contract testing with Pact

#### Usage

You can activate contract testing lifecycle hooks in the CI using the `enablePactAs()` method.

The different hooks are based on roles that you can assign to your project: `CONSUMER` and/or `PROVIDER` and/or 'CONSUMER_DEPLOY_CHECK' (to be used in conjunction with CONSUMER role). A common broker will be used as well as the naming and tagging conventions.

Here is an example of a project which acts a consumer and provider (for example a backend-for-frontend):

```groovy
import uk.gov.hmcts.contino.AppPipelineDsl

/* … */

withPipeline(product) {

  /* … */

  enablePactAs([
    AppPipelineDsl.PactRoles.CONSUMER,
    AppPipelineDsl.PactRoles.PROVIDER,
    AppPipelineDsl.PactRoles.CONSUMER_DEPLOY_CHECK
  ])
}
```

The following hooks will then be ran before the deployment:

| Role           | Order | Yarn                           | Gradle                                      | Active on branch |
| -------------- | ----- | ------------------------------ | ------------------------------------------- | ---------------- |
| `CONSUMER`     | 1     | `test:pact:run-and-publish`    | `runAndPublishConsumerPactTests`            | Any branch       |
| `PROVIDER`     | 2     | `test:pact:verify-and-publish` | `runProviderPactVerification publish true`  | `master` only    |
| `PROVIDER`     | 2     | `test:pact:verify`             | `runProviderPactVerification publish false` | Any branch       |
| `CONSUMER_DEPLOY_CHECK` | 3     | `test:can-i-deploy:consumer`   | `canideploy`                                | Any branch       |

#### Notes

The Pact broker url and other parameters are passed to these hooks as following:

- `yarn`:
  - `PACT_BROKER_URL`
  - `PACT_CONSUMER_VERSION`/`PACT_PROVIDER_VERSION`
- `gradlew`:
  - `-Ppactbroker.url`
  - `-Ppact.consumer.version`/`-Ppact.provider.version`
  - `-Ppact.verifier.publishResults=${onMaster}` is passed by default for providers

🛎️  `onMaster` is a boolean that is true if the current branch is `master`
🛎️  It is expected that the scripts are responsible for figuring out which tag or branch is currently tested.

## Keep environment specific branches in sync with master

#### Usage

The environment specific branches such as demo, ithc and perftest are set by default to automatically be synced with master branch. If the branch doesn't exist it will not be synced.

By using the `syncBranchesWithMaster()` method in Application, Infrastructure and Camunda pipelines, you can manually override what environment branches are synced. Setting the value to '[]' will disable the sync for all branches. This method will be invoked in the master build and execute as the last stage in the build.

Example of overriding branches
```groovy

def branchesToSync = ['demo', 'perftest']

withPipeline(type, product, component) {
  syncBranchesWithMaster(branchesToSync)
}

```
Example of disabling sync
```groovy

def branchesToSync = []

withPipeline(type, product, component) {
  syncBranchesWithMaster(branchesToSync)
}

```

## Import terraform modules created using template deployment to native Terraform resources
#### Usage

Terraform AzureRM provider now supports new resource types, which were previously created using Azure Template Deployment.

Currently, resources created using the following modules can be imported:

* Service Bus Namespace (https://github.com/hmcts/terraform-module-servicebus-namespace)
* Service Bus Topic (https://github.com/hmcts/terraform-module-servicebus-topic)
* Service Bus Queue (https://github.com/hmcts/terraform-module-servicebus-queue)
* Service Bus Subscription (https://github.com/hmcts/terraform-module-servicebus-subscription)

Platops have released new versions of these modules, where native terraform resource types are used. The new version is available in a separate branch in the respective repositories.

To consume the new modules, existing resources must be imported to the new module structure. The import will be automatically performed in the background if there are modules that needs to be imported. Users will notice a new stage "Import Terraform Modules" in the pipeline.

**NOTE:** The module's local name should **NOT** be changed for the import to work as expected. For example: ``` module "servicebus-namespace" { ... } ```. The local name "servicebus-namespace" should not be changed.

**Example:**

Build Console: https://sandbox-build.platform.hmcts.net/job/HMCTS_Sandbox_RD/job/rd-shared-infrastructure/job/sandbox/170/consoleFull

## Notes on Unit tests

Use JsonSlurperClassic instead of JsonSlurper when parsing loosely structured or untyped JSON to avoid errors, especially ones related to unit tests.
Add null checks and other checks when working with Jenkins provided objects or properties to make sure that things work across different environments.
Tests should include appropriate stubbing and mocking for anything that is pipeline specific to improve reliability. This helps prevent issues caused by recent updates to certain plugins.

## Troubleshooting

Any steps that you see in your Jenkins pipeline can be found within this repository.

If you search this repository for the command being run when a failure occurs, you can see where the command and it's associated variables are defined.

For example, pipelines are restricted to create resources via Terraform that have been pre-approved.

If your pipeline fails with an error message saying "this repo is using a terraform resource that is not allowed", you can search the repo for this message to see where the steps that throw this error are defined.

On searching for this, you will be directed to [/vars/approvedTerraformInfrastructure.groovy](https://github.com/hmcts/cnp-jenkins-library/blob/48109489e4a1075196142f9c1022c38be1f52ddf/vars/approvedTerraformInfrastructure.groovy#L47)

This file calls a class named [TerraformInfraApprovals](https://github.com/hmcts/cnp-jenkins-library/blob/48109489e4a1075196142f9c1022c38be1f52ddf/src/uk/gov/hmcts/pipeline/TerraformInfraApprovals.groovy#L23).

This file will point to the repository which defines, in json syntax, which infrastructure resources and modules are approved for use at the [global](https://github.com/hmcts/cnp-jenkins-config/blob/master/terraform-infra-approvals/global.json) and [project](https://github.com/hmcts/cnp-jenkins-config/blob/master/terraform-infra-approvals/bulk-scan-shared-infrastructure.json) level.

## Recovery After Failed Builds

Recovery is enabled by default for the app pipeline. No Jenkinsfile changes are
required to reuse successful work from the immediately previous failed build.

Recovery requires the same job, branch, repository, Git commit and shared-library
name/version, plus an explicit failed-pipeline record. Failure cause does not
limit recovery: clearly successful eligible steps can be reused after any
failure. Missing or ambiguous records and Cosmos query errors run the normal
pipeline. Existing metrics without explicit outcomes are not reused.
The first build using this library version records metrics needed by later builds.

The visible `Check previous build (Cosmos DB)` stage runs in parallel with
`ACR Migration Check`, after checkout and before compilation. It reports the
previous build checked, Cosmos record count, failed step outcomes and eligible
steps, or why no query was made.

Recovery skips the whole static-checks group, including unit tests, Sonar,
security checks and the Docker build, rather than individual steps. The
previous build must have an explicit successful group record or a valid record
showing that it reused the group from an earlier build. If a Dockerfile exists,
the image for this commit must still exist in ACR; otherwise the group runs normally.
Artifacts and test reports are not restored. Checkout, setup, compilation, image
promotion and deployment are not skipped by recovery. When the parallel test
track is enabled, recovery does not skip its separate tracks.

The Cosmos reader reuses the Azure Cosmos DB plugin's cached client and the
existing `cosmos-connection` credential, respecting `PIPELINE_METRICS_DATABASE`.
That credential needs query permission in addition to its existing write access.
Plugin/API incompatibility disables recovery for that build. The SDK client stays
on the controller and is never serialized into pipeline state.

Set the environment variable `DISABLE_BUILD_RECOVERY=true` to force a full build.
The app pipeline does not retry within the same build. Recovery applies only to
a newly triggered build; older retry-attempt metrics are not reused.
Reused steps emit `SKIPPED` metrics pointing to the previous build. These
records can be reused by subsequent builds with the same identity; recovery
trusts the previous skip without rechecking the original source build.

## Library Controls

Branches of this library used by pipelines are validated against an allow-list, to control which branches of this library can be used within HMCTS.

Branches must be allowed in the [yaml file](https://github.com/hmcts/cnp-jenkins-config/blob/master/allowed-library-branches.yml) otherwise, the pipeline will fail. This validation is skipped on Sandbox Jenkins; every other Jenkins instance, including Production, enforces it.

Temporary branches can include an optional `date_deadline` in the allow-list. Pipelines using the branch receive deprecation warnings before that date and fail once the deadline has passed. Permanent branches can omit the field.

When testing a change to the library itself, add your branch to this file (see [Contributing](#contributing)) and remove it again once the change has merged.

## Contributing

 1. Use the Github pull requests to make change
 2. Add your branch to the [library controls yaml file](https://github.com/hmcts/cnp-jenkins-config/blob/master/allowed-library-branches.yml)
 3. Test the change by pointing a repository, to the branch with the change, edit your `Jenkinsfile` like so:
```groovy
@Library('Infrastructure@<your-branch-name>') _
```

## Completed build archives

The application pipeline can queue a separate Jenkins job to copy failed build
records to Azure Blob Storage for PR, master and nightly builds. Successful,
unstable and aborted builds are ignored. Every failed build queues the root
Jenkins job named `Archive Completed Builds` after any agent retries are
exhausted.

Before queuing the archive job, the application and nightly pipelines add common
Gradle, Playwright, functional-test and pod-log outputs to the source build's
Jenkins artifacts. The archive job must call `archiveCompletedBuild` with the
parameters passed by `queueBuildArchive`:

```groovy
@Library('Infrastructure') _

archiveCompletedBuild(
  sourceBuildUrl: params.SOURCE_BUILD_URL,
  sourceJobName: params.SOURCE_JOB_NAME,
  sourceBuildNumber: params.SOURCE_BUILD_NUMBER,
  sourceBuildResult: params.SOURCE_BUILD_RESULT,
  sourceProduct: params.SOURCE_PRODUCT,
  sourceComponent: params.SOURCE_COMPONENT
)
```

The archive job waits for the source build to finish, then reads it directly
from the same Jenkins controller. It captures the complete console output,
build metadata, test-result metadata and artifact ZIP without a separate
Jenkins API credential. It uploads the resulting directory using the existing
`azureBlobUpload` step. Archive names include the final outcome and, when
Jenkins reports one, the failed stage, for example
`completed-build_43_FAILURE_Deploy_to_AKS`.

The following global environment variables configure the archive:

| Variable | Default | Purpose |
| --- | --- | --- |
| `BUILD_ARCHIVE_STORAGE_SUBSCRIPTION` | `sandbox` | Azure subscription alias |
| `BUILD_ARCHIVE_STORAGE_CREDENTIALS_ID` | `buildlog-storage-account` | Storage credential |
| `BUILD_ARCHIVE_STORAGE_CONTAINER` | `jenkins-build-archive` | Blob container |
| `BUILD_ARCHIVE_STORAGE_PREFIX` | `builds` | Path below the container |
| `BUILD_ARCHIVE_AGENT` | any agent | Label used by the archive job |
| `BUILD_ARCHIVE_LOCAL_ONLY` | `false` | Archive back to Jenkins instead of Azure for local testing |
| `BUILD_ARCHIVE_WAIT_TIMEOUT_MINUTES` | `300` | Maximum wait for the source build to finish |
| `BUILD_ARCHIVE_OPERATION_TIMEOUT_MINUTES` | `120` | Maximum time for capture and upload |
