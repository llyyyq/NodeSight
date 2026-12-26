# NodeSight M1 技术选型

**首版决策 · 2026-12-23**　面向一位所有者、一台 Windows 开发机和一台 Linux 服务器或虚拟机。首版计划交付三个可独立启动的程序，中心和 Linux Agent 可以同机。Windows 单独运行时也能完成本机排障。当前已实现[中心本机接入](../center/README.md#启动本机中心)。已测运行库、裁剪运行时与模拟存储的体积，整机性能仍待联调。

**部署成本**　管理中心使用一个对外 TLS 端口和本地数据目录。两端 Agent 主动连出，Windows 本机页只监听回环地址。用户无需额外部署数据库、消息队列、前端服务或独立浏览器内核。

[组件选择](#组件选择) · [端到端路径](#端到端路径) · [平台采集](#平台采集) · [体积与容量实测](#体积与容量实测) · [性能预算](#性能预算) · [落地与复评](#落地与复评)

## 组件选择

[产品需求](requirements.md#2-交付范围与产品分工)决定可见行为，[架构](architecture.md#仓库布局)说明状态归属，[契约](../contracts/README.md)约束交换内容。本页记录选型理由、代价及更换条件。

| 位置 | 首版采用 | 选择依据与代价 |
|---|---|---|
| Java 工程 | [Temurin 21 LTS](https://adoptium.net/support/) · [Maven Wrapper](https://maven.apache.org/tools/wrapper/) 固定 Maven 3.9.11 · UTF-8 | 中心与 Agent 共用编译和测试工具链。Maven 多模块按发行边界组装。Java 17 可运行部分组件，21 是统一编译目标。暂不为一个原生接口切换到 25 或引入 Gradle。 |
| 管理中心 | [Javalin 7 核心与 Jetty 12](https://javalin.io/documentation) · 显式构造器注入 | 同一进程承载 HTTPS、WebSocket、SSE 和静态资源。省去另起一个 Netty 服务。相对 Spring Boot 配合 Spring Security，选这条路线需要自行组织认证、授权、事务和健康指标。框架速度与内存差距待对照测试。 |
| 两端 Agent | Java 21 标准库、[JDK WebSocket 客户端](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/java/net/http/WebSocket.html) 和 Jackson | 共享调度、传输和重连逻辑，平台适配各自打包。复用同一语言的代价是每端都带运行时。保留将热点替换为 C++ 适配器的接口。 |
| 传输 | Agent 用 WSS 与 UTF-8 JSON，中心网页用 HTTPS 与 [SSE](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events/Using_server-sent_events) | 设备既上报又接收任务，网页只需单向推送和普通请求。可直接复用 JSON 样例做测试。先测完整消息大小与解析开销，再决定是否引入 Protobuf 或 gRPC。 |
| 持久化 | [Xerial SQLite JDBC](https://github.com/xerial/sqlite-jdbc) · 显式 SQL · 本机 SQLite WAL | 一位所有者、低频写入，优先降低部署成本。单写者限制并发写入，需限制队列并管理检查点。首版无需独立 PostgreSQL、Redis 或 ORM。 |
| 页面 | [Vue 3](https://vuejs.org/guide/quick-start.html)、严格 TypeScript、[Vite](https://vite.dev/guide/)，中心曲线按需加载 [uPlot](https://github.com/leeoniya/uPlot) | Node.js 24 仅用于构建与检查。中心页和本机页分别构建、随各自程序分发，复用系统浏览器。本机页无需公网资源。曲线渲染要自行处理缩放、缺口与键盘访问。 |
| 验证 | [JUnit 6 Jupiter](https://docs.junit.org/current/overview.html)、可控时钟、临时 SQLite 文件、真实 Windows 与 Linux 联调 | 先验证状态和时间边界，再接入网络。两端对同一组契约样例做正反例测试。涉及权限、打包、托盘和采样开销的结论必须有目标平台证据。 |

**版本与构建。** [Wrapper](../.mvn/wrapper/maven-wrapper.properties) 固定 Maven 3.9.11 和发行包的 SHA-256。[父 POM](../pom.xml) 固定构建插件和 JUnit 6 的版本，编译设 `release=21`。[中心工程](../center/README.md#构建与运行)在 Windows 和 JDK 21.0.9 下验证，根目录执行 `.\mvnw.cmd clean verify`。使用 JDK 17 时，构建会在校验阶段提示切换 JDK。前端开发时提交锁文件并用 `npm ci`。发布采用有维护的 Temurin 21 补丁版，构建记录写明具体版本。本机测量用的 JDK 不随产品发布。

[中心依赖](../center/pom.xml)由父 POM 固定版本，当前使用 Javalin 7.3.0、Jackson Databind 2.23.1、SQLite JDBC 3.55.0.0 和 SLF4J Simple 2.0.20。本次解析出的 Jetty Server 为 12.1.15。打包将运行库复制到 JAR 同级的 `lib/`，通过清单引用。升级依赖后使用 `clean verify` 清除上次构建的旧版本。

## 端到端路径

### 连接与授权

- **一个入口。** [设备服务](../center/src/main/java/io/github/llyyyq/nodesight/center/transport/DeviceServer.java)直接配置 Jetty 的 TLS 连接器，从 PKCS12 加载证书和私钥。本次在 Maven Central 未找到与 Javalin 7.3.0 同版本的 SSL 插件。直接复用现有 Jetty 依赖，并将监听地址固定为 `127.0.0.1`。客户端验证证书和主机名。公网长期部署计划由同机 [Caddy](https://caddyserver.com/docs/automatic-https) 续签证书，届时另验反向代理、来源限流、WSS 升级与 SSE 刷新。
- **所有者。** 本阶段用受控本机终端管理设备。远程页面上线前，计划把登录口令交给维护中的 [Argon2id 密码哈希库](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html)。所有者使用服务端会话，Cookie 启用 `Secure`、`HttpOnly`、`SameSite`，写请求校验 CSRF。登录与绑定限流。绑定码按[首次接入](requirements.md#31-首次接入)原子消费，重启可要求重新登录。
- **设备。** 独立设备凭证走认证头。升级前用 [`wsBeforeUpgrade`](https://javalin.io/documentation#websockets) 校验设备，拒绝浏览器来源的设备连接。仅靠普通 HTTP 路由过滤会漏掉升级请求。逐条核对当前设备、会话、权限与消息大小，撤销时关闭旧连接。令牌不进 URL 和日志。[WebSocket 安全要点](https://cheatsheetseries.owasp.org/cheatsheets/WebSocket_Security_Cheat_Sheet.html)
- **联合任务。** Windows 只提交契约允许的摘要。所有者在中心同源页登录，确认对应发起编号、目标和共享范围，中心核对两端授权。本机页不接触中心 Cookie。Linux 准备和执行时都重查本机许可。任务按[准备、采样、回执期限](requirements.md#52-不完整的诊断也要有用)收口，晚到事件不重启任务。中心故障时本机仍可独立完成观察。

### 一条指标从采集到上屏

1. **采集与心跳分开。** 每端复用一条长连接。应用心跳按中心接收时间判活，WebSocket 保活帧不延长设备有效期。超时用可替换的单调计时器，展示与保留用 UTC 时刻。重连有上限退避并加抖动，认证成功后替换旧会话。旧回调带会话标识做条件更新。
2. **限制积压。** 每条连接串行发送，控制消息优先，限制帧大小及重组后总长。中心网络回调只做有限校验与投递。心跳独立于指标入库。指标按设备分有界队列，轮流取数，满时单独统计该设备丢弃数并显示缺口。任务及撤销单独处理，不能静默丢弃。
3. **提交一次。** 写入前复核授权与当前会话。用[设备、会话和序号](../contracts/README.md#指标样本)建立联合唯一键。重复键保留首条并区分内容冲突。乱序有效点可入历史，不能倒退实时值或触发旧告警。按序提交后再发布变化，浏览器关闭不影响告警与到期处理。
4. **只推变化。** 每个中心页面复用一条 SSE 流，授权失效时断开。初次或重连时先订阅并有界缓存，再取带版本的快照，合并较新的增量。慢页面只保留各指标最新值，发生缺口时重取状态。历史按设备和时间段查询，按图宽取极值并保留断点，放大时可查看原始点。告警使用原始有效样本。
5. **观测中心。** 通过 JDK 管理接口获取堆和 GC 耗时，并统计连接数、丢弃数、队列深度、入库时刻、近一分钟处理延迟与未结任务。用 [D05、D06](requirements.md#91-m1a--设备和数据) 检查中心重启和单设备异常流量。

### SQLite 的使用边界

[WAL 支持读写并行，同一时刻只有一个写者](https://sqlite.org/wal.html)。数据库、WAL 和共享内存文件放同一台主机的本地磁盘。选用捆绑 SQLite **3.51.3 或更高已修复版本**的驱动，构建记录核查 `sqlite_version()`。写连接使用 [`synchronous=FULL`](https://sqlite.org/pragma.html#pragma_synchronous)。读取用独立连接，及时结束长查询。

CPU 与内存共用一条样本，采用单写线程、逐点事务。提交后即可确认，单点回滚不影响其他设备。处理完 32 条或完成某一条后发现本轮已用满 50 毫秒，线程会让出执行机会，供清理等工作运行。50 毫秒不截断正在执行的事务或 SQLite 忙等待。授权变更优先于下一条写入。[双设备回环验证](../MEMORY.md#联合上报独立复验)达到终端可见性目标，保留单点提交。长稳和慢写测试若显示提交成本过高，再评估合并事务。

- 每个采样时刻一行，设备与会话标识映射到内部整数键。外部身份仍按契约校验。历史索引按设备与中心接收时间组织。保留采集时间、接收时间和缺失原因，区分缺失与零。
- 按[留存规则](requirements.md#72-哪些信息会离开设备)在查询时排除过期记录，后台小批清理并监控检查点。为活跃会话保留已清理的最大序号。仍在库的键先判重复或冲突，已清理区间内无记录的迟到序号拒收并计数。联调时覆盖过期重放和窗口内乱序。磁盘满或写失败时显示存储异常，不确认未落盘的数据。
- 状态迁移与任务去重在事务内完成。重启时恢复设备授权，按[重连规则](requirements.md#32-打开总览能区分谁失去了联系)重新确认状态。活动告警转“待确认”，未结任务标“中心中断”，不自动重跑。备份使用 [SQLite 在线备份](https://sqlite.org/backup.html) 或停机完成检查点后的副本，验证恢复可读。

## 平台采集

**当前 CPU 口径**　[Windows 适配器](../agent/windows/src/main/java/io/github/llyyyq/nodesight/agent/windows/WindowsCpu.java)使用 JNA 5.17.0 读取整机累计时间。多处理器组时报告受限。[Linux 适配器](../agent/linux/src/main/java/io/github/llyyyq/nodesight/agent/linux/LinuxCpu.java)使用 `/proc/stat` 的整机汇总行，取前八项，将 `idle` 与 `iowait` 计为空闲，`steal` 计入忙碌，不再叠加 `guest` 和 `guest_nice`。Linux 的 CPU 和内存读取仍使用 JDK。

默认采样间隔为 5 秒。没有前值、计数回退或总增量为零时，采样器报告缺失。总增量为正且忙碌增量为零时，结果是有效的 0%。读取失败后清空前值，下次成功读取时重新建立基准。

**内存采集**　[Windows](../agent/windows/src/main/java/io/github/llyyyq/nodesight/agent/windows/WindowsMemory.java) 复用 JNA 读取物理内存总量与可用量。[Linux](../agent/linux/src/main/java/io/github/llyyyq/nodesight/agent/linux/LinuxMemory.java) 读取 `/proc/meminfo` 中的 `MemTotal` 和 `MemAvailable`，按 1024 换算为字节。两端共用[缺失与授权约定](../contracts/README.md#cpu-与内存联合上报)。

**磁盘与 TCP 离线验证**　M1a-3a 只验证本机读取。绑定、周期上报和网卡速率见[后续三项能力](architecture.md#后续三项能力)。

- Windows 按盘符根找到卷 GUID。使用 [GetDiskSpaceInformationW](https://learn.microsoft.com/en-us/windows/win32/api/fileapi/nf-fileapi-getdiskspaceinformationw)（Windows 10 17763 或 Windows Server 2019 起），将[总分配单元和调用者可用分配单元](https://learn.microsoft.com/en-us/windows/win32/api/fileapi/ns-fileapi-disk_space_information)分别换算为字节。
- Linux 限支持列表内的本地文件系统，挂载源须以 `/dev/` 开头，按精确挂载点选卷。暂不支持 overlay。短暂换卷的处理见 [Linux 卷容量读取](#linux-卷容量读取)。
- 双栈 TCP 共用 1500 毫秒预算。Windows 用 `GetTcpTable` 和 `GetTcp6Table` 读取基础表，每栈最多尝试 3 次，缓冲区上限 8 MiB。只计[状态为 5](https://learn.microsoft.com/en-us/windows/win32/api/tcpmib/ns-tcpmib-mib_tcp6row) 的连接。Linux 限当前网络命名空间，每表最多 32 MiB，每行最多 4096 字节，只计状态 `01`。依据内核 [IPv4](https://github.com/torvalds/linux/blob/master/net/ipv4/tcp_ipv4.c) 和 [IPv6](https://github.com/torvalds/linux/blob/master/net/ipv6/tcp_ipv6.c) 的输出格式，流式检查前 10 列，允许时钟字段超过 8 位和可选尾部变化。必需字段损坏时整表作废。缺少 `tcp6` 表时还须确认 IPv6 模块已禁用才能只计 IPv4。预算到期后丢弃迟到结果，同步系统调用可能仍在运行。

**网卡速率离线验证**　M1a-3b 首批候选按明确目标读取计数。Windows 从同一条 `GetIfEntry2` 记录核对索引、LUID 和 GUID。Linux 从 `/sys/class/net` 定位网卡，用已打开的 `SecureDirectoryStream` 相对读取 `statistics/rx_bytes` 与 `statistics/tx_bytes`。读取前后核对网卡索引、目录位置和文件标识。两次计数读取各自可能失败，不保证同一瞬间取值。

收发方向分别按无符号 64 位计数求差，再除以实际单调时间间隔。一个方向倒退时只让该方向缺一段。目标变化或时间间隔无效时丢弃双向基准。只有原卡身份再次匹配时才可恢复，第一组计数仅用于建立新基准。

**按记录重新识别网卡（M1a-3b 候选）**　`0b4b10c` 增加平台适配器的 `bind(name)` 与 `reopen(target)`。前者验证当前选择并返回本机目标记录，后者到首次采样时才访问接口。两端[模拟输入复审](../MEMORY.md#网卡目标识别复审)通过，尚待实机复核和[本机绑定集成](architecture.md#采集目标识别)。

- Windows 用 `GetIfTable2` 按别名选择，释放表后只保留 LUID、GUID、接口类型和永久地址。永久地址保存为小写连续十六进制，系统报告长度为零时保存空串。重新读取时仍须逐项相同，不能忽略地址变化。
- Linux 按同名接口、类型和永久地址核对。地址保存为冒号分隔的小写十六进制。地址来源无法确认、仅有随机地址或手动设置的地址时拒选。接口目录位置和索引仅用于判断能否沿用上轮计数。

| 位置 | 采集办法 | 限制开销与误判 |
|---|---|---|
| Windows 主机 | 通过 [JNA](https://github.com/java-native-access/jna) 调用 [GetSystemTimes](https://learn.microsoft.com/en-us/windows/win32/api/processthreadsapi/nf-processthreadsapi-getsystemtimes)、内存状态、卷容量及 [GetIfEntry2](https://learn.microsoft.com/en-us/windows/win32/api/netioapi/nf-netioapi-getifentry2) 计数器。 | 内核时间已含空闲时间，算 CPU 忙碌率时只扣一次。网卡切换、计数回绕或缺少前值时留空。计划在用户启用 TCP 后每 5 秒统计双栈已建立连接数。超过 64 个逻辑处理器时单组时间不可当作整机值，无法汇总则标受限。 |
| Windows 排障 | 用进程快照和[创建时间](https://learn.microsoft.com/en-us/windows/win32/api/processthreadsapi/nf-processthreadsapi-getprocesstimes)确认实例。按 IPv4、IPv6 分别读取 [GetExtendedTcpTable](https://learn.microsoft.com/en-us/windows/win32/api/iphlpapi/nf-iphlpapi-getextendedtcptable) 的 `TCP_TABLE_OWNER_PID_ALL` 表。 | 诊断窗口内每秒取快照，复用缓冲区，按已确认分支过滤。只在本机保留两轮。短连接可能漏采，PID 复用需分段，权限不足或采样中断显示未知。 |
| Linux 主机 | 从 [procfs](https://docs.kernel.org/filesystems/proc.html) 读 CPU 和内存，从 `sysfs` 读取选定网卡的计数，卷容量须从同一已核验的挂载读取。首版流式读取本机 [tcp 与 tcp6](https://docs.kernel.org/networking/proc_net_tcp.html)，只计 `ESTABLISHED`。 | 不为每个采样点启动外部命令。只承诺当前主机网络命名空间的视角。内核已建议迁到 [SOCK_DIAG](https://man7.org/linux/man-pages/man7/sock_diag.7.html)，表扫描超过预算或接口不可用时优先替换。 |
| Linux 联合检查 | 只在已授权窗口内核对预设服务的监听及关联进程可见性。 | 端口已监听与业务成功分别表示。关联进程不可读时保留已确认的监听事实，不接受远程命令或任意探测目标。 |

**本机管理页。** Windows 使用系统托盘、默认浏览器和 [JDK HttpServer](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.httpserver/com/sun/net/httpserver/HttpServer.html)。仅绑定 `127.0.0.1` 动态端口。托盘发起授权时显示短时一次性配对码，页面经 POST 兑换内存令牌，限次使用，凭据不进 URL。校验 Host，写请求再校验 Origin，禁止跨源读取。敏感接口逐次核验令牌并禁缓存。复制地址无法继承权限，关闭页面不停止采样，重开需重新授权，退出时全部失效。按 [C03、C04](requirements.md#92-m1b--告警和本机排障) 复验。

**发行边界。** 首批验证 Windows x64 和 Linux x86-64 glibc，其他平台待实机验证。按平台用 `jdeps` 盘点模块、[jlink](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jlink.html) 裁剪运行时，在目标系统组装[应用镜像](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jpackage.html)。[Maven Enforcer](https://maven.apache.org/enforcer/enforcer-rules/bannedDependencies.html) 查跨平台传递依赖，另查成品文件清单。Linux Agent 不带桌面、Windows 诊断和本机页资源。测试机无系统 JRE、无公网资源时复测启动和本机功能。

**为什么保留 Java Agent。** Go 单文件发行值得比较，但首版同时引入 Go 会增加构建、调试和跨语言维护。平台适配器复用 JNA 封装少量接口，Java 21 的 [FFM API 仍为预览](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/foreign/package-summary.html)。若原生调用成为瓶颈，先以相同输入对照新 JDK 的 FFM 或 C++ 适配器。若运行时本身持续超预算，再比较单端原生进程方案。

### Linux 卷容量读取

**决策范围**　[Linux 卷适配器](../agent/linux/src/main/java/io/github/llyyyq/nodesight/agent/linux/LinuxVolume.java)限定 x86-64、小端、LP64、glibc 2.x 和 UTF-8 文件名编码。OpenJDK 21 的 [UnixFileStore](https://raw.githubusercontent.com/openjdk/jdk21u/master/src/java.base/unix/classes/sun/nio/fs/UnixFileStore.java) 取总量和可用量时各自[按路径查询](https://raw.githubusercontent.com/openjdk/jdk21u/master/src/java.base/unix/classes/sun/nio/fs/UnixFileStoreAttributes.java)。两次查询间若换卷又恢复，即使前后卷名一致，也可能[拼出错误容量](../MEMORY.md#linux-卷容量复现)。

**系统要求**　[openat2](https://man7.org/linux/man-pages/man2/openat2.2.html) 在上游 Linux 5.6 引入。使用 `RESOLVE_NO_SYMLINKS` 拒绝路径中任一段符号链接。须能读取本进程的 `mountinfo`、`fdinfo` 和描述符属性。以上条件只影响磁盘能力。系统调用不可用或返回拒绝访问时，报告缺失。[seccomp 策略](https://www.kernel.org/doc/html/latest/userspace-api/seccomp_filter.html)若直接终止线程或进程，应用无法保证降级。

1. 每轮只读打开目录，核对描述符的[挂载 ID](https://man7.org/linux/man-pages/man5/proc_pid_fdinfo.5.html)、设备号、挂载根 inode 和预选挂载记录。上游 Linux 自 3.15 提供 `fdinfo` 的 `mnt_id` 字段。以实际能否取得并核实这些信息为准，缺字段、目标变化或身份无法确认时报告缺失。
2. 在同一描述符上调用一次 [fstatvfs](https://man7.org/linux/man-pages/man3/statvfs.3.html)。按 [glibc 字段布局](https://github.com/bminor/glibc/blob/master/sysdeps/unix/sysv/linux/bits/statvfs.h)，总量为 `f_frsize × f_blocks`，可用量为 `f_frsize × f_bavail`。校验范围及乘法溢出。核对目标仍有效后才接受读数。调用失败时不回退到两次路径查询。
3. 每个成功打开的描述符只关闭一次，包括失败路径，不跨采样周期持有。[挂载 ID 在卸载后可复用](https://man7.org/linux/man-pages/man5/proc_pid_mountinfo.5.html)，仅用于运行期核对。跨重启识别另见[本机目标授权](architecture.md#后续三项能力)。

**持久选卷（M1a-3b 候选）**　普通容量读取只在当前采样器内固定目标。按绑定记录再次打开时，Linux 当前只支持可核验的本地 ext4 挂载点。即使普通读取成功，也要单独核对以下条件。

- 文件系统须能在已打开的目录描述符上通过 [`FS_IOC_GETFSUUID`](https://raw.githubusercontent.com/torvalds/linux/v6.10/fs/ioctl.c) 返回 16 字节非零 UUID。适配器按[内核结构](https://raw.githubusercontent.com/torvalds/linux/master/include/uapi/linux/fs.h)读取长度和标识。上游 Linux 6.10 的 [ext4 实现](https://raw.githubusercontent.com/torvalds/linux/v6.10/fs/ext4/super.c)提供该标识。以实际调用结果为准，仅支持 `openat2` 仍可能无法持久选卷。
- 挂载来源须是适配器能解析的 `/dev/` 或 `/dev/mapper/` 下的块设备。来源和 `/dev/disk/by-uuid/` 链接所指设备的主次设备号都要与挂载记录一致。还须能从 [systemd-udev 链接目录](https://raw.githubusercontent.com/systemd/systemd/v257/src/udev/udev-node.c)读到该 UUID 唯一且匹配的设备声明。此路径依赖具体的 udev 实现。缺少映射、多个设备声明同一标识或无法读取时，不按路径猜选。
- [重新打开](architecture.md#采集目标识别)时，先匹配绑定记录，再锁定这次运行的挂载实例。读取前后都核对文件系统 UUID 和设备映射。按[卷身份变化后的恢复条件](architecture.md#卷身份变化后的恢复条件)区分明确叠挂和暂时不可读。[双行叠挂与读中暂失已通过复验](../MEMORY.md#叠挂与暂时不可见)。[后续两项修复](../MEMORY.md#单条异卷记录与文件系统-uuid)在重开时先辨别不受支持的替换卷，并在设备映射核验前比对有效 UUID。

**发行代价**　Linux 磁盘复用[父工程](../pom.xml)锁定的 JNA 5.17.0，按需加载原生接口，`agent/core` 和中心不依赖 JNA。沿用现有构建工具，无需维护独立 JNI 编译链。现有 JNA JAR 为 2,002,589 字节（约 1.91 MiB）。本次 Linux 模块的 `lib/` 从 4 个 JAR 增至 5 个，完整 ZIP、裁剪运行时和常驻内存仍须在目标平台实测。

**裁剪验收**　保留[通信核心](../agent/core/src/main/java/io/github/llyyyq/nodesight/agent/core/Channel.java)使用的 [HTTP 与 WebSocket 模块](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/module-summary.html)。[JNA 5.17.0 的 Native 类](https://github.com/java-native-access/jna/blob/5.17.0/src/com/sun/jna/Native.java)还包含 AWT 引用。单看 JAR 清单无法判断对桌面模块的运行时依赖。Linux 目标镜像须在不带 `java.desktop` 的条件下验证启动、TLS 接入和真实磁盘读取。另测原生库不可加载时，已启用的其他指标和心跳是否照常运行。

## 体积与容量实测

**中心运行库**　Windows、JDK 21.0.9 下执行 `clean verify`，`center/target/lib/` 共 41 个 JAR，合计 22,095,429 字节（21.07 MiB）。只统计运行依赖，不含业务 JAR、JRE 和数据目录。完整发行包及常驻内存另测。

以下为早期选型实验，均未运行 NodeSight 业务代码。1 MiB 按 1,048,576 字节计算。

### Windows 运行时

Windows 11 x64、Oracle JDK 21.0.9。每行在上一行基础上增加模块。镜像按文件字节数求和，ZIP 使用 DEFLATE 级别 6。未计入 JNA、JSON 库、前端、业务代码和安装程序。

| 模块组合 | 运行时镜像 | ZIP |
|---|---:|---:|
| `java.net.http,jdk.crypto.ec,java.logging,jdk.unsupported` | 29.93 MiB | 18.15 MiB |
| 增加 `jdk.httpserver` | 30.08 MiB | 18.29 MiB |
| 再增加 `java.desktop` 支持托盘 | 45.31 MiB | 30.73 MiB |

本机 HTTP 服务只增加约 0.15 MiB，桌面模块增加约 15.23 MiB。先保留标准托盘以减少原生代码。若 Windows 成品超出体积预算，先验证以 Win32 托盘替代后的净收益，同时核对第三方库是否仍依赖桌面模块。

<details>
<summary>复现最后一行的运行时镜像</summary>

在 JDK 21 环境选择一个尚不存在的输出目录。复现前两行时按表删减模块并分别指定新目录。

```text
jlink --add-modules java.net.http,jdk.crypto.ec,java.logging,jdk.unsupported,jdk.httpserver,java.desktop --strip-debug --no-header-files --no-man-pages --compress=zip-6 --output runtime-win-tray
```

</details>

### 一天的指标

两台设备每 5 秒各上报一次，平均 **0.4 条指标每秒、34,560 条每天**，另有每秒 0.2 次心跳。原估算用的 [CPU v1 样例](../contracts/examples/metric-v1.json)压紧后为 172 字节。[v2 样例](../contracts/examples/metric-v2.json)新增授权编号，测量实际载荷时还应使用真实长度的设备和会话编号。若完整样本为 512 至 1,024 字节，指标正文约为每天 16.9 至 33.8 MiB。这里只估算载荷，未含心跳、任务、TLS 和重传。

以同一批 34,560 行模拟数据和一个历史索引对照，SQLite 内存库用两个整数键时占 **3.42 MiB**，换成两个 36 字符文本键占 **8.29 MiB**。因此历史表选内部整数键。该数字不含映射表、缺失原因、告警、碎片和 WAL，不能当作磁盘上限或写入速度。

<details>
<summary>复现页数对照</summary>

在 SQLite 3.41.2 的新内存库中执行。这里只测页布局，未启用 WAL。另开一个新内存库，把 `d INTEGER, s INTEGER` 换成 `d TEXT, s TEXT`，把 `SELECT d, d+10,` 换成 `SELECT printf('%036d',d), printf('%036d',d+10),`。两组页数分别为 876 和 2,122，每页 4,096 字节。发布前用实际 JDBC 内核与最终表结构再测。

```sql
PRAGMA page_size=4096;
CREATE TABLE sample (
  d INTEGER, s INTEGER, seq INTEGER, sampled INTEGER, received INTEGER,
  cpu REAL, mem_total INTEGER, mem_avail INTEGER, disk_total INTEGER,
  disk_free INTEGER, rx INTEGER, tx INTEGER, tcp INTEGER,
  PRIMARY KEY (d, s, seq)
) WITHOUT ROWID;
CREATE INDEX history ON sample(d, received);
WITH RECURSIVE tick(n) AS (
  VALUES(1) UNION ALL SELECT n+1 FROM tick WHERE n<17280
), devices(d) AS (VALUES(1),(2))
INSERT INTO sample
SELECT d, d+10, n, 1735689600000+5000*n, 1735689600080+5000*n,
       42.5, 8589934592, 4294967296, 274877906944,
       137438953472, 1048576, 131072, 128
FROM tick CROSS JOIN devices;
SELECT count(*) FROM sample;
PRAGMA page_size;
PRAGMA page_count;
```

</details>

## 性能预算

**以下是首轮工程目标，尚未实测。** 表格用于判断哪里要优化。[需求验收](requirements.md#9-验收用例)仍按原条件逐项检查。不能通过延长采样间隔、隐藏失败、提升权限或丢弃正常设备数据来达标。

| 运行单元 | 发行 ZIP，含裁剪运行时 | 稳态内存 p95 | 平均 CPU，单核为 100% |
|---|---:|---:|---:|
| Linux 管理中心 | ≤ 96 MiB | RSS ≤ 192 MiB | ≤ 1% |
| Linux Agent | ≤ 40 MiB | RSS ≤ 64 MiB | ≤ 0.5% |
| Windows Agent 常规上报 | ≤ 50 MiB | 工作集 ≤ 96 MiB | ≤ 0.5% |
| Windows Agent 诊断中 | 同一发行包 | 工作集 ≤ 128 MiB | ≤ 3% |

- **用户等待时间。** 稳态下中心收到有效样本到前台页面更新，目标 p95 ≤ 1 秒。按 D01、D06 逐条核对 5 秒上限，不能用分位数掩盖遗漏。Windows 每轮 1 秒采样的处理耗时目标 p95 ≤ 100 毫秒。每个页面的首屏 JS 和 CSS 合计目标 ≤ 200 KiB，按 gzip 计，包含首屏触发的异步资源。
- **基线。** 参考环境为 2 vCPU、2 GiB、SSD 的 Linux 虚拟机同机跑中心和 Linux Agent，另有一台 Windows x64 开发机。两端按默认频率上报，前台打开一个总览。预热 5 分钟，每秒记录一次，连续 30 分钟，独立跑 3 次。诊断另跑 10 轮 30 秒窗口，仅在窗口内计 CPU，记录进程数和 TCP 表规模。
- **量法。** 每轮报告内存 p95 与峰值，CPU 用进程累计 CPU 时间增量除以墙钟时长。单列浏览器、可选网关及整机增量。耗时记 p50、p95、p99、最大值和丢失数。测试端在前台页面可见性断言通过后回报样本编号，中心用同一单调时钟记录含回程的耗时上界。超标时用浏览器绘制记录和网络时间分段复核。用各轮最差值判定，保留提交、硬件、JDK、参数和实跑命令。
- **压力与长稳。** D06 按原条件运行 60 秒，异常端每秒 2 条重复样本，另一端照常上报。另行注入慢写、慢页面、单设备队列满和断线重连，核对隔离与恢复。持续运行至少 26 小时跨过首次清理，记录主库、WAL、日志、句柄、线程和内存趋势。用可控时钟补验 7 天留存边界。

## 落地与复评

| 阶段 | 最小交付及复评依据 |
|---|---|
| M1a 首个试点 | `center.device` 用可控时钟验证会话隔离和 30 秒边界。见[四项验证记录](../MEMORY.md#会话试点验证记录)及[分场景命令](../center/README.md#心跳与会话隔离)。验证时无需启动 Web 容器或数据库。 |
| M1a 设备接入 | 在回环 TLS 端口使用 JDK 客户端和临时 SQLite 库，核对绑定、会话、权限、重启与拒绝路径。验证范围见[中心说明](../center/README.md#开发与验证)。 |
| M1a 联调 | 先用样例跑通绑定、一个指标、中心显示和断开重连。双端联调前补齐字段、单位、缺失原因与契约测试。完成 D01–D06，记录第一份整机基线。 |
| M1b 与 M1c | 验证告警窗口、离线排障、页面隔离及脱敏。再验证联合任务授权、超时、部分结果和重启，最后按[首版验收](requirements.md#93-m1c--联合诊断)回归。 |
| 实测超预算 | 先定位分配、线程、查询计划和慢消费者。中心鉴权与运维负担过高时，同负载对照 Spring Boot。SQLite 写队列持续积压且短事务与索引优化无效时，对照 PostgreSQL。采集端按[平台采集](#平台采集)逐层替换，每次只变一个因素并重跑原场景。 |
