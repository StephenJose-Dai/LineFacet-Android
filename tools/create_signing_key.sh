#!/usr/bin/env bash
# Creates the release signing key once and prints what to store in GitHub Secrets.
set -euo pipefail
out="${1:-$HOME/linefacet-signing}"; key="$out/linefacet-release.keystore"
command -v keytool >/dev/null || { echo '未找到 keytool，请先安装 JDK 17' >&2; exit 1; }
[[ ! -e "$key" ]] || { echo "签名密钥已存在：$key，不会覆盖" >&2; exit 1; }
umask 077; mkdir -p "$out"
password="$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')"
export LINEFACET_KEY_PASSWORD="$password"
keytool -genkeypair -keystore "$key" -storetype PKCS12 -alias linefacet -keyalg RSA -keysize 4096 -validity 36500 -dname 'CN=LineFacet Android' -storepass:env LINEFACET_KEY_PASSWORD
base64 < "$key" | tr -d '\n' > "$out/RELEASE_KEYSTORE_BASE64.txt"
printf '%s' "$password" > "$out/RELEASE_KEYSTORE_PASSWORD.txt"
echo "已生成到 $out"
echo '把两个 txt 文件的内容分别存为同名的 GitHub Secret，然后备份整个文件夹。丢失后已安装的用户将无法更新。'
