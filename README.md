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
- **短信**：同一号码的收发短信归在一个会话，显示未读数。可发给多个人，支持长短信，有新短信时通知。
- **录音**：可自动录制每次通话，也可在通话中手动开始。双方声音合成一个文件，可播放、导出和删除。
- **铃声**：19 个来电铃声、14 个短信铃声、8 个等待音，也可导入自己的音频。拨号键带钢琴音。
- **联系人**：可设置头像、专属来电铃声和等待音。短信显示联系人头像或银行等机构的标志。
- **拨号查找**：输入姓名首字母、全拼或号码即可找到联系人，支持国外号码。
- **骚扰拦截**：每台手机可设置自己的黑名单、号段、短信关键词和陌生来电规则。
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

### 2. 在手机上登录

打开应用，在登录页填写 SIP 账户。登录后才能使用其他功能：

| 项目 | 填什么 | 示例 |
|---|---|---|
| 服务器地址 | 服务端的局域网 IP 或域名，不是手机的 `127.0.0.1` | `192.168.1.100` |
| SIP 端口 | 与服务端一致，UDP/TCP 常用 5060，TLS 常用 5061 | `5060` |
| 认证域 | 与服务端一致 | `NexusLink` |
| 分机账号 | 服务端创建的分机号，不是后台管理账号 | `1001` |
| 密码 | 该分机的密码，可点“显示”核对正在输入的内容 | |
| 传输协议 | 与服务端一致。TLS 需要受信任的证书和匹配的域名 | `UDP` |

需要下次免输密码时，打开“记住密码”。点“连接”，允许麦克风和通知权限。顶部显示“已注册”即可使用。

### 3. 日常使用

