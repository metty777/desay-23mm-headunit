# bridge — 命令桥

装好助手之后，用它把车机变成一台可以从电脑远程下命令的设备：

```
电脑（Mac/Linux）
  mac/carcmd.sh "<命令>" ──HTTP──► 网关手机 :8090（busybox httpd + CGI 队列）
                                      ▲ 轮询取命令 / 回传输出
                                 车机上的守护服务（BridgeService，普通应用）
                                      │ 写 /sdcard/c2/cmd2，读 /sdcard/c2d/out
                                 uid 1000 守护循环（daemon.sh，在工程模式控制台里启动）
                                      │ 执行命令
                                   车机系统（uid 1000 = system）
```

车机的 SELinux 不允许普通应用执行 `pm`/`cmd`，但允许 **uid 1000** 执行 `cmd` 工具；守护循环就是在工程模式控制台里起的一个 uid 1000 的 shell，它盯着 `/sdcard/c2/cmd2`，内容一变就执行。

## 文件

| 文件 | 运行位置 | 作用 |
|---|---|---|
| `daemon.sh` / `daemon_body.sh` | 车机（由守护服务写入 `/sdcard/c2/daemon.sh` 与 `/sdcard/c2/daemon_body.sh`，或经命令桥放到 `/data_fota/c2/`） | uid 1000 守护循环 v5.1：2 秒轮询、命令输出经管道落盘、心跳、防火墙"探测 + 开关切换"每 30 秒一次、`netfix` 标记即时修复、状态发布到 `debug.avalon.*` 属性、按身份自适应（uid 1000 = 全功能，普通应用身份 = 保活心跳）、防重复启动。入口脚本是 `daemon.sh`，循环体在 `daemon_body.sh`；与 `helper/java/com/avalon/helper/BridgeService.java` 里的 `DAEMON` 字符串同源（`helper/extract_daemon.py` 抽取） |
| `phone/start.sh` | 网关手机（root） | 启动 busybox httpd :8090，建好目录 |
| `phone/cgi-bin/*` | 网关手机 | `cmd`（车机取命令）、`out`（车机回传输出）、`push`（电脑下发命令）、`log`（电脑读输出）、`clear`、`queue`、`upload`/`key`/`inlist`（文件上传通道） |
| `mac/carcmd.sh` | 电脑 | 远程执行一条命令并打印输出（默认 60 秒超时） |
| `mac/carpush.sh` / `mac/carpull.sh` | 电脑 | 推 / 拉文件（小文件走 base64，经命令通道） |
| `mac/next_session.sh <step>` | 电脑 | 上车后的分步脚本：`hb`（心跳）`appops`（给沙发管家授权）`helper`（装助手）`puller`（装守护服务）`stop`（停守护）`usb`（切 USB 模式）… |
| `mac/usb_adb.sh` | 电脑 | 尝试开启 USB ADB（切模式 + 预授权电脑公钥 + 起 adbd）；**待验证** |
| `mac/wadb.sh` | 电脑 | **无线 ADB（不插线）**：走 Android 11 自带的「无线调试」TLS 通道。`status` 看状态；`on` 起 adbd + 信任当前热点 + 开无线调试（不弹窗）；`pair [密码]` 用自定密码开配对服务；`connect` / `relay P [Q]` 连接（Mac 不在热点上时经网关手机 USB 中继）；`keep` 钥匙永不过期；`off` 关。原理见根 README 方法 40；**待真车验证** |
| `mac/tcpfwd/` | 网关手机 | `wadb.sh relay` 用的 TCP 转发器（Go 源码，脚本会自动交叉编译成 `tcpfwd_arm64` 推到手机） |

`phone/` 下的脚本是 2026-12-03 从网关手机上取回的实际运行版本（之前仓库里的是按协议重写的），只补了注释和两处小改进：`push` 先写 `.tmp` 再改名、`clear` 同时清空队列（避免残留的旧命令被车机逐条执行）。2026-12-03 在网关手机（Android 16，root）上做过完整往返验证：Mac → 手机 httpd → 守护服务 → 守护脚本 v4 → 输出回传，单程 2~3 秒。

