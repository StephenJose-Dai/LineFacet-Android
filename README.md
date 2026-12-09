# LineFacet Android V26.12.0802-android

独立 SIP 软电话 Android 源码工程。复用 Linefacet_V26.12.080935 / LinefacetClient_V26.12.0801 的 SIP/RTP 协议栈。UI 为 Java 原生 Android View，Python 通过 Chaquopy 嵌入；不需要手机安装 Python、不需要 Dongle 连接手机、不依赖 Windows 客户端。GPLv3，©2026 戴戴的Linux（关于页年份动态更新）。

## 本次交付状态

这是源码工程，不是已签名 APK。交付环境没有 Android SDK / Gradle / 模拟器，且 DNS 无法访问依赖仓库。Android 编译、安装、真实音频、实际 UI 渲染和锁屏/后台行为均尚未验证；请勿将协议层测试等同于 Android 实机验收。

### 设计
- 蓝紫渐变、淡紫白卡片、圆角胶囊操作、绿色拨打/红色结束；简体中文。
- 手机竖屏：底部五导航，账户卡片、拨号键盘、通话控制；窄小高度滚动兜底。
- 手机横屏 / 宽度 >=600dp：侧栏、拨号区、账户/通话/最近记录；>=840dp 增加消息摘要。实际屏幕按 dp 与方向适配，不锁定方向。Pad 竖屏按宽度选择布局。
- Android 7.0+ (API 24)，arm64-v8a、armeabi-v7a、x86_64、x86；目标 SDK 34，编译 SDK 35。非应用商店发布版本。

### V26.12.0802 通话灵动岛
- 默认在应用顶部状态区显示黑色圆角胶囊，来电/呼叫中显示状态，接通后显示通话计时和七条绿色圆头声纹。点击返回拨号页；通话结束自动恢复注册状态。手机窄屏使用紧凑尺寸，横屏及平板使用较宽尺寸。
- 声纹来自 AudioRecord/AudioTrack 实际双向 PCM 的短时 RMS 能量包络（不是声纹身份识别，也不是随机动画）。采用最近约 240ms 的能量历史、平滑增益与衰减；静音排除麦克风信号，保持时归零，音频断流后归零。不额外保存 PCM、不额外打开麦克风。
- 设置 > 通话灵动岛：应用内开关默认打开；后台悬浮开关默认关闭，可授权“显示在其他应用上层”后启用。仅有来电/呼叫/通话且应用不可见、屏幕亮起并解锁时才显示；使用系统允许的显示区域，不遮挡摄像头或状态栏；点击返回电话，结束通话/关闭服务时移除。不授予权限仍可使用应用内灵动岛与原有通知。厂商限制、安全页面、权限撤销及系统后台启动限制可能影响悬浮窗显示或点击返回，不能保证与 iOS 系统级灵动岛完全相同。
- Java 音频振幅测试（无需 SDK）：`javac -d out app/src/main/java/club/daishenghui/linefacet/VoiceLevels.java tests/java/club/daishenghui/linefacet/VoiceLevelsTest.java`，再执行 `java -cp out club.daishenghui.linefacet.VoiceLevelsTest`。新增测试通过，原 Python 四项集成测试通过。Android View、悬浮窗、真实音频与设备布局仍待 APK 编译及真机验收。

### 功能
- SIP REGISTER / 注销、续期和已注册账户断线重试，UDP / TCP / TLS；Digest MD5；G.711 PCMA/PCMU RTP。TLS 使用信任链验证，不跳过证书检查。信令 TLS 不代表 RTP 加密。
- 单账号、单路语音，呼出/来电/接听/拒接/取消/挂断、保持恢复、麦克风静音、免提切换、SIP INFO DTMF。来电系统铃声与通知操作。
- SIP MESSAGE 文本消息。2xx 为受理而非最终送达证明；运营商短信由服务端配置短信网关。
- 本地 SQLite 通话记录、消息；联系人本地添加/删除/回拨；录音默认关闭，可在账户设置开启独立的 uplink.wav 和 downlink.wav，通话详情可播放。请遵守录音法律及告知义务。
- 前台服务持有连接与通话，不随 Activity 横竖屏重建。需明确授予麦克风及通知权限；系统强制停止、厂商省电策略等可中断连接。无开机自启或推送唤醒，不保证杀进程后来电。用户明确注销即可停止服务。
- 密码只传入内存服务，不落盘；主机/端口/账号等非密码字段存本地。记录保存在 app 私有目录，Android 备份禁用。日志界面仅保存当前会话的最近 120 行，不是完整持久化日志。

