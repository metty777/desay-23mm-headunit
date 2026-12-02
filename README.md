<div align="center">

<img src="docs/banner.png" alt="desay-23mm-headunit —— 丰田 8155 车机装 App 自由指南" width="100%">

**脱离 root、不换系统，给丰田 8155 车机装上任意 App 的研究记录与工具**

[![platform](https://img.shields.io/badge/platform-Android%2011%20%C2%B7%20DSV%2023MM-3B82F6?style=flat-square)](README.md#-1-为什么这台车这么难装第三方应用)
[![car](https://img.shields.io/badge/car-Toyota%20Avalon%202024%20%C2%B7%20SA8155P-EF4444?style=flat-square)](README.md#-2-最终可行的路径)
[![gateway](https://img.shields.io/badge/gateway-Go%201.21%2B-00ADD8?style=flat-square)](gateway/README.md)
[![helper](https://img.shields.io/badge/helper-Java%20%C2%B7%20no%20Gradle-F97316?style=flat-square)](helper/README.md)
[![attempts](https://img.shields.io/badge/attempts-39%20documented-22C55E?style=flat-square)](README.md#-4-尝试记录)
[![root](https://img.shields.io/badge/root-not%20required-8B98A5?style=flat-square)](README.md#-46--不建议再投入的方向)
[![source](https://img.shields.io/badge/source-not%20open--sourced%20yet-8B98A5?style=flat-square)](README.md#-许可证)

</div>

> 🎯 丰田中国 8155 车机（德赛西威 **23MM** 平台，Android 11）安装第三方 APK 的研究记录与工具。
> 📝 记录于 2024 款亚洲龙（固件 `04.77_251208_C1_hk_128`）。同平台的凯美瑞等车型机制相同。
> 🧑‍🤝‍🧑 车主 + 两轮 AI 协作，从「一个 App 都装不上」到「沙发管家里随便点，装完就能用」。
> ✍️ **made by metty**

本仓库只收录**与安装第三方 APK 有关**的内容：可行路径、工具源码，以及我们试过的**所有**方法——成功的和失败的（失败的写得特别详细，因为踩坑记录比成功经验更值钱 💸）。整件事是怎么一步步发生的，见下面的 [🏆 里程碑时间线](#-里程碑时间线这一切是怎么发生的)。
固件解密、密钥、车机系统文件、第三方安装包都不在仓库里。

![助手的应用页](docs/screenshot_apps.png)

---

## ⚠️ 免责声明（认真版，就这一段是严肃的）

- 🚫 **不要在驾驶中操作**。停车、拉手刹、再折腾。
- 🔥 工程模式里有烧机、刷底层固件、EOL 判定、恢复出厂等危险项，**看都别多看一眼**。
- 🛠️ 仅用于**自己的车辆**的研究。改动车辆软件可能影响保修，某些操作有风险，后果自负。
- 🔐 本仓库不含任何密钥、固件、第三方应用安装包，也不提供绕过签名校验的方法。

---

## 🏆 里程碑时间线：这一切是怎么发生的

整条链子环环相扣，**前一个里程碑拿到的情报，是下一个里程碑的前提**。最底下那一块基石——WebView 渲染进程漏洞——本身并不能装应用，但没有它就没有后面的一切：车机的系统应用全靠它拉回来，之后每一个关键发现都是对着这些应用读代码读出来的。

```
🧱 WebView 渲染进程漏洞（V8 8.3 / Chromium 83，32 位、无指针压缩）
│   渲染进程任意读写 → wasm 跳转表 RWX 页原生代码执行 → 直接发系统调用
│   └─► 从车里拉回 100+ 个系统文件：车机管家、SOTA 升级器、工程模式、语音助手、framework、SELinux 策略…
▼
🕵️ 离线读代码，三个决定性发现
├─► 车机管家：白名单服务任何应用都能调；每 10 秒清理非白名单应用；内置名单里有个"未安装"的包名 com.autoai.appstore
├─► SOTA 升级器：「检查更新」响应里 data 必须是对象、数组放在 data.app_versions —— 之前 11 种写法全错
└─► 语音助手：「打开应用商店」会按固定组件名启动 com.autoai.appstore —— 装上以后怎么把它拉起来的答案
▼
🎉 2026-12-01 21:46 伪造「功能介绍有更新」→ 点击 → 我们的第一个应用被静默安装，并且靠包名活过了 10 秒清理
▼
🎙️ 2026-12-01 23:15 语音「打开应用商店」拉起助手 → 终于有代码在普通应用进程里跑起来了
▼
🧰 2026-12-01 工程模式「以太网检测」= uid 1000 命令控制台 → 2026-12-02 守护循环 + 命令桥 → 之后所有操作都在电脑上远程完成
▼
🤖 2026-12-02 ~ 12-03 自动化：会话安装、无障碍自动恢复、防秒删、防火墙自动关闭、图标化助手
```

<details>
<summary><b>每个里程碑的细节（点开看）</b></summary>

**🧱 2026-11-29 ~ 11-30：WebView 渲染进程漏洞链**

- 目标：车机系统 WebView `83.0.4103.120`（Chromium 83 / **V8 8.3**，2020-07 的版本），运行在 **32 位用户态、无指针压缩**；车机系统补丁级别停在 2021-10（`RQ3A.211001.001`）。
- 入口：导航 App「设置 → 隐私 → 第三方共享清单」里的网易云信条款页（及其内嵌的七鱼客服 iframe）。车机连上手机热点后，网关把这个页面替换成我们自己的页面。
- 漏洞：**CVE-2020-16040**（TurboFan，公开 PoC 影响 Chrome ≤ 87）。在车机上可用：越界数组长度 -1 → `addrof` / `fakeobj` → 渲染进程内任意读写。
- 代码执行：公开的 64 位 PoC 不适用于 32 位。对着 V8 8.3 源码推出 32 位下 `WasmInstanceObject` 的字段偏移（`jump_table_start` 在实例 +0x40），发现 **V8 8.3 默认不给 wasm 代码页写保护**——跳转表所在页是 RWX。把机器码写进去、再把 `imported_function_targets[0]` 改成它的地址，一次 wasm 调用就落进我们的代码（实测 `mov r0,#0x5A; bx lr` 返回 90）。中途还解决了 GC 把伪造对象回收掉的问题（把一个 `Uint32Array` 自身的长度和外部指针改掉，得到不依赖伪造对象的任意读写原语）。
- 系统调用：写了一个通用 `svc #0` 桩，渲染进程里能 `open/read/close`。进程身份实测：`com.android.webview:sandboxed_process0`，隔离 uid 99020，seccomp 过滤器开启，SELinux 域 `isolated_app`。
- **它拿回了什么**：`/proc/self/maps`（219KB）、SELinux 策略、13 个目录的清单，然后分几轮把车机系统文件拉回来——**13 个文件 134MB、45 个文件 132MB，外加车机管家 / 工程模式 / 华为语音助手等 APK**。车机的 SELinux 策略也是这时拿到的（48491 条规则，后面判断"uid 1000 能做什么"全靠它）。
- 它做不到什么：渲染进程处于 `isolated_app` 域，`startService / bindService / broadcast` 全被系统服务拦截，`startActivity` 也过不了调用方校验——**所以它装不了应用**。但它的价值不在装应用，而在"让我们第一次看见车机里面长什么样"。
- 在本地搭了同版本 WebView 的 Android 11 模拟器，所有试探先在模拟器上调通再上车，没有拿车机当试验台。

**🕵️ 2026-12-01：三个决定性发现（全部来自上面拉回的应用）**

- **车机管家 `DsvVehicleMonitor.apk`**：车上没有权限控制器，运行时权限只由车机管家发给白名单里的应用；`MasterServices` 里有一个 10 秒一次的清理循环，非系统且不在白名单的包直接静默卸载；白名单写入服务 `WhiteAppsService` 的权限级别是 **normal**——任何普通应用都能调。还有：内置白名单里有 `com.autoai.appstore`，车上并没装这个包。结论：**只要能让任意一个普通应用在车上跑起来，就能把自己写进白名单。**
- **SOTA 升级器 `DsvSota`**：它持有 `INSTALL_PACKAGES`，是车上唯一的静默安装器。读它的解析代码才知道：响应 `data` 必须是**对象**，数组放在 `data.app_versions` 里——之前试的 11 种写法全部把数组直接当 `data`，所以永远"无更新"。
- **语音助手 `HuaweiHiVoiceCar.apk`（294MB）**：内置表 `default_app_info_list.json` 里写着「应用商店 = `com.autoai.appstore` / `com.autoai.appstore.home.ui.MainActivity`，按类名打开」。这就是"应用装上以后怎么第一次启动它"的答案——从未启动过的应用收不到任何广播，深链和桌面搜索都拉不起它。

**🎉 2026-12-01 21:46：第一个自己的应用在车上活下来**

网关按正确结构伪造「功能介绍有更新」→ 点击 → 升级器静默装下我们的 APK（它不校验下载到的包名与目标是否一致）。包名用 `com.autoai.appstore`，恰好在内置白名单里，于是没有被 10 秒清理带走。

**🎙️ 2026-12-01 23:15：拉起助手**

给助手加上语音助手要找的那个类名，语音说「打开应用商店」就能把它拉起来——从这一刻起，我们有了**一个普通应用进程里的代码执行**，白名单、工程模式、安装全部由此展开。

**🧰 2026-12-01 ~ 12-02：从"能在车上跑代码"到"在电脑上远程操作"**

从拉回的 `DsvEngMode.apk` 里读出「以太网检测」页其实是一个 uid 1000 的命令控制台（以 system 身份 `Runtime.exec`）。助手一个 `startActivity` 就能打开它，在里面启动一个守护循环，再配合守护服务和手机上的 HTTP 队列，做成命令桥。之后安装、授权、查状态都不用再碰车机屏幕。

**🤖 2026-12-02 ~ 12-03：把它变成"普通人能用"**

会话流式安装（不再依赖 SOTA）、无障碍服务自动把守护进程拉起来、防秒删、防火墙自动关闭、图标化的助手界面。

</details>

> 漏洞探针页面和利用代码本身不在本仓库（见第 8 节）。这里记录的是它做了什么、为什么它是整条链的基石。

---

## 🤔 1. 为什么这台车这么难装第三方应用

德赛西威给这台车机上了五道锁 🔒🔒🔒🔒🔒：

| 机制 | 行为 | 影响 |
|---|---|---|
| 🧹 **车机管家**（`com.desaysv.vehiclemonitor`） | 每 10 秒扫描一次已安装应用，**非系统且不在白名单的包直接静默卸载** | 装上的第三方应用活不过 10 秒（我们管它叫「秒删」） |
| 🙅 无权限弹窗 | 车机没有 AOSP 的权限控制器，运行时权限只由车机管家授予，且只给白名单里的应用 | 第三方应用拿不到存储、安装等权限 |
| 🧱 OEM 防火墙（`sviptables`） | 开机时 `/system/bin/iptables-firewall.sh` 把 `INPUT`/`OUTPUT` 策略设为 `DROP`，只放行 DNS 和回包 | 第三方应用联网全被拦——**所有应用一起「没网」**，不是按应用拦 |
| ✍️ 安装器签名校验 | 更新已安装的应用时要求与原包同证书 | 无法覆盖任何预装应用 |
| 📦 唯一的静默安装器 | 车机管家「检查更新」背后的 `com.desaysv.ivi.sota`（平台签名，持有 `INSTALL_PACKAGES`） | 只有借助它才能不弹窗安装 |

但它也留了两扇门 🚪🚪：

| 入口 | 为什么是门 |
|---|---|
| 🗝️ **白名单入口** | `WhiteAppsService` 的权限级别是 normal，任何应用都能调 `addWhiteApp` 把自己写进白名单 |
| 🗝️ **车机管家的调试开关** | 主界面右上角有个 50×50dp 的透明视图，300ms 内连点 8 下会发广播 `com.desaysv.vehicle_monitor.debug`（extra `debug=false`），之后它就不再卸载任何应用。任何应用都能发这个广播 |

一句话：**先想办法让一个自己的应用在车机上活下来，剩下的事都好办。** 🎉

---

## 🛣️ 2. 最终可行的路径

```
📱 手机开热点 + 运行网关（DNS 劫持 + HTTPS 拦截 + 伪造「检查更新」响应）
        │
        ▼
🚗 车机管家 → 检查更新 → 「功能介绍」出现【更新】 → 点击
        │  （实际下载安装的是我们自己的 APK，包名必须是 com.autoai.appstore）
        ▼
🤖 静默安装「Avalon 车机助手」──► 🎙️ 语音说「打开应用商店」把它拉起来
        │
        ▼
🛡️ 助手自动开启「防秒删」+ 新装应用自动进白名单 → 以后在沙发管家里随便装
        │
        ▼
🧰 助手「工具」页 →「工程模式」→「以太网检测」= 以 system（uid 1000）执行命令的控制台
        │
        ▼
🔗 在控制台启动守护脚本 → 建立「命令桥」（手机 ↔ 车机 ↔ 电脑），之后全部远程操作
        │
        ▼
📶 守护进程顺手把防火墙关掉，第三方应用从此有网
```

关键事实（均有实测依据）：

1. **「检查更新」的响应格式**：车机 POST `https://toyota23mm-ota.desaysv-iov.com/toyotagateway-23mm/sota/1.0/check`，响应必须是 `{"code":200,"data":{"app_versions":[…]}}`。`data` 必须是**对象**，数组放在 `data.app_versions` 里。之前试过的十几种把数组直接当 `data` 的写法全部被忽略（显示「无更新」）。完整字段见 [`gateway/README.md`](gateway/README.md)。
2. **伪装目标**必须是车机已安装并上报的应用。「功能介绍」（`com.huawei.hmsforcar.onlinemanual`）是个无用的预装应用，最适合当目标。
3. **装进去的可以是任意新包**：安装器不校验包名与目标是否一致；但更新已安装的包时要求同签名——所以**不能**用它覆盖微信、功能介绍等预装应用。
4. **包名必须是 `com.autoai.appstore`**：这是车机内置白名单表里唯一「未安装却在名单上」的包名，用它就能躲过 10 秒清理。
5. **首次启动**：从未启动过的应用收不到任何广播，深链和桌面搜索都拉不起来它；语音助手「打开应用商店」会**按显式组件名**启动 `com.autoai.appstore/com.autoai.appstore.home.ui.MainActivity`，所以助手里要有这个类。
6. **工程模式**（`com.desaysv.dsvengmode`）以 uid 1000 运行，菜单里的「以太网检测」页就是一个命令控制台（按空格分词执行，只显示标准输出）。量产车上 ADB 开关一项因 EOL 判定完成而被隐藏，但属性可以直接设。
7. uid 1000 **能做**：`cmd package install-create/install-write/install-commit`（会话流式安装）、`cmd appops set`、`cmd package grant`、`setprop vendor.sviptables.clear 1`、`setprop debug.*`、读写 `/data_fota`、启动 init 服务。
   uid 1000 **不能做**：`pm install`（SELinux 不允许 system_app 执行 app_process）、`cmd settings put secure`（空指针）、写 U 盘、设置 `service.adb.tcp.port`。

---

## 🧑‍🔧 3. 助手怎么用（新手三步）

| 📱 应用 | 🧰 工具 | 📋 日志 |
|---|---|---|
| ![应用](docs/screenshot_apps.png) | ![工具](docs/screenshot_tools.png) | ![日志](docs/screenshot_log.png) |

> 长按任意图标还有菜单：打开 / 加白名单 / 应用信息 / 卸载
>
> ![长按菜单](docs/screenshot_menu.png)

1. 🎙️ 语音说「打开应用商店」打开助手。看一眼右上角：`● 防秒删 开`（绿色）就好。
2. 🛒 点「沙发管家 HD」→ 下载安装你想要的应用。**不用再查包名、不用先加白名单**。
3. 🔄 装完回到助手，应用宫格里就有它了。新应用会在装好的一瞬间自动进白名单。

顶部三个胶囊的含义：

| 胶囊 | 含义 | 变红了怎么办 |
|---|---|---|
| `● 网络` | 每 15 秒探测一次外网 | 点它 → 「修复网络」（让守护进程重新关闭防火墙，2 秒内生效） |
| `● 守护` | uid 1000 守护进程的心跳 | 「未运行」→ 通常 1 分钟内无障碍服务会自动拉起；等不到再手动：工程模式 →「以太网检测」→ 输入 `sh /sdcard/c2/daemon.sh` |
| `● 防秒删` | 车机管家的卸载开关 | 关了就点一下打开（每次打开助手默认自动打开） |

它是怎么做到「不用查包名」的：

- 🛡️ **防秒删** = 给车机管家发它自己的调试广播（`debug=false`），卸载逻辑整个停掉。只在内存里生效，所以助手每次打开、每次装新应用都会重发一次。
- ⚡ **自动白名单** = 应用装好的一瞬间（`PACKAGE_ADDED`），助手界面和守护服务里的常驻服务都会立刻调用 `WhiteAppsService.addWhiteApp`。
- 📶 **修复网络** = 守护服务写一个 `/sdcard/c2/netfix` 标记，守护循环看到就把防火墙开关 `0 → 1` 切一次。

---

## 🧪 4. 尝试记录

标记：🏆 里程碑　✅ 成功　❌ 失败（已闭环，不用再试）　⏳ 方案就绪，等待真车验证

### 4.1 第一轮（2026-11-28 ~ 11-30）：网络侧与 WebView 🕸️

车机连上手机热点，手机做 DNS 劫持和 HTTPS 拦截，从这个位置观察和篡改车机的全部网络请求。

| # | 方法 | 做法 | 结果 | 原因 / 结论 |
|---|---|---|---|---|
| 1 | 全端口扫描找服务 | 从手机对车机扫 1–10000 端口 | ❌ | 零开放端口。车机是纯客户端，没有 ADB/诊断服务暴露 |
| 2 | 车机浏览器/WebView 的 JS 桥 | 替换导航、网易云音乐、七鱼客服、微信外链等页面，枚举注入对象 | ❌ | 4 个 WebView 容器都没有任何可用的桥，未知 scheme 被静默丢弃 |
| 3 | 🏆 **WebView 渲染进程漏洞**（V8 8.3 / Chromium 83，32 位无指针压缩，CVE-2020-16040） | 从隐私条款页进入，逐步做到：渲染进程任意读写 → wasm 跳转表 RWX 页原生代码执行 → 直接发系统调用 → 直接发 binder 事务 | 🏆 **里程碑**（本身装不了应用，但是后面一切的前提） | 渲染进程处于 `isolated_app` 域：不能 `startService/bindService/broadcast`（AMS 拦截隔离调用方）、`startActivity` 被调用方校验拦截、socket 被 seccomp 拦、拿不到 `package` 服务——所以它**不用于安装**。但它从车里拉回了 100+ 个系统文件（车机管家、SOTA 升级器、工程模式、语音助手、SELinux 策略），第 12、14、15、16、18 条的答案全部来自对这些文件的离线分析。见上面的「里程碑时间线」 |
| 4 | 微信更新通道 | 劫持 `dldir1.qq.com/.../car/2.0/update.xml`，下发任意 APK（官方 242MB 包和自建包都能完整下载并校验 md5） | ❌ | 安装器强制「与车机预装微信同证书」；换成同包名、更高版本号的自签包同样被拒（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。低版本（1.0.13，带安装权限）又因降级被拒 |
| 5 | 腾讯静默安装器 `com.tencent.sotainstaller` | 它是导出的服务，走 PackageInstaller 会话、不校验签名 | ❌ | 需要存储权限；车机没有权限弹窗，权限只由车机管家发给白名单应用，而它不在白名单。另一条「反射调用安装」的路径依赖的方法在 Android 11 已不存在 |
| 6 | 腾讯随行（WeCar）的升级通道 | 劫持 `gw.tai.qq.com/sota/v2/checkApkUpgrade` | ❌ | 响应头带 ECDSA 整体签名，无法伪造 |
| 7 | 微信云控资源通道（`cloudres`） | 可劫持，可注入 `postAction` | ❌ | 只下发资源文件，不安装 APK |
| 8 | 德赛商店链（社区工具 AppStoreScan 的做法：DES 弱密钥，密钥=设备号前 8 字节） | 伪造 `sdkInit / downloadDetail` | ❌ | 这台车从未调用过商店接口，没有商店载体 |
| 9 | 伪造 SOTA「检查更新」响应（早期） | 把请求体原样回显、换各种字段名，共试 11~12 种结构 | ❌ | 结构不对，客户端全部忽略（显示「无更新」）。正确结构见第 2 节，直到 12-01 读到客户端解析代码才解决 |
| 10 | 从渲染进程直接拉起系统安装确认框 | `startActivity(ACTION_VIEW, content://…apk)` | ❌ | 来源包（导航）未声明 `REQUEST_INSTALL_PACKAGES`，安装器直接中止；最终 `startActivity` 本身也被调用方校验拦截 |
| 11 | 用 OEM 的权限授予接口（`IPackageManager` 事务 192） | 渲染进程直接发 binder 事务给自己授权 | ❌ | 渲染进程拿不到 `package` 服务句柄 |

这一轮**没有一条方法直接装上了应用**，但产出了整条链的基石：确认了车机的签名体系（平台密钥 `CN=23MMHig, O=DSV`、腾讯 WeCar、丰田 FTRD、AOSP testkey 四类）、找到了 SOTA 的真实数据模型，并且——最重要的一点——通过 WebView 漏洞链**拉回了车机系统应用**。第二轮的每一个突破，都是对着这批文件读代码读出来的。

### 4.2 第二轮（2026-12-01）：SOTA 通道打通 🎉

| # | 方法 | 结果 | 说明 |
|---|---|---|---|
| 12 | 🏆 **SOTA 注入（正确结构）** | ✅ | 读客户端代码确认 `data` 必须是对象、数组在 `data.app_versions`；改对后「功能介绍」出现【更新】，点击即静默安装。**从此有了任意新包的安装通道** |
| 13 | 用 SOTA **覆盖**预装应用（功能介绍、微信、全民K歌、虚拟形象、日历） | ❌ | 同包名不同签名 → `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。需要厂商私钥，不可能 |
| 14 | 🏆 助手装上后存活 | ✅ | 发现 10 秒清理循环；实测 `com.autoai.appstore` 在内置名单里，改用这个包名后常驻 |
| 15 | 助手加白名单 | ✅ | `WhiteAppsService` 事务 1 `addWhiteApp(ArrayList<String>)`，普通应用即可调用 |
| 16 | 🏆 助手首次启动 | ✅ | 从未启动的应用收不到广播；桌面搜索表是静态 22 个包名；深链被导航吞掉。最终靠语音助手「打开应用商店」的显式组件名拉起 |
| 17 | 助手联网 | ✅ | 被 OEM 防火墙拦截；工程模式里有防火墙开关（`setprop vendor.sviptables.clear 1`），关掉后恢复，重启后需重做 |
| 18 | 🏆 **工程模式控制台** | ✅ | uid 1000 的命令执行。量产车上看不到入口，用助手的按钮 `startActivity` 拉起 |
| 19 | 控制台直接 `pm install` | ❌ | system_app 域不允许执行 `app_process`，`pm/am/cmd` 都起不来 |
| 20 | U 盘直装（社区工具「阿巴阿巴辅助」的做法：扫描 `/mnt/media_rw/usb0` 后 `pm install`） | ❌（本车未复现） | 本车 uid 1000 读 U 盘被 SELinux 拒绝（EACCES），且 `pm` 不可用。可能与固件版本或 USB 口有关 |
| 21 | 助手用文件选择器选 APK 安装 | ❌ | 车机没有 DocumentsUI，`ACTION_OPEN_DOCUMENT` 无处可去 |
| 22 | 取文件 | ✅ | 车机没有文件选择器，另做一个 targetSdk 22 的后台组件（安装即有存储权限），从应用专属外部目录上传。它当时叫「取文件小包」，后来功能扩展成命令桥 + 自动白名单 + 自动拉起守护进程，改名为「守护服务」（包名仍是 `com.avalon.puller`） |

### 4.3 第三轮（2026-12-02）：远程化与自动化 🔗

| # | 方法 | 结果 | 说明 |
|---|---|---|---|
| 23 | 🏆 **命令桥**（手机 HTTP 队列 ↔ 车机守护服务 ↔ uid 1000 守护进程 ↔ 电脑脚本） | ✅ | 之后所有操作都在电脑上远程完成，不再需要在车机屏幕上点 |
| 24 | 守护进程里直接跑 `cmd` 工具 | ✅ | 报错 `Failed transaction` 的根因：SELinux 不允许 system_server 接收 FUSE 文件描述符；把命令包进管道即可 |
| 25 | 用 `cmd package install-create/write/commit` 安装 | ✅ | 绕开 `pm`，守护进程可自行安装/升级助手，不再依赖 SOTA |
| 26 | 给沙发管家开「允许安装未知应用」 | ✅ | `cmd appops set com.shafa.markethd REQUEST_INSTALL_PACKAGES allow` |
| 27 | 沙发管家 | ✅ | 车机版可正常安装软件；电视版装错后 UI 不适配 |
| 28 | 甲壳虫 ADB 助手 | ❌ | 装上了，但对开启 ADB 没有帮助 |
| 29 | 🏆 **无障碍自动恢复** | ✅ | 守护进程被杀后约 2~3 分钟，守护服务自动进入工程模式把守护重新拉起（实机验证） |
| 30 | 数据线 USB ADB | ⏳ | 车机 USB 口默认是主机模式（读 U 盘），切到从设备模式后没有出现授权弹窗。`bridge/mac/usb_adb.sh` 把「切模式 + 预授权电脑公钥 + 起 adbd」合成一步，待验证 |
| 31 | Android 11 自带的无线调试（配对码） | ❌ | 配对码只广播给持有系统签名权限的应用，全车只有 shell 包有，收不到 |
| 32 | 开机自动的无线 ADB（持久化 `persist.adb.tcp.port`） | ❌ | 该属性只有 adbd/init 能设，需要 root |
| 33 | 蓝牙给车机传文件 | ❌ | 车机不支持接收 |
| 34 | 替换原厂桌面 | ⏳ | 可行性已确认：装一个带 HOME 的桌面并设为默认；Home 键写死拉原厂桌面，需再停用它。未在真车执行 |

### 4.4 第四轮（2026-12-03）：小白友好化 🔰

| # | 方法 | 结果 | 说明 |
|---|---|---|---|
| 35 | **防秒删**：发车机管家自己的调试广播 `com.desaysv.vehicle_monitor.debug`（`debug=false`） | ⏳ | 反编译 `MasterServices`：这个广播把卸载开关 `f1376b` 置 false，`checkInvalidApp` 就不再卸载。仅内存生效，助手每次打开 / 每次装新应用重发。待真车验证 |
| 36 | 守护脚本 v4：防火墙「探测 + 开关切换」 | ⏳ | 发现旧版「每 30 秒 `setprop … 1`」其实是空操作——init 只在属性值变化时触发 `firewall_clear`。v4 先设 `0` 再设 `1`，每 30 秒 `curl` 探测外网，不通就再切；状态发布到 `debug.avalon.*` 属性供助手显示。模拟器上冒烟通过，待真车验证 |
| 37 | 清单里 `TriggerReceiver` 的 intent-filter 拆分 | ✅ | U 盘挂载带 `scheme=file`，和开机/重装/指令放在同一个 filter 里时，不带 data 的广播全部匹配不到（助手发「修复网络」没反应的根本原因）。拆成两个 filter 后模拟器复验通过 |
| 38 | 长按菜单 450ms 防误触 | ✅ | 菜单在手指还按着时弹出，抬手那一下会点中菜单项；弹出后 450ms 内忽略点击 |
| 39 | 助手界面图标化 | ✅ | 应用宫格（第三方在前、车机自带在后）、工具页、日志页、顶部状态胶囊；全部图标是手写矢量图，启动图标是小汽车 + 星星。在 Android 11 车机模拟器（1920×720@160dpi）上逐页截图核对 |

### 4.5 🙋 车主自己试过的

| 方法 | 结果 | 说明 |
|---|---|---|
| U 盘里放 APK 让车机识别 | ❌ | 车机只索引音乐和视频，看不到 APK |
| 蓝牙传 APK | ❌ | 不知道怎么发，车机也没有接收入口 |
| 按另一位车主的截图操作（U 盘安装工具） | ❌ | 工具是付费的，拿不到安装包；截图里的「壁纸引擎」只是工具扫描目录时的误判，不是破解手段 |
| 在车机管家「磁盘存储」页给应用授权 | ❌ | 该页面只列白名单里的应用 |

### 4.6 🚫 不建议再投入的方向

- **root（uid 0）**：平台签名、OTA 证书、AVB 三把密钥都是厂商自己的，不是公开测试密钥；已知的 root 脚本注入点被 SELinux 堵住。剩下内核提权一条路，投入大。
- **任何「覆盖预装应用」的想法**：没有厂商私钥做不到。
- **WebView 漏洞链**：技术上很有意思，但渲染进程的沙箱策略让它与安装应用无关。

---

## 📦 5. 仓库内容

| 目录 | 内容 |
|---|---|
| `gateway/` | 📡 车机网关（Go）：DNS 劫持、HTTPS 拦截、伪造 SOTA「检查更新」响应。在网关手机上以 root 运行。见 [`gateway/README.md`](gateway/README.md) |
| `helper/` | 🤖 车机端助手（`com.autoai.appstore`）与守护服务（`com.avalon.puller`）的源码，无 Gradle，一条脚本构建；SOTA 通道的载荷。见 [`helper/README.md`](helper/README.md) |
| `bridge/` | 🔗 命令桥：手机侧 CGI 脚本、车机侧守护脚本、电脑侧远程命令/推文件/拉文件脚本。见 [`bridge/README.md`](bridge/README.md) |
| `docs/` | 📸 助手界面截图、仓库横幅（`banner.png` / `social-preview.png`，源文件 `banner.html` / `social.html`） |
| `README.md` | 本文件 |

**不包含**：任何 CA 私钥、签名密钥库、固件、解密密钥、车机系统文件、第三方应用安装包。

---

## 🧭 6. 复现步骤

详细的参数和命令见各目录的 README。整体顺序：

1. 📱 **准备网关手机**：已 root，开启热点；编译并部署 `gateway/`，放入要安装的 APK（`helper/` 构建产物），准备一份车机信任库认可的中间 CA 材料（见 `gateway/README.md`，**本仓库不提供**）。
2. 🚗 **车机连热点**，打开车机管家 → 检查更新 → 「功能介绍」出现【更新】→ 点击。等几秒，助手即已静默安装。
3. 🎙️ **语音说「打开应用商店」**，助手界面出现。右上角应显示 `● 防秒删 开`。
4. 🧰 点「工具」→「工程模式」→ 菜单里进「以太网检测」→ 输入 `id` 回车，应显示 `uid=1000(system)`。
5. 🔗 输入 `sh /sdcard/c2/daemon.sh` 回车（守护脚本，随守护服务部署；首次需手动，之后无障碍服务自动做）。再在手机上启动 `bridge/phone/start.sh`，之后用 `bridge/mac/carcmd.sh "<命令>"` 远程操作。
6. 📶 守护进程启动后会立刻关闭防火墙；助手顶部的「守护」胶囊变成绿色即表示成功。以后装应用只需：打开助手 → 沙发管家 → 装。

---

## 🧷 7. 已知限制

- **HTTPS 拦截需要车机信任的 CA**。这是整条路径里唯一无法从公开渠道合法获得的东西；没有它，SOTA 通道不可用。
- 「防秒删」在车机管家进程重启后失效，重新打开助手即可；真正的保险是自动白名单。
- 防火墙在每次冷启动后恢复；守护进程启动时和每 30 秒探测后都会重新关闭。冷启动后由无障碍服务自动拉起守护（心跳停 60 秒即动手、每 20 秒检查一次），这段时间里第三方应用没网。
- 助手被重新安装（同包名升级）后，守护进程会中断，等无障碍服务自动恢复（通常 1 分钟左右）。
- 无线 ADB 尚未打通（见方法 30–32）。
- 第 4.4 节的方法 35、36 已在代码层面确认并在 Android 11 模拟器上验证，尚未在真车上复验。

---

## 🔒 8. 不在本仓库范围内的后续工作

同一台车机上还完成了固件解密、车机隐藏入口盘点、MCU 固件校验链分析、以及在模拟器里运行车机应用层等工作。这些内容涉及固件和密钥，不在这里记录。

---

## 🙏 9. 参考

- 社区工具「阿巴阿巴辅助」（`com.carprobe.diag`，同平台）：U 盘 + 工程模式安装，其截图给了我们「工程模式控制台可作为 uid 1000 命令终端」的线索。
- AppStoreScan（DSV 商店协议复刻）：对本车不适用，但商店协议分析有参考价值。
- 平台基本信息来自车机系统文件与升级应用的离线分析。

## 📦 安装包

编译好的安装包放在本仓库的 **Releases**：`AvalonHeadunit-v25.11-apks.7z`（7-Zip，AES-256 加密，连文件名也加密）。密码请向作者 **metty** 索取；解压后是 `AvalonHelper25.apk`（车机助手）和 `AvalonPuller11.apk`（守护服务），先装助手再装守护服务。APK 里的代码已经过混淆处理（R8），反编译无法直接还原源码。

## 📄 许可证

**暂未开源。** 源码不对外发布，对外提供的只有 Releases 里的混淆版安装包。将来如果公开源码，将采用 MIT 许可证（文本见 `LICENSE`，届时生效）。

## 🎨 横幅与徽章

- 顶部的横幅和 GitHub 社交预览图在 `docs/`，改完 `banner.html` / `social.html` / `banner.css` 后用 Chrome 无头模式重新生成（2 倍分辨率）：
  ```bash
  cd docs
  CH="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
  "$CH" --headless=new --no-sandbox --disable-gpu --hide-scrollbars --force-device-scale-factor=2 --window-size=1280,400 --screenshot=banner.png file://$PWD/banner.html
  "$CH" --headless=new --no-sandbox --disable-gpu --hide-scrollbars --force-device-scale-factor=2 --window-size=1280,640 --screenshot=social-preview.png file://$PWD/social.html
  ```
- 社交预览图要在 GitHub 上传才生效：仓库 **Settings → General → Social preview → Upload an image**，选 `docs/social-preview.png`。