## 启动顺序

1. 车机上：工程模式 →「以太网检测」→ `sh /sdcard/c2/daemon.sh`（每次冷启动后做一次；之后守护服务开机时会**静默**拉起一个保活心跳，不弹任何页面，但防火墙自愈和全功能仍然需要这一步）。
   启动后它会：立刻关一次防火墙（`setprop vendor.sviptables.clear 0` 再 `1`）、发布心跳到系统属性 `debug.avalon.hb`（助手界面顶部「守护运行中」读的就是它）。
2. 手机上：`sh /data/local/tmp/bridge/start.sh`。
3. 电脑上（把脚本里的手机地址 `10.173.95.223` 改成你的）：
   ```bash
   bridge/mac/carcmd.sh 'id; getprop ro.build.fingerprint'      # 应看到 uid=1000(system)
   ```

## 使用示例

```bash
carcmd.sh 'cmd appops set com.shafa.markethd REQUEST_INSTALL_PACKAGES allow'   # 给沙发管家开“允许安装未知应用”
carcmd.sh 'cmd package grant com.avalon.puller android.permission.WRITE_SECURE_SETTINGS'
carcmd.sh 'cmd package list packages -3'                                        # 列出第三方应用
# 会话流式安装（守护进程里 pm 不可用，cmd 可以）
carcmd.sh 'SID=$(cmd package install-create -r | tr -dc 0-9); cat /data_fota/c2/x.apk | cmd package install-write -S <字节数> $SID base.apk -; cmd package install-commit $SID'
carpull.sh /data_fota/ota_log/x.zip out.zip       # 拉文件（≤1.5MB）
```

## 踩过的坑

- **`cmd` 工具报 `Failed transaction (2147483646)`**：守护循环把输出重定向到 `/sdcard` 上的文件（FUSE），而 `cmd` 会把标准输入/输出交给 system_server，这台车的 SELinux 不允许 system_server 接收 FUSE 文件描述符。`carcmd.sh` 会自动把命令包成 `{ …; } 2>&1 | cat`，让它看到管道。
- **输出滞后一条**：旧版守护服务（≤ v8）会被残留的完成标记干扰，读到上一条命令的输出；v9 起已修。`CARCMD_LAG=1` 是旧版的绕法。
- **完成标记的时序**：命令进程退出、输出落盘之后才能打完成标记，否则会读到半截输出。杀掉守护循环自己的命令（`next_session.sh stop/swap`）用 `CARCMD_RAW=1` 并自行收尾。
- **重复的守护循环**：车机上曾经同时跑着两个循环，每条命令被执行两次、输出错位。`daemon.sh` 用 pid 文件 + `/proc/<pid>/cmdline` 防重复；`next_session.sh swap` 会先清掉旧的。
- **`pkill -f` 自杀**：在 adb shell 里 `pkill -f daemon.sh` 会匹配到自己的命令行，用 `[d]aemon` 这类写法或按 pid 杀。
- **大文件**：几十 KB 的 base64 塞进命令在车机的 shell 里要跑一分多钟，大文件走手机的 HTTP 静态目录（`carcmd.sh 'curl -o … http://<手机>:8090/pk/x.apk'`）。
- **手机地址**：手机在热点上的地址变了，要同时改 `carcmd.sh` 和助手里的 `BridgeService`（或写 `/sdcard/c2/base.txt`）。
- **防火墙"清了又回来"**：init 的 `on property:vendor.sviptables.clear=1` 只在属性值变化时触发，属性已经是 `1` 时再设一次不会重新清规则。守护脚本 v4 改成先设 `0` 再设 `1`，并且每 30 秒用 `curl` 探测一次外网，不通就再清一次；助手界面的「修复网络」则是让守护服务写 `/sdcard/c2/netfix` 标记，守护循环 2 秒内处理。