### 未完成 / 尚待验证
- 真机安装、横竖屏和各厂商系统行为；Android AudioRecord/AudioTrack 与音频焦点、蓝牙耳机、8kHz 兼容、息屏来电；公网 NAT、STUN/TURN、SRTP、视频、转接、多账号、通话等待、多方会议、联系人导入导出、深色/繁体/英文主题；这些功能不显示成已可用按钮。
- 未实现桌面版本的自定义 CA 文件选择；TLS 请使用受信任证书及匹配的域名。Android 上的信任链实际行为未测试。
- 未对真实运营商 Dongle 外呼/短信联调；请先用内部两分机测试。Android UI 采用已确认效果图的设计方向，当前未生成实际运行截图，视觉细节尚未验收。

## 1. 用 Android Studio 编译

1. 安装 Android Studio，SDK Manager 安装 Android SDK Platform 35；Gradle JDK 选择 JDK 17（或兼容的 JDK）。建议本机准备 Python 3.11 供 Chaquopy 构建期使用。
2. 解压项目，打开包含 `settings.gradle` 的 `LineFacetAndroid` 文件夹。此包不含 Gradle wrapper 二进制；可先运行下文脚本，或在 IDE 配置 Gradle 8.9 本地发行版。
3. 同步 Gradle：Android Gradle Plugin 8.7.3、Chaquopy 17.2.0、Python 3.11。首次需下载依赖。网络受限可配置 Android Studio HTTP Proxy 或用户级 `~/.gradle/gradle.properties`，不要提交代理账号密码。
4. Build > Build APK(s)，调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。或用脚本：
   - Windows PowerShell：`powershell -ExecutionPolicy Bypass -File .\build.ps1`
   - Linux：`bash build.sh`
   - 已装 Gradle 8.9：`gradle :app:assembleDebug`
   - 已安装 SDK 但未识别时，在项目根目录 `local.properties` 配置 `sdk.dir`，或设置 `ANDROID_HOME`。
5. 通过 Android Studio Run 或 `adb install -r app/build/outputs/apk/debug/app-debug.apk` 安装。上述流程在交付环境没有执行过实际构建。

## 2. 对接 Linefacet 服务端

服务器管理页创建两个分机，设置密码。开启 SIP 服务并允许手机实际 IP/网段。默认只监听本机时手机无法连接：需要配置可访问的局域网监听地址及 IP 白名单，按实际网络和安全策略开放 SIP 与媒体端口。不建议直接暴露公网。

Android 设置页填写真实服务器局域网地址（如 192.168.1.100），不能填手机的 127.0.0.1；端口按服务端配置（常见 UDP/TCP 5060、TLS 5061）；认证域默认 NexusLink；账号和密码是服务端分机凭据，不是后台管理账户。协议须与服务器监听配置匹配。点击注册并授权麦克风/通知。两台终端分别注册不同分机后互拨。运营商路由和计费由服务端负责。

## 3. 验证

在普通 Python 环境执行：Windows `$env:PYTHONPATH='app/src/main/python'; python -m unittest discover -s tests -v`；Linux `PYTHONPATH=app/src/main/python python -m unittest discover -s tests -v`。TLS 测试需 openssl。测试使用真实本地 Linefacet Registrar/SipServer 与模拟 PCM 设备；不需要 Android SDK。

真机验收建议：两分机注册、呼出/接听/拒接/取消、双向声音/免提、中文消息、保持恢复和 DTMF；通话中旋转屏幕、切后台及锁屏；检查双向 WAV 文件和服务端档案；在手机 360dp / 411dp、横屏、7~13 英寸 Pad、分屏分别检查裁切和操作区域；TLS 验证有效与无效证书。

## 4. 目录

`app/src/main/java` 原生界面、前台服务、PCM；`app/src/main/python/android_phone.py` 桥接；`client.py` 原客户端状态与数据库；`app/` 原协议模块；`tests/` 回归及桥接测试；`TEST_RESULTS.txt` 实际运行结果。

Chaquopy 参考：https://chaquo.com/chaquopy/doc/current/android.html

## 5. GitHub Actions 自动编译 APK

将本目录（含隐藏的 `.github` 目录）中的所有文件放到 GitHub 仓库根目录，确保 `settings.gradle`、`app/`、`.github/workflows/build-android.yml` 同级。推送 main/master 分支自动运行，或进入 Actions > Build LineFacet Android APK > Run workflow 手动运行。需要允许仓库运行 GitHub Actions。

工作流安装 JDK 17、Python 3.11、Gradle 8.9、Android SDK 35 并执行 `:app:assembleDebug`，校验 APK 签名并上传 APK 与 SHA256 文件。成功后进入该次运行页面底部 Artifacts 下载 `LineFacetAndroid-运行编号`，解压得到 APK。默认保留 14 天。

该工作流生成调试 APK，不是正式发布签名；每个全新 runner 可能使用不同调试密钥，覆盖安装旧版可能失败。正式连续更新应使用固定发布签名密钥，通过 GitHub Secrets 注入，不能把私钥或密码提交到仓库。此工作流尚未在 GitHub runner 实际执行。
