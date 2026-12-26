# LineFacet Android V26.12.2602-android

独立 SIP 软电话 Android 源码工程。复用 Linefacet_V26.12.080935 / LinefacetClient_V26.12.0801 的 SIP/RTP 协议栈。UI 为 Java 原生 Android View，Python 通过 Chaquopy 嵌入；不需要手机安装 Python、不需要 Dongle 连接手机、不依赖 Windows 客户端。GPLv3，©2026 戴戴的Linux（关于页年份动态更新）。

## 本次交付状态

这是源码工程，不是已签名 APK。交付环境没有 Android SDK / Gradle / 模拟器，且 DNS 无法访问依赖仓库。Android 编译、安装、真实音频、实际 UI 渲染和锁屏/后台行为均尚未验证；请勿将协议层测试等同于 Android 实机验收。

### 设计
- 蓝紫渐变、淡紫白卡片、圆角胶囊操作、绿色拨打/红色结束；简体中文。
- 手机竖屏：底部五导航，账户卡片、拨号键盘、通话控制；窄小高度滚动兜底。
- 手机横屏 / 宽度 >=600dp：侧栏、拨号区、账户/通话/最近记录；>=840dp 增加消息摘要。实际屏幕按 dp 与方向适配，不锁定方向。Pad 竖屏按宽度选择布局。
- Android 7.0+ (API 24)，arm64-v8a、armeabi-v7a、x86_64、x86；目标 SDK 34，编译 SDK 35。非应用商店发布版本。

### V26.12.2602 钢琴音、铃声与完整录音
- 拨号钢琴音改用媒体音量，手机静音、振动、勿扰时也会响；媒体音量为 0 时提示一次。通话中按键音走通话通道。不需要时在设置 > 铃声与提示音关闭。拨号界面的音量键随状态调节媒体、来电或通话音量。铃声试听同样改用媒体音量。
- 新增 8 个来电铃声（木琴跳跃、八音盒、吉他拨弦、竖琴流水、电子脉冲、晨光、竹韵、复古双铃）和 8 个短信音（气泡、木琴、风铃、轻敲、上扬、拨弦、电子短音、小铃铛），均为原创合成，由 `tools/generate_tones_2602.py`（需 numpy）生成。
- 来电、短信的导入按钮移到各自列表上方，可选更多被系统识别为普通文件的音频；导入项长按可删除。
- 通话录音：设置中可开启自动录制每次通话（默认关闭，从下一次通话生效，无需重新注册）；通话中可点“录音”手动开始或停止，同一通话停止后再开始仍写入同一文件。
- 每次录音生成 `call.wav`（双方混音，8 kHz 单声道）以及 `uplink.wav`、`downlink.wav`，三者时间轴一致，保持和丢包处以静音填充。每分钟合计约 3 MB。通话页点记录可播放、导出、单听一方或删除录音。
- 自动录音包含呼出时对方网络送来的早期媒体（如彩铃）；未产生声音的呼叫不留录音。应用在通话中被系统终止时，下次注册会修复已写入的录音。
- 旧版本录音没有混音文件，仍可分别播放双方声音。

### V26.12.2601 记住密码
- 设置 > SIP 账户新增“记住密码”开关，默认关闭。打开后点击注册，密码加密保存；以后密码框留空即可直接注册。
- 输入时密码全部显示为 *，可点“显示/隐藏”核对正在输入的内容。提交后输入框立即清空，已保存的密码只显示固定 8 个 *，不反映真实长度，也没有查看入口；只能重新输入覆盖。离开应用时自动恢复为 *。
- 加密采用 AES-256-GCM，密钥由 Android Keystore 生成且不可导出，密文存于应用私有目录。密文与服务器地址、认证域、分机账号绑定，任一项更改后须重新输入密码。
- 关闭开关立即删除密文和密钥；“注销并关闭后台服务”不删除。点击注册时即保存，若密码输错，重新输入正确密码覆盖。
- 加密测试（无需 SDK）：`javac -encoding UTF-8 -d out app/src/main/java/club/daishenghui/linefacet/PasswordCipher.java tests/java/club/daishenghui/linefacet/PasswordCipherTest.java`，再执行 `java -cp out club.daishenghui.linefacet.PasswordCipherTest`。

### V26.12.0902 铃声列表交互
- 设置 > 铃声与提示音直接展示来电铃声及短信提示音列表，点击名称或左侧标记立即选中并保存，不再弹出选择对话框、不再需要点击保存。
- 每行右侧独立播放/停止按钮，试听不改变已选项；切换试听时停止上一首，播放完成自动恢复图标。无声项不提供播放。离开页面、应用退到后台、进入通话时停止试听。
- 保留系统默认、无声、内置声音和导入功能，导入后自动刷新列表并显示选中状态。沿用旧版本设置键和音频文件，兼容原有配置。列表允许纵向滚动适配窄屏。