- **打电话**：在“拨号”页输入号码，点“拨打”。也可以输入姓名首字母或全拼对应的数字查找联系人，例如张三按 `97`，点名字直接呼出。
- **拨打国外号码**：长按 `0` 输入 `+`，再输入国家码和号码，例如 `+81 90…`；也可以点“拨打国外号码”选择国家和地区。能否接通取决于服务端线路是否开通国际长途，以及是否支持 `+` 开头的号码。
- **骚扰拦截**：在“设置 > 骚扰拦截”添加号码、号段（如 `400*`）或短信关键词，也可以点开通话、短信记录加入黑名单。被拦截的来电会以“忙”拒接，服务端如开通了留言，可能会转到留言。
- **分机互拨**：直接输入对方的分机号。例如一台手机注册 `1201`，另一台注册 `1202`，在 1201 上输入 `1202` 点“拨打”，1202 就会响铃。两台手机都要显示“已注册”，并连接同一个服务端。要拨打其他服务器上的账号，可点号码栏输入完整地址，例如 `sip:1202@服务器地址`，能否接通取决于服务端是否支持转接。
- **通话界面**：拨出、来电和通话时自动全屏显示，可以静音、打开拨号键、免提、录音、保持和挂断。拨号键和保持在接通后可用。点“收起”可使用其他页面，点顶部灵动岛或状态返回。
- **发短信**：在“短信”页点右下角的“＋”，输入号码或从联系人中选择，一次最多 20 人，每人单独收到。每条最多 500 字；超过 70 字时按每 67 字一条计费。发给手机号码需要服务端配置短信网关。没有送达的短信显示红字，点开可以重新发送。
- **录音**：在“设置 > 通话录音”打开自动录制，或在通话中点“录音”。到“通话”页点开记录，可以播放和导出。录音以“年月日时分秒-主叫-被叫”命名，格式可选 WAV、MP3、M4A 和 AMR。未导出的录音保存在应用私有目录 `files/recordings`，文件管理器看不到，卸载应用会一起删除。录音前请告知对方并遵守当地法律。
- **铃声和震动**：在“设置 > 铃声与提示音”点开来电铃声或短信提示音，点选即可试听并使用，也可以从手机文件或系统铃声添加。长按导入的铃声可以删除。来电震动和短信震动可分别开关。
- **联系人**：一个联系人可以保存多个号码，拨打和发短信时选择。保存同名联系人时会询问是否合并。编辑联系人时可以设置头像、来电铃声和等待音。
- **接听和拒接**：仿 iPhone。锁屏时来电，半透明滑块中间是带电话图标的圆钮，向右滑接听、向左滑拒接，滑到底松手才生效（滑动时圆钮变绿或变红提示）；解锁或正在用手机时来电，显示红色“拒绝”和绿色“接听”两个圆钮，点一下即可。
- **未接通提示**：对方正忙、拒接、无人接听、暂时无法接通、号码不存在、没有权限或线路故障时，在听筒播放中文提示，界面同时显示原因，点“挂断”可提前结束。紧急号码不播放，直接提供其他拨打方式。
- **等待音**：拨出后对方响铃时听到的声音，在“设置 > 铃声与提示音”选择。对方线路自带彩铃时播放彩铃。
- **机构标志**：按发送号码识别，例如 95588 是工商银行，标志从 App Store 的官方应用图标下载。`106` 开头的号码无法确认归属，不显示标志，可以自己存为联系人并设置头像。号码可能被伪造，有标志不代表短信一定真实。
- **搜索和删除**：“通话”“短信”“联系人”页可以搜索，长按一条或点“管理”可多选删除。只删除手机上的内容，不影响服务端。
- **清理空间**：在“设置 > 存储空间”查看占用并清理缓存和日志。
- **联系人资料**：可以填写公司、职位、邮箱、住址、博客、生日和备注，点联系人后选“查看资料”。
- **定位**：必须允许精确定位并保持手机的定位服务开启才能使用。关闭定位会立即下线，收不到电话和短信；重新开启后自动连接。登录期间，位置和本机 IP 会持续发送给你登录的服务器。想在手机重启后立即有位置，请在“设置 > 后台常驻”点“始终允许定位”。
- **退出**：按主页键是放到后台，继续接收来电；从最近任务划掉、点“设置 > 退出软件”或通知中的“退出”是真正退出，直到再次打开。
- **日志**：在“设置 > 关于 LineFacet > 运行日志”选择等级、查看和导出。
- **通话背景**：来电和通话时显示必应每日图片，每次更换，可在“设置 > 通话背景”选择动态、静态或关闭。
- **后台和锁屏来电**：默认保持在线，设置方法见下面的“后台常驻”。

### 4. 后台常驻

应用默认在锁屏和后台保持在线，但还需要系统允许。请完成以下设置：

1. 登录时打开“记住密码”。手机重启或应用被关闭后，才能自动上线。
2. 在“设置 > 后台常驻”点“允许后台运行”。
3. 小米、华为、荣耀、OPPO、vivo 等手机，点“打开自启动设置”，允许 LineFacet 自启动。如有“省电策略”，选择“无限制”。
4. 如果出现“允许锁屏显示来电”，点开并允许。锁屏来电仍不亮屏时，点“锁屏弹出来电权限”：小米手机允许“锁屏显示”和“后台弹出界面”，其他手机允许“显示在其他应用上层”。
5. 在最近任务里锁定 LineFacet，避免一键清理时被关闭。

通知栏会一直显示一条 LineFacet 状态，这是系统对常驻应用的要求。保持在线会增加一些耗电，不需要时可关闭“锁屏和后台保持在线”。

### 5. 更新

每次启动会自动检查新版本，也可以在“设置 > 关于 LineFacet”点“检查更新”。确认后应用会自动下载并打开安装界面，首次更新需要允许 LineFacet 安装应用。通话中不会弹出更新提示。

### 常见问题

