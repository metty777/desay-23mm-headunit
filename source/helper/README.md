# helper — Avalon 车机助手 & 守护服务

同一份 Java 源码，用两个清单文件打成两个包（另有一个手机自测用的清单）：

| 包 | 包名 | 清单 | 作用 |
|---|---|---|---|
| **助手** | `com.autoai.appstore` | `AndroidManifest_store30.xml` | 给人用的界面（图标宫格、工具、日志）。必须用这个包名：它是车机内置白名单里唯一"未安装却在名单上"的包名，装上就不会被 10 秒清理；语音说「打开应用商店」拉起的就是它 |
| **守护服务** | `com.avalon.puller` | `AndroidManifest_puller18.xml` | 没有界面常驻需求，targetSdk 22 → 安装即有存储权限。负责：命令桥服务（手机 ↔ 车机 ↔ 电脑）、新装应用自动加白名单、开机 / 重装后**静默**拉起守护进程（v18 起不再有无障碍服务，全程不弹任何页面） |
| 守护服务（手机自测版） | `com.avalon.puller` | `AndroidManifest_phonetest.xml` | 在自己的 Android 手机上验证命令桥 / 守护脚本用：targetSdk 30 + MANAGE_EXTERNAL_STORAGE（Android 14+ 拒装 targetSdk < 23）。车机上不要用这个 |

## 🧑‍🔧 界面

| 应用 | 工具 | 日志 |
|---|---|---|
| ![apps](../../docs/screenshot_apps.png) | ![tools](../../docs/screenshot_tools.png) | ![log](../../docs/screenshot_log.png) |

| 长按某个应用 |
|---|
| ![menu](../../docs/screenshot_menu.png) |

* **顶部状态栏**：`● 网络`（外网探测）、`● 守护`（uid 1000 守护进程的心跳，读系统属性 `debug.avalon.hb`）、`● 防秒删`（开关，点一下切换）。
* **应用**：车机上所有能打开的应用，大图标宫格，「我安装的」在前、「车机自带」在后。点一下打开；长按出菜单：打开 / 加入白名单 / 应用信息 / 卸载（第三方）。右上角「显示全部已安装」会连没有桌面图标的系统组件一起列出来。
* **工具**：防秒删、沙发管家 HD（去这里装应用）、修复网络、加白名单、工程模式、守护服务、刷新应用、车辆信号（直连车机车辆数据服务的实测入口）、新手帮助。
* **日志**：运行日志 + 高级功能（手动输入包名加白名单、上传文件到网关手机）。

## 🛡️ 防秒删 + 自动白名单 = 不用再查包名

车机管家（`com.desaysv.vehiclemonitor`）每 10 秒扫一遍，把「非系统且不在白名单」的应用静默卸载。以前装任何应用都得先查到包名、手动加白名单。现在：

1. **防秒删**（默认开）：给车机管家发 `com.desaysv.vehicle_monitor.debug` 广播（extra `debug=false`）。这是它自己的调试开关（主界面右上角隐藏视图 300ms 内连点 8 下发的就是它），关掉后卸载逻辑整个停掉。只在内存里生效，车机管家进程重启后恢复——所以助手每次打开都会重发一次，装新应用时也会再发一次。
2. **自动白名单**：应用装好的一瞬间（`PACKAGE_ADDED`），助手界面和守护服务里的常驻服务都会立刻调用 `WhiteAppsService.addWhiteApp`（事务 1）把它写进白名单。这样即使之后车机管家重启、防秒删失效，应用也不会被清。

## 📶 修复网络

冷启动后车机的 OEM 防火墙默认开启：`/system/bin/iptables-firewall.sh` 把 iptables 的 `INPUT`/`OUTPUT` 策略设成 `DROP`，只放行 DNS、回包 ACK/FIN 和几个车机专用接口——**所有第三方应用都会"没网"**（不是按应用拦截，是一刀切）。关掉它的方法是工程模式里那个开关：`setprop vendor.sviptables.clear 1`，init 收到属性变化后跑一次 root 的 `iptables_clean` 把规则全清掉。

这里有个坑：init 的属性触发器只在值**变化**时触发，属性已经是 `1` 时再 `setprop … 1` 什么都不发生，所以旧守护脚本"每 30 秒清一次"其实只清了第一次。现在的守护脚本（v5.1）：

- 启动时先设 `0` 再设 `1`，强制触发；
- 每 30 秒用 `curl` 探测一次外网，不通就再来一次 `0 → 1`；
- 助手界面点「修复网络」→ 守护服务写 `/sdcard/c2/netfix` 标记 → 守护循环 2 秒内重新清规则并探测；
- 按身份自适应：由工程模式控制台启动时是 uid 1000（`system_app` 域，能关防火墙、能执行 `cmd` 工具）；由守护服务自己拉起时只是普通应用身份，只做保活心跳，不碰防火墙；
- 用 pid 文件 + `/proc/<pid>/cmdline` 防重复启动——车上曾经同时跑过两个循环，每条命令被执行两次。

守护脚本把状态发布到系统属性（`system_app` 域可写 `debug.*`，任何应用可读）：`debug.avalon.hb` 心跳、`debug.avalon.net` 外网探测结果、`debug.avalon.ver` 版本、`debug.avalon.fwt` 上次清防火墙的时间。