### V26.12.0901 铃声与短信
- 拨号键音默认开启，采用电脑版 Linefacet 的 12 个真实采样钢琴 WAV（0–9、*、#），在通话中按键仍独立发送 SIP INFO DTMF；钢琴音只是本地反馈，不替代 DTMF。设置中可关。
- 设置 > 铃声与提示音：来电、短信各自选音、逐行播放、无声、系统默认、从手机系统铃声选择或导入音频。预设共 11 个来电铃声（5 个原创手机风格音色 + 6 个电脑版自制备用音），6 个短信音（5 个原创 + 1 个电脑版提示音）。未捆绑 Apple、Samsung、小米等原厂专有录音；通过系统选择器或合法取得的文件导入。设备提供的系统铃声取决于厂商；受保护文件可能无法复制。
- 支持 Android 文件选择器提供的音频文件，MP3/WAV/OGG/M4A/AAC/FLAC 等具体支持由设备解码器决定；最多 20 MB，短信音不超过 30 秒。导入验证存在可播放音轨后复制到 app 私有文件夹，可多次导入，重启后仍可选。选择系统默认则跟随当前系统默认声音；选定系统列表中的具体音频则尝试复制。来电循环响铃至结束；短信每次新收信单次提醒（同批到达合并），当前来电/通话期间避免额外响铃。勿扰时保守静音，未实现优先联系人例外。
- 原消息页改为短信入口，发送手机号码、分机或 SIP URI，收发气泡和历史记录、异步发送结果（失败保留草稿）、通知栏点击进入短信页。新消息事件去重，历史消息不重播。需保持 SIP 服务注册在线；真实运营商短信需服务端配置 Dongle 短信网关及路由，SIP 2xx 仅表示受理，不代表运营商最终送达。本版本沿用单路协议限制，通话中不能主动发短信。
- SDK 修复版 GitHub Actions 已包含在 .github/workflows/build-android.yml。应用版本号 26.12.2602-android，versionCode 6。
- 原钢琴采样及声库授权参见 third_party/piano_samples/（GPL-2 独立音频资产），应用源码 GPLv3。新生成音频脚本 tools/generate_tones.py；音频在 APK 中仅打包 WAV。
- 回归测试新增消息请求关联、拒绝反馈、入站事件去重以及数据库重启不重播检查。Android 音频播放器、通知显示、文件导入、设备解码和真机仍待实际验证。

### V26.12.0802 通话灵动岛
- 默认在应用顶部状态区显示黑色圆角胶囊，来电/呼叫中显示状态，接通后显示通话计时和七条绿色圆头声纹。点击返回拨号页；通话结束自动恢复注册状态。手机窄屏使用紧凑尺寸，横屏及平板使用较宽尺寸。
- 声纹来自 AudioRecord/AudioTrack 实际双向 PCM 的短时 RMS 能量包络（不是声纹身份识别，也不是随机动画）。采用最近约 240ms 的能量历史、平滑增益与衰减；静音排除麦克风信号，保持时归零，音频断流后归零。不额外保存 PCM、不额外打开麦克风。
- 设置 > 通话灵动岛：应用内开关默认打开；后台悬浮开关默认关闭，可授权“显示在其他应用上层”后启用。仅有来电/呼叫/通话且应用不可见、屏幕亮起并解锁时才显示；使用系统允许的显示区域，不遮挡摄像头或状态栏；点击返回电话，结束通话/关闭服务时移除。不授予权限仍可使用应用内灵动岛与原有通知。厂商限制、安全页面、权限撤销及系统后台启动限制可能影响悬浮窗显示或点击返回，不能保证与 iOS 系统级灵动岛完全相同。
- Java 音频振幅测试（无需 SDK）：`javac -d out app/src/main/java/club/daishenghui/linefacet/VoiceLevels.java tests/java/club/daishenghui/linefacet/VoiceLevelsTest.java`，再执行 `java -cp out club.daishenghui.linefacet.VoiceLevelsTest`。新增测试通过，原 Python 四项集成测试通过。Android View、悬浮窗、真实音频与设备布局仍待 APK 编译及真机验收。

### 功能
- SIP REGISTER / 注销、续期和已注册账户断线重试，UDP / TCP / TLS；Digest MD5；G.711 PCMA/PCMU RTP。TLS 使用信任链验证，不跳过证书检查。信令 TLS 不代表 RTP 加密。
- 单账号、单路语音，呼出/来电/接听/拒接/取消/挂断、保持恢复、麦克风静音、免提切换、SIP INFO DTMF。来电自定义铃声与通知操作。
- SIP MESSAGE 文本消息。2xx 为受理而非最终送达证明；运营商短信由服务端配置短信网关。
- 本地 SQLite 通话记录、消息；联系人本地添加/删除/回拨；录音默认关闭，可在设置中自动录制或在通话中手动录制，详见 V26.12.2602。请遵守录音法律及告知义务。
- 前台服务持有连接与通话，不随 Activity 横竖屏重建。需明确授予麦克风及通知权限；系统强制停止、厂商省电策略等可中断连接。无开机自启或推送唤醒，不保证杀进程后来电。用户明确注销即可停止服务。
- 密码默认只传入内存服务，不落盘；开启“记住密码”后仅保存密文。主机/端口/账号等非密码字段存本地。记录保存在 app 私有目录，Android 备份禁用。日志界面仅保存当前会话的最近 120 行，不是完整持久化日志。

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
