# NodeSight Center

中心提供版本自检和本机设备接入服务。运行 `--version` 打印版本后退出。运行 `serve` 在一个 TLS 端口上处理 HTTPS 绑定、WSS 心跳和[主机指标](#主机指标展示)。所有者通过启动进程的本机终端管理设备、查询当前值和历史，使用 `health` [查看中心健康](#查看中心健康)。

## 构建与运行

以下命令均从仓库根目录执行。推荐 JDK 21，编译目标为 Java 21。首次运行 [Maven Wrapper](../.mvn/wrapper/maven-wrapper.properties) 时需要从 Maven Central 下载并校验 Maven 3.9.11，随后获取构建插件、运行库和测试依赖。本机无需另装 Maven 或 Node.js 来构建 Java 模块。

### Windows

使用 PowerShell 7。下方的运行命令通过 `JAVA_HOME` 查找 Java。若该变量未设置或指向旧版 JDK，先在当前终端执行 `$env:JAVA_HOME = Read-Host '请输入 JDK 21 根目录'`，输入含有 `bin\javac.exe` 的目录。此设置在关闭终端后失效。

```powershell
.\mvnw.cmd --version
.\mvnw.cmd clean verify
& (Join-Path $env:JAVA_HOME 'bin\java.exe') -jar .\center\target\nodesight-center.jar --version
```

### Linux 与 macOS

将 `JAVA_HOME` 指向 JDK 21。首次下载需要 `unzip`，还需 `sha256sum` 或 `shasum` 进行校验。缺少 `unzip` 时 Wrapper 会改为下载 tar.gz，导致校验值与锁定的 ZIP 发行包不符。安装 `unzip` 后重试，保留校验配置。

```sh
./mvnw --version
./mvnw clean verify
"$JAVA_HOME/bin/java" -jar center/target/nodesight-center.jar --version
```

第一条命令应显示 Maven 3.9.11 和 Java 21 或更高版本。构建通过后，最后一条应打印 `NodeSight Center` 和[父工程](../pom.xml)中的版本，退出码为 0。直接从 IDE 运行类时没有 JAR 清单，显示 `dev`。去掉最后一条命令的 `--version` 会打印用法并以 0 退出。将它换成 `--unknown` 会向标准错误输出用法，退出码为 2。运行后立即在 PowerShell 中查看 `$LASTEXITCODE`，在 Linux 或 macOS 终端中用 `echo $?`。

## 启动本机中心

打包后保留 `center/target/nodesight-center.jar` 和它同级的 `lib/` 目录。以下示例在 Windows 的交互式 PowerShell 7 中运行。选用仅你可访问的本机目录，避免把数据库、私钥和控制台输出放进仓库或共享日志。

首次试用时可用 JDK 的 `keytool` 创建一份临时测试证书。按提示设置密钥库密码。已有适用的 PKCS12 文件时跳过生成步骤，改用自己的路径。

```powershell
$homeDir = Join-Path $HOME '.nodesight-local'
New-Item -ItemType Directory -Path $homeDir -Force | Out-Null
$keys = Join-Path $homeDir 'center.p12'
& (Join-Path $env:JAVA_HOME 'bin\keytool.exe') -genkeypair -alias nodesight -keyalg EC -groupname secp256r1 -validity 30 -storetype PKCS12 -keystore $keys -dname 'CN=localhost' -ext 'SAN=IP:127.0.0.1,DNS:localhost'
```

每次启动时运行以下命令。如果重开终端，先重新设置 `$homeDir` 和 `$keys`。

```powershell
& (Join-Path $env:JAVA_HOME 'bin\java.exe') -jar .\center\target\nodesight-center.jar serve $homeDir $keys 8443
```

- 在终端提示时输入密码。无交互终端时，可由启动方通过进程环境变量 `NODESIGHT_TLS_PASSWORD` 提供。不要在命令行里写密码。控制好该进程的标准输入与输出，能写入标准输入的程序也能执行管理命令。
- 看到 `https://127.0.0.1:8443` 即表示服务就绪。省略端口时使用 8443，填 `0` 自动选空闲端口。当前运行错误以 1 退出，参数错误以 2 退出。数据目录内的 `nodesight.db` 保存设备和授权，每个目录只允许一个中心运行。保留 `nodesight.lock`，文件存在本身不代表进程仍在运行。
- 这是[设备接口](../contracts/README.md#设备接入-v1)，目前没有网页。另开终端，按[采集端说明](../agent/README.md)导出公开证书、绑定并启动采集端。自建客户端须单独信任对应的公开证书并校验主机名。不要分发私钥、全局信任测试证书或跳过验证。下方自动化联调会自己生成测试证书并启动服务，无需手工启动。

### 本机管理命令

在中心进程中输入 `help` 查看用法。可先试 `issue 开发机`，再用返回的 `id` 取消这次签发。只有客户端用 `code` 成功兑换后，设备才出现在 `list` 中。 别名用字母、汉字或数字开头，可包含空格、点、下划线、短横线和括号。避免使用外观像绑定码或凭证的字符串。

| 命令 | 结果 |
|---|---|
| `issue <别名>` | 返回绑定编号、一次性绑定码和到期时间。只向目标设备提供绑定码，10 分钟内有效。 |
| `cancel <绑定编号>` | 取消未使用的绑定码。这里使用 `id`，不要粘贴 `code`。 |
| `list` | 按 `deviceId` 区分同名设备，查看平台、能力、首次接入时间、权限、最后心跳及 [CPU 状态](#查看-cpu-指标)。 |
| `history <deviceId> [minutes]` | 按中心接收时间顺序列出指定设备的样本。默认最近 15 分钟，允许 1–1440 分钟。 |
| `health` | 查看中心连接数、处理积压、延迟和 JVM 状态。无需设备编号。 |
| `rename <deviceId> <新别名>` | 修改绑定后的显示名称。 |
| `pause <deviceId>`、`resume <deviceId>` | 暂停或恢复。暂停期间仍可收到心跳，查看时先看权限 `state`。 |
| `revoke <deviceId>` | 关闭连接，清除心跳恢复记录，永久作废旧凭证。重新接入须签发新码。 |
| `quit` | 正常停机。输入流结束也会停机。 |

### 查看中心健康

在运行中心的终端输入 `health`。命令返回一行以空格分隔的 `key=value`。状态正在变化时，各组数据的读取时刻可能略有差异。遇到多台设备同时显示过期，可以按以下顺序排查。

1. **先看连接和心跳。** `activeConnections` 包含已暂停和刚连接的设备。`onlineDevices` 只统计允许采集且心跳在线的设备。中心重启时查看 `recoveringDevices`，再用 `list` 核对哪些设备还在等待确认。
2. **再看最近提交。** `lastMetricCommittedAt` 是中心本次启动以来最近一次写入新样本的 UTC 时间。刚重启时即便 `history` 能查到旧点，这里也会显示 `UNKNOWN`。重复上报不会更新时间。
3. **检查积压和延迟。** `dataMayBeDelayed=true` 时查看 `delayReasons`，再对照 `pendingMetrics`、`pendingControl` 及丢弃和错误计数。`false` 只表示已读到的项目没有命中阈值。例如 `pendingMetrics=UNKNOWN` 时，即使显示 `dataMayBeDelayed=false delayReasons=-`，也不能排除指标队列积压。延迟提示不改变设备的心跳状态。
4. **核对统计范围。** `latency1mCount=0` 时，最近一分钟没有可统计的处理耗时。`latency1mTruncated=true` 时只统计最近 1,024 条。延迟不含回执传输、终端查询或页面绘制。堆和垃圾回收数据来自中心 JVM。诊断任务模块接入前，`activeTasks=UNKNOWN`。

完整字段、延迟起止和各原因的触发条件见[中心健康快照](../docs/architecture.md#中心健康快照)。

#### 单设备重启示例

一台已绑定的 CPU 设备在中心停机前有心跳和历史样本。中心用原库重启后，采集端在 30 秒确认期内用原绑定重新启动。下表是这次终端实测的三个时刻。

| 观察时刻 | `activeConnections` | `onlineDevices` | `recoveringDevices` | `lastMetricCommittedAt` |
|---|---:|---:|---:|---|
| 采集端尚未连接，旧历史可查 | 0 | 0 | 1 | `UNKNOWN` |
| 首次心跳已确认，尚无新样本 | 1 | 1 | 0 | `UNKNOWN` |
| 新样本已提交，CPU 显示 `FRESH` | 1 | 1 | 0 | 本次提交的 UTC 时间 |

多台设备共用中心时，任一设备的新样本都能更新这个时间。要确认某台设备恢复上报，请用 `list` 核对它的 `lastMetricAt` 和 `metricStatus`。

### 升级到指标 v2

先停止旧采集端，再在中心终端输入 `quit`。保留原数据目录，停机时备份。用新版中心启动后，再用配套的[采集端](../agent/README.md#启动与停止)连接。绑定地址和已有设备凭据保持不变，版本要求见[兼容性检查](../contracts/README.md#兼容性检查)。

中心启动时为缺少授权编号的历史表增加 `epoch` 列，旧点按原会话的编号 1 保留，去重键不变。旧版没有记录的暂停边界无法追溯。升级后产生的样本会保留授权编号，重启后仍可识别短暂停留下的断点。

M1a-2 增加内存总量、可用量和缺失原因三列。M1a-3b 候选在同一张表增加磁盘、网卡收发和 TCP 的九列。启动时在同一事务内补齐缺少的列。[早期 CPU 库升级验证](../MEMORY.md#早期-cpu-库直接升级)覆盖从 8 列直接升级至 21 列并再次打开。旧样本的新增指标列为空，表示当时没有上报，不能据此推断读数为零或采集失败。升级不会给原 CPU 绑定增加采集权限。

### 查看 CPU 指标

在[采集端](../agent/README.md)执行 `run` 后，在中心输入 `list`。先看 `state` 和 `heartbeatStatus`，再看 `metricStatus`。即使设备已经 `ONLINE`，建立采样基准期间也可能还没有 CPU 值。

| 输出 | 怎样理解 |
|---|---|
| `cpuPercent`、`lastMetricAt` | 当前会话最近有效的百分比和中心接收时间。`0.0` 是实际数值，`-` 表示无值。 |
| `metricStatus` | 当前会话尚无有效值为 `MISSING`。设备在线、允许采集且数值来自当前授权时，恰满 15 秒仍为 `FRESH`，超过 15 秒为 `STALE`。暂停或心跳超时后仍有旧值时显示 `STALE`。恢复采集后，暂停前的值仍为 `STALE`，直到收到新有效值。 |
| `droppedSamples` | 本次中心运行期间，该设备因[指标队列已满](../contracts/README.md#指标确认)被中心拒收的累计点数。 |

把 `list` 中的设备编号替换到 `history <deviceId> 15`。首行 `samples` 计入缺失点。每行给出会话、序号、采集与接收时间、CPU 或缺失原因。两端时差超过 10 秒时标为 `skew=true`。当前点缺失时标为 `gap=true`。查询结果中有前一点时，前一点缺失、会话或授权编号变化、接收间隔超过 10 秒也会标记缺口。短暂停同样会留下断点。缺口不补零。撤销不会清除已提交且仍在保留期内的历史。

### 查看内存指标

在 M1a-2 开发版中，先用 `list` 核对 `deviceId` 和 `capabilities`。默认绑定的 `memoryStatus=NOT_ENABLED` 表示没有启用内存。启用后，用同一个设备编号查询 `history <deviceId> 15`。

| 字段 | 读法 |
|---|---|
| `memoryTotalBytes`、`memoryAvailableBytes` | 整机物理内存总量和可用量，单位为字节。可用量为 0 时使用率是 100%。 |
| `memoryUsedPercent`、`memoryMissing` | 中心只用同一点的两项读数计算使用率。只有总量时使用率为 `-`，保留缺失原因。 |
| `lastMemoryAt`、`memoryStatus` | 最近一组完整读数的接收时间与新鲜度，独立于 CPU。没有完整读数为 `MISSING`。暂停、授权变化、心跳超时或超过 15 秒未更新时旧读数为 `STALE`。 |
| `memoryGap` | 内存使用率曲线在此处断开。只上报 CPU 时每行均为 `true`，表示没有内存数据。判断 CPU 是否断档请看 `gap`。 |

例如上一条完整读数在 5 秒前到达，这次只读到总量，`list` 仍可能显示 `memoryStatus=FRESH`，同时显示 `memoryUsedPercent=-`。前者描述上次完整读数，后者是本次采样的结果。查历史可以分别看到两条记录。

### 主机指标展示

中心按绑定范围显示 CPU、内存、磁盘、网卡和 TCP，分别为网卡接收和发送速率维护有效时间，因此共有六条序列。详见[授权与历史断点复验](../MEMORY.md#五项指标展示复审)、[五项联合复验](../MEMORY.md#五项联合复验)。Windows 手测版 `9b1d416` 仅含 CPU。

先用 `list` 找到目标设备。磁盘显示总量和当前用户可用字节数，配额和保留空间会影响可用量，因此不推算占用率。网卡按收、发两个方向分别显示字节每秒。TCP 显示整机处于 ESTABLISHED 状态的连接数。

- 先看各项状态。`NOT_ENABLED` 表示未授权，`MISSING` 表示尚无有效读数。`FRESH` 和 `STALE` 描述最近一次有效读数。最新帧省略整项时，数值与原因均显示 `-`，该项的有效时间保持不变。
- 例如，设备在线且最近一次有效接收速率距今 5 秒。若本次接收计数重置，`networkRxBytesPerSec=-` 和 `networkRxMissing=NO_INTERVAL` 可以与 `networkRxStatus=FRESH` 同时出现。同期的 `networkTxBytesPerSec=0.0` 是有效读数。
- 用 `history <deviceId> 15` 查看最近 15 分钟。上述缺失点与下一个有效点均标记 `networkRxGap=true`。若发送方向持续有值且没有其他断档条件，`networkTxGap=false`。各项时间和断点字段见[存储和展示边界](../contracts/README.md#存储和展示边界)。

## 开发与验证

- [中心构建文件](pom.xml)配置 JAR 清单和运行库复制。[命令行入口](src/main/java/io/github/llyyyq/nodesight/center/NodeSightCenter.java)负责启动和退出，[入口测试](src/test/java/io/github/llyyyq/nodesight/center/NodeSightCenterTest.java)覆盖参数、独占目录与停机。
- 从根目录运行 `.\mvnw.cmd -pl center "-Dtest=DeviceAccessIntegrationTest" test`，用临时数据库和 JDK 客户端验证[绑定、重连、暂停与撤销](src/test/java/io/github/llyyyq/nodesight/center/transport/DeviceAccessIntegrationTest.java)。Linux 和 macOS 使用 `./mvnw`。报告位于 `center/target/surefire-reports/`。

### 双设备隔离测试

在完整仓库根目录执行。自 `0b21004` 起，正常端使用 `contracts/examples/metric-v2-full.json` 构造五项样本。M1a-2 和 M1a-3a 使用 CPU 与内存联合样例。默认构建跳过 60 秒用例，单独启用后在 Surefire 报告中确认 `d06DuplicateFloodKeepsBothDevicesOnlineAndEveryNormalPointVisible` 已实际运行。

```powershell
.\mvnw.cmd -B -ntp -pl center "-Dnodesight.d06=true" "-Dtest=DeviceIsolationTest,HostRestartTest,MemoryIntegrationTest,CpuHistoryTest,HostMetricsTest" test
```

`HostRestartTest` 从 `47eb2dd` 起单独覆盖同一 JVM 内的服务重开。使用原凭据重新连接后，首拍应使设备在线，六路实时状态仍为 `MISSING`。第一个新点和第二个新点都应可查，只有第一个新点的六条曲线同时断开。核对[中心组合报告](../MEMORY.md#中心组合独立复验)时，区分整条长测耗时、负载窗口和逐点可见时间。

两台同名设备通过不同绑定连接临时回环中心。计时前双方各确认一次心跳，A 先写入一个 CPU 样本。按 [D06](../docs/requirements.md#91-m1a--设备和数据)，随后 60 秒内核对以下结果。

- A 每 500 毫秒重发一次，120 次均判重复。原点接收时间不变，历史不增，CPU 如期过期。
- B 从第 4 秒到第 59 秒每 5 秒发送一个新样本，共 12 个。逐条核对回执的会话和序号。`list` 不含样本序号，用当轮可区分的读数核对同一设备行中的 CPU、内存、磁盘、网卡接收、网卡发送和 TCP，六条序列都应为 `FRESH`。`history` 按会话和序号查同一行，连续样本不应出现断点。
- 两端在窗口内各再确认 6 次心跳，保持在线。检查正常端零丢点、两端零丢弃和中心健康统计。24 小时过期边界另用可控时钟验证。

`visibilityUs` 记录 B 各点从发送前到收到回执并完成进程内 `list` 和 `history` 两次查询的耗时，向上取整到微秒。`worstUs` 取其中最大值。每一点都须在 5 秒内可查。这个时间包含回环通信和查询，与 [health 的中心处理延迟](#查看中心健康)分开解读。样本由测试构造，实际采集程序另见[发行包联调](../agent/README.md#联合上报验证)。

## 心跳与会话隔离

[会话管理](src/main/java/io/github/llyyyq/nodesight/center/device/DeviceSessions.java)接收已认证的设备编号，为每次连接签发新的会话标识。接入层将返回的会话绑定到该连接，处理心跳和断开时传回原会话。若回调到达时按设备编号重新查找当前会话，旧事件就可能被误认成新事件。

[心跳判定](src/main/java/io/github/llyyyq/nodesight/center/device/Heartbeat.java)按中心接收时刻计算。`list` 先看授权状态 `state`。暂停和撤销时优先显示权限，心跳状态列显示 `-`。以下为 `ACTIVE` 设备的心跳状态。

| 条件 | 状态 |
|---|---|
| 从未收到有效心跳 | `WAITING_FOR_HEARTBEAT` |
| 重启前有心跳，服务重新就绪后未满 30 秒且尚未收到新心跳 | `RECOVERING` |
| 本次启动后最后一次有效心跳未满 30 秒，来自当前会话 | `ONLINE` |
| 本次启动后最后一次有效心跳未满 30 秒，原连接已断开或被替换 | `WAITING_FOR_HEARTBEAT` |
| 本次启动的最后心跳已满 30 秒，或重启确认期满仍未收到新心跳 | `REPORT_TIMEOUT` |

中心正常退出会保存最后心跳。异常结束时，已落盘的时间可能早于实际最后心跳。恢复规则见[中心重启说明](../docs/architecture.md#中心重启后如何重新确认)。

从仓库根目录运行以下命令。每条命令单独执行一个[会话交互测试](src/test/java/io/github/llyyyq/nodesight/center/device/DeviceSessionsTest.java)，预期各通过 1 项。测试控制时间推进，无需等待 30 秒。Linux 或 macOS 将 `.\mvnw.cmd` 换成 `./mvnw`。

```powershell
# D03 旧连接在第 10 秒断开，新连接仍在线
.\mvnw.cmd -pl center "-Dtest=DeviceSessionsTest#d03LateDisconnectLeavesReplacementOnline" test

# D03 旧心跳在第 20 秒到达，新连接仍在第 30 秒超时
.\mvnw.cmd -pl center "-Dtest=DeviceSessionsTest#d03LateHeartbeatCannotPostponeTimeout" test

# D02 第 29.999 秒在线，恰好第 30 秒超时
.\mvnw.cmd -pl center "-Dtest=DeviceSessionsTest#d02TimesOutAtExactlyThirtySeconds" test
```

[时间边界测试](src/test/java/io/github/llyyyq/nodesight/center/device/HeartbeatTest.java)还覆盖纳秒计数回绕。上述三个用例只验证 [D02、D03](../docs/requirements.md#91-m1a--设备和数据) 中的会话逻辑。采样、历史与重连另见[发行包联调](../agent/README.md#windows-发行包联调)。

## 更新构建工具

[Apache Maven Wrapper](https://maven.apache.org/tools/wrapper/) 采用 3.3.4 的 `only-script` 模式。Windows 启动脚本使用 `pwsh` 和 PowerShell 7 的目录链接 API。升级时保留这两处适配，更新发行包 URL 和 SHA-256，核对 Unix 启动脚本的可执行位并在空缓存复测。上游[许可证](../.mvn/wrapper/LICENSE)和[声明](../.mvn/wrapper/NOTICE)随脚本保留。
