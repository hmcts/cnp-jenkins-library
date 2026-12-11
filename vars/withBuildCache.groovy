#!groovy

def call(config, Closure body) {
  call(config, true, body)
}

// includeGradle=false leaves GRADLE_USER_HOME alone, for callers that share the workspace env with other branches
def call(config, boolean includeGradle, Closure body) {
  if (!config.buildCache) {
    body()
    return
  }

  def caches = []
  boolean cypressProject = false
  boolean puppeteerProject = false

  if (fileExists('yarn.lock')) {
    caches.addAll([
      arbitraryFileCache(
        path: 'node_modules',
        cacheName: 'yarn-node-modules',
        cacheValidityDecidingFile: 'yarn.lock,package.json,.yarnrc.yml',
        compressionMethod: 'TARGZ_BEST_SPEED'
      ),
      arbitraryFileCache(
        path: '.',
        includes: '.pnp.cjs,.pnp.loader.mjs,.yarn/install-state.gz',
        cacheName: 'yarn-pnp',
        cacheValidityDecidingFile: 'yarn.lock,package.json,.yarnrc.yml',
        compressionMethod: 'TARGZ_BEST_SPEED'
      )
    ])

    cypressProject = usesCypress()
    if (cypressProject) {
      caches.add(
        arbitraryFileCache(
          path: "${env.HOME}/.cache/Cypress".toString(),
          cacheName: 'cypress-binary',
          cacheValidityDecidingFile: 'yarn.lock,package.json,.yarnrc.yml',
          compressionMethod: 'TARGZ_BEST_SPEED'
        )
      )
    }

    puppeteerProject = usesPuppeteer()
    if (puppeteerProject) {
      caches.add(
        arbitraryFileCache(
          path: (env.PUPPETEER_CACHE_DIR ?: "${env.HOME}/.cache/puppeteer").toString(),
          cacheName: 'puppeteer-browser',
          cacheValidityDecidingFile: 'yarn.lock,package.json,.yarnrc.yml',
          compressionMethod: 'TARGZ_BEST_SPEED'
        )
      )
    }
  }

  if (includeGradle && fileExists('gradlew')) {
    env.GRADLE_USER_HOME = "${env.WORKSPACE}/.gradle-user-home"
    caches.addAll([
      arbitraryFileCache(
        path: '.gradle-user-home/caches/modules-2/files-2.1',
        cacheName: 'gradle-dependencies',
        cacheValidityDecidingFile: 'gradle/wrapper/gradle-wrapper.properties',
        compressionMethod: 'TARGZ_BEST_SPEED'
      ),
      arbitraryFileCache(
        path: '.gradle-user-home/wrapper/dists',
        cacheName: 'gradle-wrapper',
        cacheValidityDecidingFile: 'gradle/wrapper/gradle-wrapper.properties',
        compressionMethod: 'TARGZ_BEST_SPEED'
      )
    ])
  }

  if (caches) {
    cache(
      maxCacheSize: 2048,
      defaultBranch: 'master',
      caches: caches
    ) {
      if (cypressProject && fileExists('node_modules/.bin/cypress')) {
        String nvmSetup = fileExists('.nvmrc') ? '''
          export NVM_DIR='/home/jenkinsssh/.nvm'
          set -- --no-use
          . /opt/nvm/nvm.sh
          nvm install
        ''' : ''
        sh(
          label: 'Install Cypress binary',
          script: """
            set -e
            ${nvmSetup}
            node_modules/.bin/cypress install
          """.stripIndent()
        )
      }
      body()
      // Runs after body() so the browser exists before later stages use it and before the cache is saved.
      if (puppeteerProject) {
        String nvmSetup = fileExists('.nvmrc') ? '''
          set +e
          export NVM_DIR='/home/jenkinsssh/.nvm'
          . /opt/nvm/nvm.sh
          nvm install
          set -e
        ''' : ''
        // Yarn install state can be restored without Puppeteer's separately stored browser binary.
        // Rebuilding reruns Puppeteer's postinstall, which also works when Puppeteer is a transitive
        // dependency, unlike `yarn puppeteer`, and skips the download when the browser is present.
        // The build body's timeout has ended; bound setup and browser downloads separately.
        timeout(time: 15, unit: 'MINUTES') {
          sh(
            label: 'Install Puppeteer browser',
            script: """
              set -e
              ${nvmSetup}
              mkdir -p "\$HOME/.local/bin"
              corepack enable --install-directory "\$HOME/.local/bin"
              export PATH="\$HOME/.local/bin:\$PATH"
              yarn rebuild puppeteer
            """.stripIndent()
          )
        }
      }
    }
    return
  }

  echo 'Build cache enabled, but no supported lock or wrapper file was found'
  body()
}

private boolean usesCypress() {
  if (!fileExists('package.json')) {
    return false
  }

  def packageJson = readJSON(file: 'package.json')
  return packageJson.dependencies?.containsKey('cypress') ||
    packageJson.devDependencies?.containsKey('cypress')
}

private boolean usesPuppeteer() {
  // `yarn rebuild` is only available from Yarn 2, which projects configure with .yarnrc.yml.
  if (!fileExists('yarn.lock') || !fileExists('.yarnrc.yml')) {
    return false
  }

  return readFile('yarn.lock').readLines().any {
    it.startsWith('"puppeteer@') || it.startsWith('puppeteer@')
  }
}
