# Creates the release signing key once and writes what to store in GitHub Secrets.
param([string]$Out = (Join-Path $HOME 'linefacet-signing'))
$ErrorActionPreference = 'Stop'
$keytool = (Get-Command keytool -ErrorAction SilentlyContinue).Source
if (!$keytool) {
    $keytool = @("$env:JAVA_HOME\bin\keytool.exe", "$env:ProgramFiles\Android\Android Studio\jbr\bin\keytool.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
}
if (!$keytool) { throw '未找到 keytool，请先安装 JDK 17 或 Android Studio' }
$key = Join-Path $Out 'linefacet-release.keystore'
if (Test-Path $key) { throw "签名密钥已存在：$key，不会覆盖" }
New-Item -ItemType Directory -Force $Out | Out-Null
$bytes = New-Object byte[] 24
$random = [Security.Cryptography.RandomNumberGenerator]::Create()
$random.GetBytes($bytes)
$password = -join ($bytes | ForEach-Object { $_.ToString('x2') })
$env:LINEFACET_KEY_PASSWORD = $password
try {
    & $keytool -genkeypair -keystore $key -storetype PKCS12 -alias linefacet -keyalg RSA -keysize 4096 -validity 36500 -dname 'CN=LineFacet Android' -storepass:env LINEFACET_KEY_PASSWORD
    if ($LASTEXITCODE -ne 0) { throw "keytool 失败：$LASTEXITCODE" }
} finally { Remove-Item Env:LINEFACET_KEY_PASSWORD }
[IO.File]::WriteAllText((Join-Path $Out 'RELEASE_KEYSTORE_BASE64.txt'), [Convert]::ToBase64String([IO.File]::ReadAllBytes($key)))
[IO.File]::WriteAllText((Join-Path $Out 'RELEASE_KEYSTORE_PASSWORD.txt'), $password)
Write-Host "已生成到 $Out"
Write-Host '把两个 txt 文件的内容分别存为同名的 GitHub Secret，然后备份整个文件夹。丢失后已安装的用户将无法更新。'
