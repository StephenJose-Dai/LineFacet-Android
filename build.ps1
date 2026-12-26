$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
# Requires JDK 17+, Android SDK Platform 35 and network access to Gradle/Maven.
# If gradle is available use it, otherwise download the known compatible distribution.
$version = '8.9'
$gradle = Get-Command gradle -ErrorAction SilentlyContinue
if ($gradle) { $exe = $gradle.Source } else {
    $cache = Join-Path $PSScriptRoot '.build-tools'
    New-Item -ItemType Directory -Force $cache | Out-Null
    $exe = Join-Path $cache "gradle-$version\bin\gradle.bat"
    if (!(Test-Path $exe)) {
        $zip = Join-Path $cache "gradle-$version-bin.zip"
        $url = "https://services.gradle.org/distributions/gradle-$version-bin.zip"
        Invoke-WebRequest $url -OutFile $zip
        $expected = (Invoke-RestMethod "$url.sha256").Trim()
        if ((Get-FileHash $zip -Algorithm SHA256).Hash.ToLowerInvariant() -ne $expected.ToLowerInvariant()) { throw 'Gradle SHA256 mismatch' }
        Expand-Archive $zip $cache -Force
    }
}
# Unsigned unless RELEASE_KEYSTORE_FILE and RELEASE_KEYSTORE_PASSWORD are set.
& $exe :app:assembleRelease
if ($LASTEXITCODE -ne 0) { throw "Gradle failed: $LASTEXITCODE" }
Write-Host 'APK: app\build\outputs\apk\<arm64|armv7|x64|x86|universal>\release\'
