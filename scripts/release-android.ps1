<#
.SYNOPSIS
  The private deployment release command is not used by the public self-host project.
.DESCRIPTION
  Build from android/ with the Gradle Wrapper and sign with your own key.
  This checkout deliberately never writes the private family update feed.
  Canonical HomeMusic release format: tag v<versionName> (for example v1.0.11)
  and asset app-homemusic-release-<versionName>.apk (for example
  app-homemusic-release-1.0.11.apk); versionName must not contain "-fork".
#>
[CmdletBinding()]
param()
throw 'This public checkout does not publish private update feeds. See android/README.md for Gradle builds and signing; users choose their server inside the app.'
