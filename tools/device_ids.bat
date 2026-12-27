@echo off
chcp 65001 >nul
set PKG=club.daishenghui.linefacet
where adb >nul 2>nul || (echo 没有找到 adb。请先安装 Android platform-tools，并加入 PATH。& pause & exit /b 1)
echo 请用数据线连接手机，打开“USB 调试”，并在手机上允许这台电脑。
echo 小米手机还要打开“USB 调试（安全设置）”。
adb wait-for-device
adb shell pm path %PKG% | findstr package: >nul || (echo 手机上没有安装 LineFacet。& pause & exit /b 1)
echo.
echo [1/2] 授权读取 IMEI
adb shell appops set %PKG% READ_DEVICE_IDENTIFIERS allow
adb shell appops get %PKG% READ_DEVICE_IDENTIFIERS
echo.
echo [2/2] 读取真实 MAC 需要把 LineFacet 设为设备管理者。
echo 手机上不能登录任何账号（小米、华为、谷歌账号等都要先退出，完成后可重新登录）。
echo 设置后手机会显示“由您的组织管理”。卸载前要在“关于 LineFacet”中解除。
choice /c YN /m "现在设置吗"
if errorlevel 2 goto done
adb shell dpm set-device-owner %PKG%/.Admin
:done
echo.
adb shell am force-stop %PKG%
adb shell monkey -p %PKG% -c android.intent.category.LAUNCHER 1 >nul 2>nul
echo 完成。请在手机上打开“关于 LineFacet - 本机信息”，查看有没有显示 IMEI 和 MAC。
pause