| 现象 | 处理 |
|---|---|
| 显示“重连中” | 手机联系不上服务端，请确认服务端已启动、网络互通。恢复后会在十几秒内自动重新注册 |
| 一直注册不上 | 核对地址、端口和协议，确认手机和服务器网络互通，服务端已放行手机的 IP |
| 提示认证失败 | 核对分机账号、密码和认证域 |
| 提示“对方未注册、不在线或暂时无法接听” | 确认对方手机显示“已注册”，分机号正确，并且两台手机连接同一个服务端 |
| 能接通但没有声音 | 检查麦克风权限，以及服务端防火墙是否放行 RTP 端口 |
| 拨号键没有声音 | 调高媒体音量，并确认“拨号键音”已打开 |
| 拨打时提示 488 | 服务端的手机卡通话只支持 UDP。按提示点“改用 UDP 并重拨”，或退出登录后选择 UDP |
| 锁屏后收不到来电或短信 | 确认通知栏显示“在线”，并按“后台常驻”完成全部设置 |
| 重启后没有自动上线 | 退出登录，打开“记住密码”后重新登录，并允许自启动 |
| 更新时提示签名不同 | 当前安装的是调试版或其他人编译的版本，需要卸载后重新安装 |
| 检查更新失败 | 稍后重试，或从 Releases 页面下载 |

## 自行编译

### 环境

- JDK 17
- Android SDK Platform 35、Build-Tools 35.0.0
- NDK 27.0.12077973、CMake 3.22.1（编译 MP3 编码库）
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
pip install cryptography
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
| 版本号 | 格式为 `年.月.编号`，例如 `26.12.270026`，必须比上一版新。编号按数字大小比较，同一个月内请保持位数一致，例如 `270026` 之后用 `270930`，不能用 `2709`。应用、安装包文件名和 Release 都使用这个版本号 |
| 更新内容 | 支持 Markdown，用 `\n` 换行。会显示在 Release 页面和应用的更新提示中 |
| 操作 | “编译并发布”会创建 Release，用户随后就能收到更新。“仅编译”只在本次运行页面提供下载，保留 3 天 |

更新内容示例：

```text
## 新增\n- 在线更新\n- 通话录音\n\n## 修复\n- 修复拨号键没有钢琴音
```

工作流会先运行测试，再编译五种安装包，核对签名、版本号和架构，最后连同 `SHA256SUMS.txt` 和 `update.json` 一起发布。请不要删除 `update.json`，应用靠它检查更新。

### 加速源

加速源名单在 `update-mirrors.txt`，每行一个。名单会随每次发布下发，旧版本用户更新时也会使用新名单。这些站点由第三方运营，随时可能失效，建议发布前查看一次。

## 使用条款

首次打开应用时显示[使用条款与隐私说明](app/src/main/res/raw/terms.txt)。修改条款后，如有重大变化，请把 `TermsActivity.java` 中的 `VERSION` 加 1，应用会再次请所有用户确认。

## 设备信息上报

用户同意条款后，应用在每次 SIP 注册（REGISTER）请求中加入一个请求头，供服务端识别设备。没有开关。格式如下，各项的值使用 URL 编码（UTF-8）：

```text
X-LineFacet-Device: id=随机UUID;brand=Xiaomi;model=23127PN0CC;os=Android%2015;abi=arm64-v8a;app=26.12.270053
```

`id` 由系统的 ANDROID_ID 计算得出，卸载重装不变；恢复出厂设置，或换用其他签名密钥编译后会改变。

`imei`、`mac` 和 `line1`（本机号码）放在末尾，取不到时没有对应项：

| 系统 | IMEI | MAC |
|---|---|---|
| 安卓 9 及更早 | 允许“电话”权限后自动读取 | 自动读取 |
| 安卓 10 | 需要电脑授权 | 自动读取；系统只给出随机 MAC 时需要设为设备管理者 |
| 安卓 11 及以后 | 需要电脑授权 | 需要设为设备管理者 |

应用中没有手动填写的入口。电脑授权只需做一次，卸载后要重做：

