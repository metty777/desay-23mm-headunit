<div align="center">

<img src="docs/banner.png" alt="desay-23mm-headunit —— 丰田 8155 车机装 App 自由指南" width="100%">

**不 root、不换系统，让丰田 8155 车机装上任意 App**  
✍️ made by metty

[![platform](https://img.shields.io/badge/platform-Android%2011%20%C2%B7%20DSV%2023MM-3B82F6?style=flat-square)](docs/研究记录.md#-1-为什么这台车这么难装第三方应用)
[![car](https://img.shields.io/badge/car-Toyota%20Avalon%202024%20%C2%B7%20SA8155P-EF4444?style=flat-square)](docs/研究记录.md#-2-最终可行的路径)
[![helper](https://img.shields.io/badge/helper-v25%20%C2%B7%20guard%20v11-F97316?style=flat-square)](apk/)
[![attempts](https://img.shields.io/badge/attempts-39%20documented-22C55E?style=flat-square)](docs/研究记录.md#-4-尝试记录)
[![root](https://img.shields.io/badge/root-not%20required-8B98A5?style=flat-square)](docs/研究记录.md#-46--不建议再投入的方向)

</div>

> 🎯 适用：丰田中国 8155 车机（德赛西威 **23MM** 平台，Android 11），在 2024 款亚洲龙上实测；同平台的凯美瑞等车型机制相同。
> 📦 这个仓库分三块：**[`apk/`](apk/) 是直接能用的安装包**，[`source/`](source/) 是源码，[`docs/研究记录.md`](docs/研究记录.md) 讲的是这一切是怎么研究出来的。

| 📱 应用 | 🧰 工具 | 📋 长按菜单 |
|---|---|---|
| ![应用](docs/screenshot_apps.png) | ![工具](docs/screenshot_tools.png) | ![长按菜单](docs/screenshot_menu.png) |

---

## 📥 1. 下载

| 文件 | 是什么 | 安装顺序 |
|---|---|---|
| [`apk/AvalonHelper25.apk`](apk/AvalonHelper25.apk) | 🤖 **Avalon 车机助手** —— 装应用、管应用、修网络，全在这个界面里 | 先装 |
| [`apk/AvalonPuller11.apk`](apk/AvalonPuller11.apk) | 🛡️ **Avalon 守护服务** —— 后台组件：新装应用自动进白名单、自动拉起守护进程、自动关防火墙 | 后装 |

在 GitHub 上点开文件名后，选 **Download raw file** 保存。也可以把整个仓库下载为 ZIP（绿色 **Code** 按钮 → Download ZIP），安装包在 `apk/` 目录里。校验值见 [`apk/SHA256SUMS.txt`](apk/SHA256SUMS.txt)。

---

## 🚀 2. 安装

### 车上已经有「Avalon 车机助手」（升级到本版本）

两个安装包与旧版本签名一致，可以直接覆盖安装。把 APK 弄到车上有两种办法：

- 🛒 **用应用商店的「手机推送 / 远程安装」**：车机连上手机热点 → 打开车机上的当贝市场或沙发管家 → 找到手机推送功能 → 用手机浏览器上传这两个 APK → 在车机上点安装。
- 💻 **用命令桥**：电脑、手机、车机按 [`source/bridge/README.md`](source/bridge/README.md) 连好后，运行 `source/bridge/mac/next_session.sh helper`，再运行 `next_session.sh puller`。

### 车上还没有（第一次安装）

车机本身没有任何安装入口，第一次需要借助手机热点和网关，让车机把它当成一次「官方更新」装进来。步骤不长，但要准备一部已 root 的手机：

1. 📱 按网关手机的要求准备手机并部署网关：见 [`source/README.md`](source/README.md#-首次部署)。
2. 🚗 车机连上手机热点，打开车机管家 → 检查更新 → 「功能介绍」旁出现【更新】→ 点击。几秒后助手就装好了。
3. 🎙️ 语音说「打开应用商店」，助手界面出现。

完整过程和每一步的原因见 [`docs/研究记录.md`](docs/研究记录.md#-6-复现步骤)。

---

## ✅ 3. 日常使用（三步）

1. 🎙️ 语音说「打开应用商店」打开助手。看一眼右上角：`● 防秒删 开`（绿色）就好。
2. 🛒 点「沙发管家」或你装的其他应用商店 → 下载安装你想要的应用。**不用再查包名，不用先加白名单。**
3. 🔄 装完回到助手，「应用」页里就有它了。新应用会在装好的一瞬间自动进入白名单。

顶部三个状态灯的含义：

| 状态灯 | 含义 | 变红了怎么办 |
|---|---|---|
| `● 网络` | 每 15 秒探测一次外网 | 点它 → 立即「修复网络」，2 秒内生效 |
| `● 守护` | 守护进程的心跳 | 「未运行」→ 通常 1 分钟内会自动恢复；等不到再手动：助手「工具」→「工程模式」→「以太网检测」→ 输入 `sh /sdcard/c2/daemon.sh` |
| `● 防秒删` | 车机管家的卸载开关 | 点一下打开；每次打开助手也会自动打开 |

---

## 🧰 4. 目录说明

| 目录 | 放的是什么 | 给谁看 |
|---|---|---|
| [`apk/`](apk/) | 📦 两个安装包 + 安装说明 + 校验值 | 所有人 |
| [`source/`](source/) | 🧑‍💻 源码：网关（Go）、助手与守护服务（Java）、命令桥脚本 | 想自己编译或继续研究的人 |
| [`docs/研究记录.md`](docs/研究记录.md) | 📖 原理、里程碑、39 种尝试的成与败、复现步骤、已知限制 | 想知道「为什么能这样」的人 |
| [`docs/`](docs/) | 📸 截图与横幅 | — |

---

## ⚠️ 5. 需要知道的限制

- 冷启动（长时间停放后）车机的防火墙会恢复，守护服务会在约 1 分钟内自动把它关掉；这段时间里第三方应用没网。
- 「防秒删」在车机管家进程重启后失效，重新打开助手即可。
- 不要在驾驶时操作；工程模式里有烧机、刷底层固件、恢复出厂等危险项，不要碰。

完整的限制列表见 [`docs/研究记录.md`](docs/研究记录.md#-7-已知限制)。

---

✍️ **made by metty**
