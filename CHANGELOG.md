# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/).

## [2.19.1] - 2026-12-17

## :bug: Bug Fixes

- fix: run the parallel test track on a rebuild whose image already exists @linusnorton (#1625)

## [2.19.0] - 2026-12-11

## :rocket: Features

- feat: Added support for functional test timeout override @Ben-Edwards-cgi (#1622)

## [2.18.0] - 2026-12-09

## :rocket: Features

- feat: Added the ability to see terraform plans on other envs @Ben-Edwards-cgi (#1620)

## [2.17.1] - 2026-12-09

## :bug: Bug Fixes

- fix: Version mismatch @adusumillipraveen (#1621)

## [2.17.0] - 2026-12-09

## :rocket: Features

- feat: Add naggers for maximum versions of terraform providers @adusumillipraveen (#1618)

## [2.16.0] - 2026-11-26

## :rocket: Features

- feat: add PostgreSQL server nagger to jenkins library @SalimKainos (#1579)

## [2.15.0] - 2026-11-25

## :rocket: Features

- feat: Add deprecation warning for runtime versions of nodejs and java versions @adusumillipraveen (#1610)

## [2.13.7] - 2026-11-06

- Backward compatibility  Add allowed-library-branches.yml configuration @adusumillipraveen (#1604)

## [2.13.6] - 2026-11-03

## :bug: Bug Fixes

- fix: wait between health check attempts when the request fails @banderous (#1586)

## [2.14.0] - 2026-11-02

## :rocket: Features

- feat: Add deprecation warning for nodejs @adusumillipraveen (#1598)

## :bug: Bug Fixes

- fix:  Update allowed-library-branches.yml @adusumillipraveen (#1599)

## :wrench: Maintenance

- chore: adding publishGithubAppRateLimits groovy file @tmckillop95 (#1581)

## [2.13.5] - 2026-10-27

## :wrench: Maintenance

- chore: adding publishGithubAppRateLimits groovy file @tmckillop95 (#1581)

## [2.13.4] - 2026-10-23

## :bug: Bug Fixes

- 35961: fix nvm bootstrap options @playfair0319-moj (#1596)

## [2.13.3] - 2026-10-23

## :wrench: Maintenance

- chore:Allow cve-dashboard during pilot phase @endakelly (#1594)

## [2.13.2] - 2026-10-21



## [2.13.1] - 2026-10-20



## [2.13.0] - 2026-10-15

## :rocket: Features

- feat: use custom message for deprecated helm chart @JamieMcConnellKainos (#1585)

## :package: Dependency Updates

- deps: Fix Kubectl login for local\_account\_disabled AKS clusters @JakeM-Kainos (#1566)

## [2.12.3] - 2026-10-12

## :package: Dependency Updates

- deps: Fix Kubectl login for local\_account\_disabled AKS clusters @JakeM-Kainos (#1566)

## [2.12.2] - 2026-10-07

## :bug: Bug Fixes

- fix:avoid topic lookup for choosing metrics database @adusumillipraveen (#1575)

## [2.12.1] - 2026-10-07

## :bug: Bug Fixes

- fix: Temporarily disable shared-library tag verification @gunnertwin (#1574)

## [2.12.0] - 2026-10-05

## :rocket: Features

- feat: DTSPO-35207 Warn about unpinned, branch and to be deprecated versions, fail on deprecated versions @dawidstrozak (#1567)

## [2.11.2] - 2026-10-05

## :wrench: Maintenance

- Remove Cypress cache test branch allowlist @gunnertwin (#1570)

## [2.11.1] - 2026-10-02

## :wrench: Maintenance

- Temporarily allow Cypress cache test branch @gunnertwin (#1569)

## [2.11.0] - 2026-09-30

## :rocket: Features

- feat: DTSPO-35187 support crime-idam environments in the versioned library @manohar-hmcts (#1561)

## :bug: Bug Fixes

- fix: wait on workload rollouts, not a pod snapshot, on PR deploys @jasonpaige (#1565)

## [2.10.2] - 2026-09-30

## :bug: Bug Fixes

- fix: wait on workload rollouts, not a pod snapshot, on PR deploys @jasonpaige (#1565)

## [2.10.1] - 2026-09-25

- fix: DTSPO-35207 always allow release version tags @dawidstrozak (#1558)

## [2.10.0] - 2026-09-24

## :rocket: Features

- feat: DTSPO-35143 add nagger for deprecated terraform module branches @manohar-hmcts (#1550)

## [2.9.2] - 2026-09-24



## [2.9.1] - 2026-09-22



## [2.9.0] - 2026-09-21

- Feature/release drafter changelog from agents @gunnertwin (#1549)
- feat: add jenkins agent selector logic to use env based agent @gunnertwin (#1441)
- Remove unused Jenkins library allowlist entries @gunnertwin (#1546)
- Allow DTSPO-35113 backup library branch @gunnertwin (#1545)
- DTSPO-30107 - Update links to new confluence @endakelly (#1544)

## :rocket: Features

- feat: Reverse toggle so build cache plugin becomes enabled by default and can be optionally disabled @dawidstrozak (#1553)

## :bug: Bug Fixes

- fix: run pipeline tests on sandbox agent @gunnertwin (#1555)
- fix: restore release drafter baseline @gunnertwin (#1554)

## [2.8.1] - 2026-09-21

- Feature/release drafter changelog from agents @gunnertwin (#1549)
- feat: add jenkins agent selector logic to use env based agent @gunnertwin (#1441)
- Remove unused Jenkins library allowlist entries @gunnertwin (#1546)
- Allow DTSPO-35113 backup library branch @gunnertwin (#1545)
- DTSPO-30107 - Update links to new confluence @endakelly (#1544)

## :bug: Bug Fixes

- fix: restore release drafter baseline @gunnertwin (#1554)