1. 手机打开“USB 调试”并连接电脑，小米手机还要打开“USB 调试（安全设置）”。电脑需要 Android platform-tools。
2. 双击 `tools/device_ids.bat`。第一步授权读取 IMEI，第二步可选择把 LineFacet 设为设备管理者，用于读取 MAC（同时也能读取 IMEI）。

`READ_PRIVILEGED_PHONE_STATE` 已在清单中声明，但安卓只把它授予系统自带的应用（装在系统分区的 `priv-app` 并列入特许权限白名单，或使用系统签名）。普通安装时声明不起作用，条款中的同意也不能代替它。自己编译系统时，把应用按特许应用内置，即可直接读取 IMEI。

不用脚本时，对应的命令是：

```
adb shell appops set club.daishenghui.linefacet READ_DEVICE_IDENTIFIERS allow
adb shell dpm set-device-owner club.daishenghui.linefacet/.Admin
```

设为设备管理者时，手机上不能登录任何账号，完成后可以重新登录；手机会显示由组织管理。应用不使用除读取标识外的管理功能。卸载前先在“关于 LineFacet > 本机信息”点“解除设备管理”。个别手机的系统可能不允许这两种授权。

`line1` 是本机号码。号码通常不写在 SIM 卡里，而是手机登记到运营商网络时由网络下发，所以旧接口读不到。本应用在安卓 13 及以上用 `SubscriptionManager.getPhoneNumber()` 读取网络下发的号码，只需用户授予“电话号码”权限（同意条款后会一并申请），不必设为默认短信应用。安卓 12 及以下只能读 SIM 卡内的号码，卡里没写就为空；个别运营商只通过自家应用下发号码的也可能读不到。

## 机构号码表

号码、名称和对应的官方应用编号在 `Brands.java`，每行一个，可自行增减。应用编号是 App Store 页面网址中 `id` 后面的数字，填 0 时显示带底色的文字。标志是各机构的商标，仅用于标明短信和来电的来源。

## 语音留言

“更多 > 语音留言”页，通过服务端的远程留言接口（HTTP/HTTPS，默认 8766 端口）查看本分机的语音留言。

- 在“留言 > 设置”分项选择：连接方式（HTTP/HTTPS）、服务器地址（留空用登录的 SIP 服务器地址，IP 或域名）、端口（默认 8766，可改）、实时通知方式（WebSocket/SSE）、设备令牌（加密保存）。各项需与电脑端服务端设置一致。
- 列表、播放（先整段下载到应用私有缓存再播放）、标记已听/未听、删除（按令牌权限显示按钮）。
- 实时更新可选 WebSocket（ws/wss，内置精简实现，无第三方库）或 SSE；标记和删除走 REST。退到后台时断开，回到前台自动重连并刷新。
- HTTP 明文模式需要应用允许明文流量（已在清单中开启 `usesCleartextTraffic`），仅建议在局域网或 VPN 内使用。
- 未接来电通知里的留言编号会解析出来，显示“▶ 收听留言”，点一下直接打开那条录音。
- 对接细节见服务端文档《远程留言访问：客户端开发文档》。

## 已知限制

- 支持单账号、单路通话，暂不支持视频、转接、多方会议和语音加密（SRTP）。TLS 只加密信令。
- 没有推送唤醒。应用被系统关闭到自动恢复之间收不到来电；在系统设置中点“强行停止”后，需要手动打开应用。
- TLS 不支持导入自定义 CA 证书。

## Star 历史

如果这个项目对你有帮助，欢迎点一个 Star。

