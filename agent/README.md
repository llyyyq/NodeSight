# NodeSight 采集端

本说明适用于同机运行中心和采集端的终端预览。`9b1d416` 只采集整机 CPU。M1a-2 开发版可选内存采集。Windows 版已通过[联合上报复验](../MEMORY.md#联合上报独立复验)。Linux 版单独打包，实机采样与凭据权限待验。

磁盘和 TCP 目前只有[离线读取与测试](../knowledge/README.md#验证入口)。`bind` 和 `run` 尚未启用这两项采集。Linux 发行包新增 JNA 运行库，磁盘能力的系统要求见 [Linux 卷容量读取](../docs/technology-selection.md#linux-卷容量读取)。

## 准备发行包和证书

按[构建说明](../center/README.md#构建与运行)使用 JDK 21 在仓库根目录构建。复制发行包时保留对应 JAR 同级的 `lib/`，各平台分别放在独立目录。

| 系统 | 构建产物 |
|---|---|
| Windows | `agent/windows/target/nodesight-agent-windows.jar` |
| Linux | `agent/linux/target/nodesight-agent-linux.jar` |

先按[启动本机中心](../center/README.md#启动本机中心)准备证书并运行中心。下面沿用示例中的密钥库、别名和端口。保留中心终端，另开一个交互式 PowerShell 7 终端，在仓库根目录执行。

```powershell
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$jar = '.\agent\windows\target\nodesight-agent-windows.jar'
$dataDir = Join-Path $HOME '.nodesight-agent'
$keys = Join-Path $HOME '.nodesight-local\center.p12'
$cert = Join-Path $HOME '.nodesight-local\center.cer'
& (Join-Path $env:JAVA_HOME 'bin\keytool.exe') -exportcert -alias nodesight -storetype PKCS12 -keystore $keys -file $cert
```

只在首次准备公开证书时执行最后一行，按提示输入密钥库密码。已有对应的 `center.cer` 时直接使用。采集端只需要有效的 X.509 服务器证书，大小不超过 32 KiB，不能是 CA 证书。证书的 SAN 必须包含 IP 地址 `127.0.0.1`。私钥和密钥库留在中心。

## 绑定一次

默认绑定只申请 CPU。开发版如需[同时上报内存](#可选的内存采集)，请在兑换绑定码之前选好对应命令。运行时上报设备和会话编号、样本序号、采集时间、整机 CPU 百分比或缺失原因。每条样本还会带回中心给出的[授权编号](../contracts/README.md#暂停与恢复)，以区分暂停前后的采样区间。中心按接收时间保留最近 24 小时的指标。

1. 在中心终端输入 `issue 开发机`。一次性绑定码的有效期为 10 分钟。
2. 在采集端终端执行下方命令。地址严格使用 `https://127.0.0.1:端口`，末尾不加斜杠。若中心以端口 `0` 启动，改填启动时显示的实际端口。
3. 确认目标、上报字段、频率和保留期后输入大写 `YES`。在无回显提示中只输入中心返回的 `code` 值。请勿使用管道、命令行参数或录屏传递绑定码。
4. 看到“绑定已保存。”后，到中心输入 `list` 核对设备。输入其他确认文字会取消绑定，退出码为 0 也可能表示取消。

```powershell
& $java -jar $jar bind $dataDir https://127.0.0.1:8443 $cert
```

### 可选的内存采集

默认和既有的 CPU 绑定均保持原范围。首次绑定且希望同时采集整机物理内存时，先使用配套的新版中心，将上面的绑定命令换成下面这条。两种绑定命令只需选择一种。

```powershell
& $java -jar $jar bind $dataDir https://127.0.0.1:8443 $cert --memory
```

确认提示包含内存总量和可用量（字节）后再输入 `YES`。中心从同一次读取计算使用率。缺少可用量时，中心只展示总量和缺失原因。每次连接都核对[上报范围](../contracts/README.md#绑定和版本配合)。若旧中心已接受绑定但不支持内存，先升级中心，再用原目录执行 `run`。

已绑定 CPU 的设备若要扩展上报范围，须重新授权。撤销会永久作废原凭据，请先核对设备编号。用新码和新的私有目录重新绑定，后续 `run` 指向新目录。新设备编号与旧编号分开查询历史。

## 启动与停止

绑定成功后单独执行 `run`。后续启动复用同一数据目录，只需执行这一条。按 Ctrl+C 停止采集，绑定仍然保留。

```powershell
& $java -jar $jar run $dataDir
```

Linux 上用同机中心的公开证书，按相同步骤在交互式终端分别执行这两条命令。示例假设 JDK 21 的 `java` 已在 PATH 中。

```sh
java -jar agent/linux/target/nodesight-agent-linux.jar bind "$HOME/.nodesight-agent" https://127.0.0.1:8443 "$HOME/.nodesight-local/center.cer"
java -jar agent/linux/target/nodesight-agent-linux.jar run "$HOME/.nodesight-agent"
```

采集端先发送心跳。中心确认 `ACTIVE` 后，采集端读取基准，经过完整的 5 秒区间才有第一个 CPU 百分比。心跳每 10 秒一次。暂停时保留心跳，确认恢复后重新建立基准，再采满 5 秒。中心执行恢复到采集端确认之间可能还有通信等待。断线期间不补传。详见[采样与重连](../contracts/README.md#采样与重连)。可在中心使用 `list` 和 `history` [查看 CPU 指标](../center/README.md#查看-cpu-指标)。

CPU 和已授权的内存共用一条采样线程。常规读取用时达到 1,500 毫秒，或到期检查时结果尚未发布，采集端对这条线程上已启用的项目报告 `UNAVAILABLE`。按时完成且已发布的结果仍保留原采样时间和数值。

系统读取持续阻塞时，设备可以保持心跳在线，指标会逐渐过期。采集端不会另启线程追赶进度。读取恢复后重新建立基准，再经过完整的 5 秒区间才有新的 CPU 数值。详见[采样与心跳隔离](../docs/architecture.md#采样与心跳隔离)。

## 绑定失败或重连停止

- 数据目录选在仓库外、仅当前用户可访问且支持硬链接的位置。`binding.json` 包含设备凭据，Windows 只给当前用户授权，Linux 要求权限为 `0600`。不要分享、打印或提交该文件。已有绑定不会被覆盖。
- 若中心已接收绑定但本机保存失败，先用 `list` 核对新增的设备编号，再用 [`revoke <deviceId>`](../center/README.md#本机管理命令) 撤销遗留绑定。修复目录权限或文件系统问题后，用新码重新绑定。
- 遇到 HTTP 401 或 WSS 关闭码 1008 时，采集端停止重连。先核查设备授权、是否已有其他进程接管同一设备，以及两端版本。临时服务错误 1011 允许自动重连。更换中心证书时，核对新证书来源，撤销旧绑定后用新的私有目录重新绑定。
- 升级到[指标 v2](../contracts/README.md#兼容性检查)时，先停止旧采集端，再更新中心和采集端，最后用原数据目录执行 `run`。绑定地址和凭据格式不变。

## Windows 终端手测

使用专门的测试绑定，保留两个终端。采集端运行 `run` 后，以下命令都输入到中心进程。将 `<deviceId>` 替换为 `list` 显示的测试设备编号。每输入一次 `list` 或 `history`，中心会打印一次查询结果。

| 步骤 | 操作 | 预期结果 |
|---|---|---|
| 1 | 输入 `list`，等首个采样区间结束再查一次。 | 先看到 `ONLINE`，正常采集后出现 `FRESH` 和 CPU 百分比。初始无值显示 `-`。 |
| 2 | 输入 `pause <deviceId>`，约 1 秒后输入 `resume <deviceId>`，立即查 `list`。 | 旧值保持 `STALE`。采集端收到恢复确认并重新采满 5 秒后，才会有新的有效值。 |
| 3 | 重复查询 `list`，等 `metricStatus=FRESH` 后再输入 `history <deviceId> 15`。 | 暂停前后的 `sessionId` 相同，序号递增，恢复后的首点标为 `gap=true`。 |
| 4 | 再暂停约 20 秒，间隔至少 10 秒查询两次 `list` 和 `history <deviceId> 15`，随后恢复。 | 暂停时 `state=PAUSED`，`lastHeartbeatAt` 仍会更新，历史没有新增点。恢复后等到新点再继续。 |
| 5 | 在中心输入 `quit`，保持采集端运行。用原目录、证书和端口[重启中心](../center/README.md#启动本机中心)，重新查看状态与历史。 | 采集端自动重连。旧历史仍在，新会话从序号 1 开始，断线期间没有补传。 |
| 6 | 确认是测试设备后输入 `revoke <deviceId>`。 | 此操作永久作废该凭据。当前采集进程停止重连并退出，退出码为 1。再次接入需要新绑定。 |

## Windows 发行包联调

该测试会启动临时中心与 Windows 采集端，使用回环 TLS 和临时凭据，读取本机整机 CPU。需要 JDK 21 的 `java`、`keytool`，以及支持 ACL 和硬链接的本机临时目录。从仓库根目录在 PowerShell 7 中执行。若已对同一提交完成全量 `clean verify`，只执行第二条即可。

```powershell
.\mvnw.cmd -B -ntp -pl center,agent/core,agent/windows -am package "-DskipTests"
.\mvnw.cmd -B -ntp -pl agent/core "-Dtest=PackagedCpuTest" "-Dnodesight.packagedCpu=true" test
```

[发行包测试](core/src/test/java/io/github/llyyyq/nodesight/agent/core/PackagedCpuTest.java)默认跳过，需确认启用后实际执行。测试用受控输入完成 HTTPS 绑定，再由 Windows JAR 执行 `run`。短暂停用例核对恢复后的完整采样区间。首次心跳故障用例使用临时数据库和中心发行包的 SQLite 驱动，验证解除故障后原进程能自行恢复。真实终端的确认和无回显输入仍需按[绑定步骤](#绑定一次)单独核对。

### 联合上报验证

在同一版本的中心和 Windows 采集端完成打包后，另行启用以下用例。它会读取本机 CPU 和物理内存，并在临时回环中心核对 `list`、`history`、暂停恢复与撤销。两个开关都要启用，并确认报告中 `jointMemoryLifecycle` 实际执行且没有跳过。 恢复后先查同一设备处于 `ACTIVE`、`ONLINE` 且两项旧值均为 `STALE`。同会话首个新增样本的采集时间距发出恢复命令至少 5 秒，`gap` 与 `memoryGap` 均为 `true`，随后两项均为 `FRESH`。

```powershell
.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=PackagedCpuTest#jointMemoryLifecycle" "-Dnodesight.packagedCpu=true" "-Dnodesight.packagedMemory=true" test
```
