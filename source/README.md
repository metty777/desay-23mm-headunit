# source — 源码

这里是给想自己编译或继续研究的人看的。**只想装上用的话不需要看这里**，直接用 [`../apk/`](../apk/) 里的安装包，步骤见[仓库首页](../README.md)。

| 目录 | 内容 | 详细说明 |
|---|---|---|
| `gateway/` | 📡 车机网关（Go）：在已 root 的手机上运行，做 DNS 劫持、HTTPS 拦截，并伪造车机「检查更新」的响应，让车机把我们的 APK 当成官方更新装进去 | [`gateway/README.md`](gateway/README.md) |
| `helper/` | 🤖 车机端两个应用的源码：**Avalon 车机助手**（包名 `com.autoai.appstore`）和 **Avalon 守护服务**（包名 `com.avalon.puller`）。不用 Gradle，一条脚本构建 | [`helper/README.md`](helper/README.md) |
| `bridge/` | 🔗 命令桥：手机侧 CGI 脚本、车机侧守护脚本 `daemon.sh`、电脑侧远程执行命令 / 推送 / 拉取文件的脚本 | [`bridge/README.md`](bridge/README.md) |
| `emu/` | 💻 车机应用层模拟器：控制脚本 `emu.sh` + 假车辆 HAL 源码（在电脑的 Android 11 模拟器里跑原厂桌面、工程模式等系统应用） | [`emu/README.md`](emu/README.md) |

**不包含**：任何 CA 私钥、签名密钥库、固件、解密密钥、车机系统文件、第三方应用安装包。

## 🔨 构建

```bash
# 网关（在电脑上交叉编译，产物给手机用）
cd gateway && ./build.sh

# 车机助手 + 守护服务（需要 Android SDK build-tools 34 与 JDK；签名库自己准备）
cd helper && KS_PATH=你的签名库.jks KS_PASS=口令 KS_ALIAS=别名 ./build.sh all
#   → build/AvalonHelper25.apk（助手）  build/AvalonPuller11.apk（守护服务）
```

各项参数、签名要求、输出位置见各目录的 README。

## 🧭 首次部署

第一次把助手装到车上需要网关；之后装好了守护服务，日常装应用只需在车机上操作。完整顺序：

1. 📱 准备一台已 root 的手机，开热点，部署 `gateway/`，放入 `helper/` 构建出的 APK（或 `../apk/` 里的）。
2. 🚗 车机连上热点，车机管家 → 检查更新 → 点「功能介绍」旁的【更新】。
3. 🎙️ 语音说「打开应用商店」打开助手。
4. 🔗 需要从电脑远程操作时，按 `bridge/README.md` 启动命令桥。

每一步为什么这样做、以及其它注意事项，见[复现步骤](../README.md#-6-复现步骤)。