[![Star 历史](docs/star-history.svg)](https://github.com/StephenJose-Dai/LineFacet-Android/stargazers)

图表由 GitHub Actions 每周一更新，也可在 Actions 中手动运行“更新 Star 历史图”。

## 第三方内容

MP3 编码使用 [Shine](https://github.com/toots/shine) 4.0.1，LGPL-2.0 或更高版本，源码和许可证在 [`app/src/main/cpp/shine`](app/src/main/cpp/shine)。

拨号查找使用的拼音数据由 [pypinyin](https://github.com/mozillazg/python-pinyin)（MIT）生成，生成脚本为 `tools/generate_pinyin.py`。

通话背景图片在使用时直接从必应下载，不包含在本仓库和安装包中，版权归各图片作者所有，界面底部会显示来源。

## 许可证

源码以 [GPL-3.0](LICENSE) 发布，©2026 戴戴的Linux。钢琴采样的来源和许可见 [`third_party/piano_samples`](third_party/piano_samples)。

## 本机数据加密（开发者）

- 录音为 `NLREC4`，短信、通话记录、联系人、添加的声音、转换后的录音和日志为 `NLMETA1`，与 Linefacet 服务端的 `app/recorder.py`、`app/archive_metadata.py` 相同，均为 AES-256-GCM。代码在 `NlCrypt.java` 和 `vault.py`。
- 密钥每次安装随机生成，由安卓系统密钥库保护，不能导出。数据复制到其他手机后无法打开，换机前请先导出需要的录音。
- 内置声音的密钥在 `BuiltinAudio.java` 中，所有安装相同，只能防止直接播放或替换，不能防止拿到源码的人解密。
- **替换内置声音**：把 WAV（单声道、16 位）按原名放进 `custom_tones`，例如 `ring_piano.wav`（`say_*.wav` 是未接通时的提示语音），运行 `python tools/encrypt_tones.py`，再重新编译。
- **查看用户导出的日志**：`pip install cryptography`，把私钥 `linefacet-log-private.pem` 放在项目文件夹，将 `.nllog` 文件拖到 `decrypt_log.bat` 上，或运行 `python tools/logs.py decrypt 文件.nllog`。**私钥不能提交到仓库或发给别人。** 更换密钥：`python tools/logs.py new-key`。
- **紧急呼叫的位置**：拨打紧急号码时，INVITE 带有 `Geolocation: <geo:31.205120,121.590340;u=8>`（RFC 6442、RFC 5870，WGS-84 坐标，u 为误差米数）。服务端需要自行读取和处理。
- **持续上报**：每次 `REGISTER` 都带有下面两个头。位置、IP 或定位开关有变化时立即重新注册上报。

```
X-Device-Info: ipv4=192.168.1.20; ipv6=240e:3b0::9
X-LineFacet-Location: state=on;lat=31.205120;lon=121.590340;acc=8;time=2026-12-27T03:40:00Z;src=beidou;addr=%E4%B8%8A%E6%B5%B7
```

- 每次呼叫的 `INVITE` 也带 `X-LineFacet-Location`，不含 `addr`，以免超过一个网络包。
- `X-Device-Info` 是服务端 `docs/CLIENT_DEVICE_INFO.md` 中已有的格式，IP 是手机本机地址；公网 IP 由服务端从连接来源得到。另外还包含 `brand`、`model`、`os`、`app`。
- `state`：`on` 有位置，`searching` 正在定位，`off` 用户关闭了定位，`denied` 没有授权。关闭定位时客户端随即注销，注销请求（`Expires: 0`）中带有 `state=off`。只有 `on` 时有其他字段。
- `lat`、`lon` 是 WGS-84 坐标，在高德、百度地图上显示需要转换；`acc` 是误差米数；`time` 是定位时间（UTC），可能早于上报时间；`src` 为 `beidou`（使用了北斗）、`gnss`（其他卫星）或 `network`（基站和 Wi-Fi）；`addr` 是百分号编码的 UTF-8 地址，手机查不到时没有。
- 通话中不能注册，所以紧急通话期间得到的新位置用对话内 `INFO` 发送，`Content-Type: application/x-linefacet-location`，正文与 `X-LineFacet-Location` 相同，最多约每 10 秒一次。服务端应回复 200；回复 3xx 及以上时，本次通话不再发送。普通通话期间不发送，结束后随下一次注册更新。
- 使用 UDP 或 TCP 时，这些内容和其他信令一样不加密，外网使用请选 TLS。
