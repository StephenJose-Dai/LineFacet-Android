<div align="center">

<img src="docs/logo.svg" width="96" alt="LineFacet">

# LineFacet Android

安卓 SIP 软电话：注册分机后即可通话、收发短信、录音

[![最新版本](https://img.shields.io/github/v/release/StephenJose-Dai/LineFacet-Android?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&color=6950ef)](https://github.com/StephenJose-Dai/LineFacet-Android/releases/latest)
[![下载量](https://img.shields.io/github/downloads/StephenJose-Dai/LineFacet-Android/total?label=%E4%B8%8B%E8%BD%BD%E9%87%8F&color=19b967)](https://github.com/StephenJose-Dai/LineFacet-Android/releases)
[![Star](https://img.shields.io/github/stars/StephenJose-Dai/LineFacet-Android?label=Star&color=f5b301)](https://github.com/StephenJose-Dai/LineFacet-Android/stargazers)
[![许可证](https://img.shields.io/github/license/StephenJose-Dai/LineFacet-Android?label=%E8%AE%B8%E5%8F%AF%E8%AF%81)](LICENSE)

[下载安装](#下载安装) · [配置使用](#配置使用) · [自行编译](#自行编译) · [发布新版本](#发布新版本) · [更新日志](CHANGELOG.md)

</div>

LineFacet Android 直接连接 Linefacet 服务端，不需要在手机上安装 Python，也不需要把 Dongle 接到手机。支持 Android 7.0 及以上的手机和平板。

## 功能

- **通话**：呼出、接听、拒接、保持、静音、免提、通话中按键（DTMF）。支持 UDP、TCP、TLS 和 G.711 语音。
- **短信**：通过服务端发送和接收，支持手机号码、分机和 SIP 地址，有新短信时通知。
- **录音**：可自动录制每次通话，也可在通话中手动开始。双方声音合成一个文件，可播放、导出和删除。
- **铃声**：19 个来电铃声、14 个短信铃声，也可导入自己的音频。拨号键带钢琴音。
- **记住密码**：用 Android Keystore 加密保存，提交后无法查看。
- **在线更新**：启动时自动检查，应用内多源下载并校验后安装。
- **界面**：适配手机和平板的横竖屏，通话时显示灵动岛和实时声纹。

## 下载安装

到 [Releases](https://github.com/StephenJose-Dai/LineFacet-Android/releases/latest) 下载适合的安装包：

| 文件名结尾 | 适用设备 |
|---|---|
| `arm64-v8a.apk` | ARM v8，近年的手机和平板，**多数人选这个** |
| `armeabi-v7a.apk` | ARM v7，较旧的 32 位手机 |
| `x86_64.apk` | x64，64 位模拟器和 x86 平板 |
| `x86.apk` | x86，32 位模拟器和旧 x86 平板 |
| `universal.apk` | 通用版，适合以上所有设备，体积最大 |

首次安装时，按系统提示允许浏览器或文件管理器安装应用。

> [!IMPORTANT]
> 如果装过以前的调试版（debug），由于签名不同，需要先卸载再安装正式版。卸载会删除通话记录、短信、联系人和录音，请先导出需要保留的录音。以后的正式版可以直接覆盖更新。

### 校验安装包

每个版本都附有 `SHA256SUMS.txt`，Release 页面也列出了校验值。

```powershell
# Windows PowerShell
Get-FileHash .\LineFacet-Android_版本号_arm64-v8a.apk -Algorithm SHA256
```

```bash
# Linux，安装包与 SHA256SUMS.txt 放在同一目录
sha256sum -c --ignore-missing SHA256SUMS.txt
```

## 配置使用

### 1. 准备服务端

在 Linefacet 服务端的管理页面：

1. 开启 SIP 服务，创建分机并设置密码。每台手机使用一个分机。
2. 把监听地址设为手机能访问的地址。只监听 `127.0.0.1` 时，手机连不上。
3. 放行手机所在的 IP 或网段，并开放 SIP 端口和语音（RTP）端口。

不建议把 SIP 服务直接暴露在公网。

### 2. 在手机上注册

打开应用，进入“设置”，填写 SIP 账户：

| 项目 | 填什么 | 示例 |
|---|---|---|
| 服务器地址 | 服务端的局域网 IP 或域名，不是手机的 `127.0.0.1` | `192.168.1.100` |
| SIP 端口 | 与服务端一致，UDP/TCP 常用 5060，TLS 常用 5061 | `5060` |
| 认证域 | 与服务端一致 | `NexusLink` |
| 分机账号 | 服务端创建的分机号，不是后台管理账号 | `1001` |
| 密码 | 该分机的密码，可点“显示”核对正在输入的内容 | |
| 传输协议 | 与服务端一致。TLS 需要受信任的证书和匹配的域名 | `UDP` |

需要下次免输密码时，打开“记住密码”。点“注册 / 重新连接”，允许麦克风和通知权限。顶部显示“已注册”即可使用。

### 3. 日常使用

- **打电话**：在“拨号”页输入号码，点“拨打”。
- **分机互拨**：直接输入对方的分机号。例如一台手机注册 `1201`，另一台注册 `1202`，在 1201 上输入 `1202` 点“拨打”，1202 就会响铃。两台手机都要显示“已注册”，并连接同一个服务端。要拨打其他服务器上的账号，可点号码栏输入完整地址，例如 `sip:1202@服务器地址`，能否接通取决于服务端是否支持转接。
- **通话界面**：拨出、来电和通话时自动全屏显示，可以静音、打开拨号键、免提、录音、保持和挂断。拨号键和保持在接通后可用。点“收起”可使用其他页面，点顶部灵动岛或状态返回。
- **发短信**：在“短信”页填写收件人和内容。发给手机号码需要服务端配置短信网关。
- **录音**：在“设置 > 通话录音”打开自动录制，或在通话中点“录音”。到“通话”页点开记录，可以播放和导出。录音前请告知对方并遵守当地法律。
- **换铃声**：在“设置 > 铃声与提示音”选择或导入，长按导入的铃声可以删除。
- **后台和锁屏来电**：默认保持在线，设置方法见下面的“后台常驻”。

### 4. 后台常驻

应用默认在锁屏和后台保持在线，但还需要系统允许。请完成以下设置：

1. 打开“记住密码”并注册一次。手机重启或应用被关闭后，才能自动上线。
2. 在“设置 > 后台常驻”点“允许后台运行”。
3. 小米、华为、荣耀、OPPO、vivo 等手机，点“打开自启动设置”，允许 LineFacet 自启动。如有“省电策略”，选择“无限制”。
4. 如果出现“允许锁屏显示来电”，点开并允许。
5. 在最近任务里锁定 LineFacet，避免一键清理时被关闭。

通知栏会一直显示一条 LineFacet 状态，这是系统对常驻应用的要求。保持在线会增加一些耗电，不需要时可关闭“锁屏和后台保持在线”。

### 5. 更新

每次启动会自动检查新版本，也可以在“设置”最下方点“检查更新”。确认后应用会自动下载并打开安装界面，首次更新需要允许 LineFacet 安装应用。通话中不会弹出更新提示。

### 常见问题

| 现象 | 处理 |
|---|---|
| 一直注册不上 | 核对地址、端口和协议，确认手机和服务器网络互通，服务端已放行手机的 IP |
| 提示认证失败 | 核对分机账号、密码和认证域 |
| 提示“对方未注册、不在线或暂时无法接听” | 确认对方手机显示“已注册”，分机号正确，并且两台手机连接同一个服务端 |
| 能接通但没有声音 | 检查麦克风权限，以及服务端防火墙是否放行 RTP 端口 |
| 拨号键没有声音 | 调高媒体音量，并确认“拨号键音”已打开 |
| 锁屏后收不到来电或短信 | 确认通知栏显示“在线”，并按“后台常驻”完成全部设置 |
| 重启后没有自动上线 | 打开“记住密码”后重新注册一次，并允许自启动 |
| 更新时提示签名不同 | 当前安装的是调试版或其他人编译的版本，需要卸载后重新安装 |
| 检查更新失败 | 稍后重试，或从 Releases 页面下载 |

## 自行编译

### 环境

- JDK 17
- Android SDK Platform 35、Build-Tools 35.0.0
- Python 3.11
- Gradle 8.9（没有安装时，脚本会自动下载）

Android SDK 未被识别时，设置环境变量 `ANDROID_HOME`，或在项目根目录新建 `local.properties` 并写入 `sdk.dir=SDK 路径`。首次编译需要联网下载依赖。

### 命令

```bash
git clone https://github.com/StephenJose-Dai/LineFacet-Android.git
cd LineFacet-Android
bash build.sh
```

Windows 使用：

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

安装包在 `app/build/outputs/apk/架构/release/`。只编译一种架构时，执行 `gradle :app:assembleArm64Release`，也可换成 `Armv7`、`X64`、`X86` 或 `Universal`。

未设置签名时，得到的是未签名的安装包，不能直接安装。需要签名时，编译前设置环境变量 `RELEASE_KEYSTORE_FILE`（密钥文件的完整路径）和 `RELEASE_KEYSTORE_PASSWORD`。只想在自己的手机上调试，可执行 `gradle :app:installArm64Debug`。

版本号和更新仓库在 `gradle.properties` 中设置。

### 测试

```bash
PYTHONPATH=app/src/main/python python -m unittest discover -s tests -v
```

## 发布新版本

### 首次准备：签名密钥

正式版必须始终用同一个密钥签名，用户才能覆盖更新。只需要做一次：

1. 在自己的电脑上执行（需要 JDK 17 或 Android Studio）：

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\tools\create_signing_key.ps1
   ```

   Linux 或 macOS 使用 `bash tools/create_signing_key.sh`。

2. 打开用户目录下的 `linefacet-signing` 文件夹。在 GitHub 仓库的 **Settings > Secrets and variables > Actions** 点 **New repository secret**，添加两项：

   | 名称 | 内容 |
   |---|---|
   | `RELEASE_KEYSTORE_BASE64` | `RELEASE_KEYSTORE_BASE64.txt` 的全部内容 |
   | `RELEASE_KEYSTORE_PASSWORD` | `RELEASE_KEYSTORE_PASSWORD.txt` 的全部内容 |

3. 把 `linefacet-signing` 文件夹备份到安全的地方。

> [!CAUTION]
> 不要把密钥或密码提交到仓库或发给别人。密钥丢失后，已安装的用户将无法覆盖更新，只能卸载重装。

### 每次发布

打开仓库的 **Actions > 编译与发布 LineFacet Android > Run workflow**，填写：

| 项目 | 说明 |
|---|---|
| 版本号 | 格式为 `年.月.编号`，例如 `26.12.262316`，必须比上一版新。编号按数字大小比较，同一个月内请保持位数一致，例如 `262316` 之后用 `270930`，不能用 `2709`。应用、安装包文件名和 Release 都使用这个版本号 |
| 更新内容 | 支持 Markdown，用 `\n` 换行。会显示在 Release 页面和应用的更新提示中 |
| 操作 | “编译并发布”会创建 Release，用户随后就能收到更新。“仅编译”只在本次运行页面提供下载，保留 3 天 |

更新内容示例：

```text
## 新增\n- 在线更新\n- 通话录音\n\n## 修复\n- 修复拨号键没有钢琴音
```

工作流会先运行测试，再编译五种安装包，核对签名、版本号和架构，最后连同 `SHA256SUMS.txt` 和 `update.json` 一起发布。请不要删除 `update.json`，应用靠它检查更新。

### 加速源

加速源名单在 `update-mirrors.txt`，每行一个。名单会随每次发布下发，旧版本用户更新时也会使用新名单。这些站点由第三方运营，随时可能失效，建议发布前查看一次。

## 已知限制

- 支持单账号、单路通话，暂不支持视频、转接、多方会议和语音加密（SRTP）。TLS 只加密信令。
- 没有推送唤醒。应用被系统关闭到自动恢复之间收不到来电；在系统设置中点“强行停止”后，需要手动打开应用。
- TLS 不支持导入自定义 CA 证书。

## Star 历史

如果这个项目对你有帮助，欢迎点一个 Star。

[![Star 历史](docs/star-history.svg)](https://github.com/StephenJose-Dai/LineFacet-Android/stargazers)

图表由 GitHub Actions 每周一更新，也可在 Actions 中手动运行“更新 Star 历史图”。

## 许可证

源码以 [GPL-3.0](LICENSE) 发布，©2026 戴戴的Linux。钢琴采样的来源和许可见 [`third_party/piano_samples`](third_party/piano_samples)。