## 🏗️ 构建

不依赖 Gradle，一条脚本：

```bash
# 1. 生成一把自己的签名库（只需一次）
keytool -genkeypair -keystore avalon.jks -alias avalon -keyalg RSA -keysize 2048 -validity 36500 -storepass 你的口令
# 2. 构建
cd helper
KS_PATH=$PWD/avalon.jks KS_PASS=你的口令 KS_ALIAS=avalon ./build.sh all
#    → build/AvalonHelper30.apk（助手）  build/AvalonPuller18.apk（守护服务）
# 仓库 apk/ 里发布的就是这两个名字的包，未混淆。
# 手机自测版（可选）：
# MANIFEST=AndroidManifest_phonetest.xml OUT=AvalonPullerPhoneTest.apk KS_PATH=... ./build.sh puller
#   装到手机后：adb shell appops set com.avalon.puller MANAGE_EXTERNAL_STORAGE allow
#   把网关手机地址写进 /sdcard/c2/base.txt（例如 http://127.0.0.1:8090/cgi-bin/，手机自己当网关时）
```

**代码混淆是可选的**（R8：类名、方法名打乱）。仓库里发布的安装包没有混淆；想混淆自己构建的版本，设置 `R8_JAR` 指向 r8.jar 即可：

```bash
curl -LO https://dl.google.com/android/maven2/com/android/tools/r8/8.5.35/r8-8.5.35.jar
R8_JAR=$PWD/r8-8.5.35.jar KS_PATH=... KS_PASS=... ./build.sh all     # 混淆规则：proguard-rules.pro + aapt2 按清单生成的规则
```

混淆后的类名对照表在 `build/mapping.txt`，只留给自己排查崩溃用，不要随安装包发布。两个应用的界面上都带有 "made by metty" 署名（标题副标题、帮助页落款、安装包内 `assets/made-by-metty.txt`）。

需要 Android SDK（build-tools 34、platforms；android-34）和 JDK 11+（启用 R8 混淆时）。`ANDROID_SDK_ROOT` 可指定 SDK 位置。`./build.sh helper` 会顺手把产物复制到 `../gateway/www/WhitelistHelper.apk`（SOTA 载荷），`NOSYNC=1` 可关闭。

> 车机上已经装了旧版本的话，覆盖安装要求同一把签名库；换了签名库先卸载旧的（长按 → 卸载，或命令桥 `cmd package uninstall <包名>`）。

## 📦 装到车上的几条路

1. **SOTA 注入**（第一次、车上什么都没有时）：网关伪造「功能介绍」有更新 → 点更新 → 静默装上助手。见 `../gateway/README.md`。
2. **命令桥会话安装**（守护进程已在跑）：`../bridge/mac/next_session.sh helper` / `puller`，不再依赖 SOTA。
3. **助手 + 应用商店**：助手「工具」→ 沙发管家 HD，以后装别的应用都在这里装（新装应用自动进白名单）。手机上的当贝/沙发管家都有「手机推送 / 远程安装」，用手机浏览器上传 APK 即可。

## 🔧 源码结构

| 文件 | 内容 |
|---|---|
| `java/com/avalon/helper/MainActivity.java` | 全部界面 + 动作（白名单、工程模式、安装、上传、网络探测、防秒删、长按菜单） |
| `BridgeService.java` | 守护服务的常驻服务：命令桥轮询、`PACKAGE_ADDED` 自动白名单、**内嵌的守护脚本 `DAEMON`**（`extract_daemon.py` 抽成 `../bridge/daemon.sh`） |
| `TriggerReceiver.java` | 开机 / 重装 / U 盘事件唤醒；接收助手发来的 `WAKE` / `NETFIX` / `CMD` 指令。开机后**静默**拉起守护服务（v18 起没有无障碍服务，不会弹任何页面） |
| `WlService.java` | 前台服务版加白名单（Receiver 里不能 bindService，转给它做） |
| `Uploader.java` / `Beacon.java` / `CrashHandler.java` | 文件回传到网关手机、信标、崩溃上报（都经网关劫持的域名） |
| `res/drawable/*.xml` | 全部图标都是手写的矢量图（启动图标是小汽车 + 星星，自适应图标） |

两个包名共用一份代码，所以资源用 `getResources().getIdentifier("ic_tool_shield", "drawable", getPackageName())` 按名字取，不依赖编译期 `R` 类。代码里不用匿名类 / lambda / 泛型 `Comparator`（d8 在这条工具链上会崩），全部是顶层具名类。

## 🧪 踩过的坑

- **清单里 `TriggerReceiver` 的 intent-filter**：U 盘挂载（`MEDIA_MOUNTED`）带 `<data android:scheme="file">`，如果和开机、重装等事件放在同一个 filter 里，不带 data 的广播全部匹配不到。必须拆成两个 `<intent-filter>`。
- **长按菜单**：菜单在手指还按着时就弹出来了，抬手那一下会落在菜单上当成点击。菜单项在弹出后 450ms 内忽略点击。
- **守护服务在手机模拟器上**：Android 11 会对 targetSdk 22 的应用弹"权限审核"窗口；车机上没有 PermissionController，不会弹。
