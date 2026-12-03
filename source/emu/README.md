# emu — 在电脑上跑起车机的应用层

把德赛 23MM 车机的**应用层**搬进通用的 Android 11 模拟器：原厂桌面、工程模式、CarService 和配套应用都能在电脑上跑起来，用来调试界面、脚本和 APK，不用每次坐进车里。

```
emu.sh    ── 控制脚本（启动 / 可写系统 / 推 jar / 重签安装 / 截图 / 看崩溃）
fakevhal/ ── 假的车辆 HAL（纯 Java 的 HIDL 服务端，给 CarService 喂车辆属性）
```

## 为什么是"应用层"

车机原厂的 system / vendor 镜像**原样跑不了**：依赖 SA8155 的私有外设、车身 MCU（RH850）、AVC-LAN 子 MCU（RL78）和 HSM，31 个内核模块全是硬件私有的，通用模拟器没有这些硬件。可行的做法是只搬应用层——系统 APK 用 AOSP 公开的 platform 测试密钥重签后装进 userdebug 模拟器，它们就变成了真正的平台应用（uid 1000）。

## 前置条件

| 需要 | 说明 |
|---|---|
| Android SDK | `emulator`、`platform-tools`、`build-tools`（默认 34.0.0，`BT_VER` 可改）、`platforms/android-34`。用 `ANDROID_SDK_ROOT` 指定位置 |
| 系统镜像 | `system-images/android-30/default/arm64-v8a`（sdk_phone_arm64-userdebug，AOSP test-keys 签名）。建议复制一份再建 AVD，免得污染 SDK 里的镜像 |
| AVD | 名字默认 `car30`（`AVD` 可改），1920×720、density 160，和车机屏幕一致 |
| AOSP platform 密钥 | `build/make/target/product/security/platform.pk8` 与 `platform.x509.pem`（AOSP 源码树里公开的测试密钥）。用 `AOSP_PLATFORM_PK8` / `AOSP_PLATFORM_X509` 指定；不随仓库提供 |
| 车机的 framework jar | `android.car.jar`、`dsv-platformadapter.jar`、`desaysv-phonelinklib.jar`，从你**自己的固件**的 `/system/framework` 里取（本仓库不提供固件）。用 `CAR_FRAMEWORK_DIR` 指向那个目录 |
| 车机的系统 APK | 同样从固件里取。想跑 CarService 的话还需要 `CarService.apk` 放到 `fakevhal/`（假 HAL 运行时要借它里面的 HIDL 生成类） |

## 步骤

```bash
export CAR_FRAMEWORK_DIR=/path/to/fw/system/system/framework
export AOSP_PLATFORM_PK8=/path/to/platform.pk8 AOSP_PLATFORM_X509=/path/to/platform.x509.pem

./emu.sh start            # 带 -writable-system 启动（加 window 参数可开窗口操作）
./emu.sh boot             # 等开机
adb -s emulator-5554 root && adb -s emulator-5554 disable-verity && ./emu.sh stop && ./emu.sh start && ./emu.sh boot
./emu.sh remount          # /system 可写（overlay，内容保留）
./emu.sh bootcp           # 推 3 个 jar + 写 /system/etc/init/car_boot.rc（只需一次）
./emu.sh stop && ./emu.sh start && ./emu.sh boot && ./emu.sh remount   # BOOTCLASSPATH 重启后生效

./emu.sh install /path/to/DsvEngMode.apk && ./emu.sh launch eng       # 工程模式
./emu.sh install /path/to/DsvLauncher.apk && ./emu.sh launch launcher  # 原厂桌面
./emu.sh install ../../helper/build/AvalonHelper30.apk && ./emu.sh launch helper
./emu.sh shot shot.png && ./emu.sh crash
```

`emu.sh install` 会先用 AOSP platform 密钥重签再安装——车机系统应用全是 `android.uid.system`，不重签在模拟器里拿不到平台身份。

## 已经能跑 / 还缺

**能跑**：原厂桌面（234MB，主页的 3D 车模、天气面板、点击滑动都正常）、工程模式（25 项宫格全部显示，含量产车上被 EOL 判定藏起来的「ADB模式切换」），以及 CarFrameworkPackageStubs、CarService、SVCarInfo、PlatformAdapter、CarModelUpdate、MessageCenter、MediaService、MusicManager、CarState、CarLink、BtPhone 共 11 个配套应用。

**还缺**：
- CarService 需要 vehicle HAL。`fakevhal/` 是一个假的车辆 HAL：纯 Java 的 HIDL 服务端，用 `app_process` 跑，不依赖 NDK。属性表从 `CarService.apk` 里反射得来（2386 个属性，含 2010 个德赛私有的 `SVCAR_*`），目前 2381 个被接受。CarService 能走过 VehicleHal、FeatureController、UserService、PowerManagement，**卡在 CarAudioService**——车机的 `car_audio_configuration.xml` 引用 `BUS00_MEDIA` 这类总线设备，模拟器的音频 HAL 没有。`fakevhal/src/fakevhal/FakeAudioControl.java` 是配套的假 audiocontrol HAL。
- 假 HAL 不随开机自启，重启后要 `./emu.sh vhal`；`./emu.sh vhalcmd S CURRENT_GEAR 8` 可以改车辆状态（S/F/T 设 int/float/string，E 重发事件）。
- 仪表、真车车模、华为语音这三件要真车硬件或 HMS 共享库，暂时搬不了，所以桌面底部的卡片是空的。

## 构建假 HAL

```bash
cd fakevhal && ./build.sh      # javac → d8 → build/fakevhal.jar（JAVAC 可指定 javac；需要 platforms/android-34）
```

桩类（`stubs/`）只参与编译，不进 dex；运行时用框架和 `CarService.apk` 里的真类。协议细节（`IVehicle` 事务码、应答格式、回调）都按车机 CarService 里 HIDL 生成类的反编译抄的，见 `src/fakevhal/HidlBase.java` 与 `VhalServer.java` 的注释。

## 踩过的坑

- **工程模式一启动就崩**（`NoClassDefFoundError: android.car.hardware.property.CarPropertyManager`）：通用镜像的 BOOTCLASSPATH 里没有车机那几个 jar。推到 `/system/framework`，并在 rc 里 `on init` 导出 `BOOTCLASSPATH`。注意 init 的 `export` 行多一个参数就报 `export requires 2 arguments`；`init.environ.rc` 那一行有前导空格，sed 要写 `^ *export`。
- **重启后 `/system` 又变回只读**：第一次 `adb remount` 建好 overlay 后要再重启一次，之后 overlay 在开机时自动挂上。规则：重启后先 `./emu.sh remount` 检查，只读才处理。
- **推进 priv-app 的应用**要连同 `privapp-permissions` 里的条目一起带上：模拟器 `ro.control_privapp_permissions=enforce`，SELinux 也是 enforcing（`vhal` 命令会临时 `setenforce 0`）。
- **CarService 必须在 vehicle HAL 注册之后再启动**（它用阻塞的 `getService` 等服务，之后不会醒）；假 HAL 不随开机自启。
- **`pkill -f fakevhal` 会连自己的 adb shell 一起杀**，用 `pidof app_process`。
- **VINTF 清单要声明 HAL**（改 `/system/etc/vintf/manifest.xml` 加 `<hal>` 条目，重启生效），否则 hwservicemanager 报 `Cannot find entry` 拒绝注册。
- **在 Bash 工具里用 `( cmd & )` 启动的模拟器会随命令结束被杀**，要放到后台任务里跑。
