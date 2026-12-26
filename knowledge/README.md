# NodeSight · AI 任务索引

供接手仓库的编码助手按需检索。先读 [AGENTS.md](../AGENTS.md) 和[共享记忆](../MEMORY.md)，确认当前任务和剩余工作。下表中的路径以仓库根目录为基准，Markdown 链接相对于本文件。

## 当前实现状态

- **Java 工程**　[父 POM](../pom.xml) 聚合 [center](../center/pom.xml) 与[三个采集模块](../docs/architecture.md#仓库布局)。[命令行入口](../center/src/main/java/io/github/llyyyq/nodesight/center/NodeSightCenter.java) 负责用法、版本自检、启动与退出。运行方法见[中心构建说明](../center/README.md#构建与运行)。
- **设备接入**　[本机管理](../center/src/main/java/io/github/llyyyq/nodesight/center/OwnerConsole.java)和[设备路由](../center/src/main/java/io/github/llyyyq/nodesight/center/transport/DeviceRoutes.java)分别调用[注册表](../center/src/main/java/io/github/llyyyq/nodesight/center/device/DeviceRegistry.java)。沿 [DeviceAccess](../center/src/main/java/io/github/llyyyq/nodesight/center/device/DeviceAccess.java) 核对设备侧可用操作。授权与心跳恢复记录保存在 SQLite，连接与活动会话在内存中。
- **中心会话**　[会话管理](../center/src/main/java/io/github/llyyyq/nodesight/center/device/DeviceSessions.java)和[心跳判定](../center/src/main/java/io/github/llyyyq/nodesight/center/device/Heartbeat.java)已接入 WSS。联调使用本机回环网络和 JDK 测试客户端。
- **已实现**　[文档检查工具](../tools/check-docs.mjs)。它检查路径、标题、索引、验收编号和共享记忆。修改检查逻辑后用 `node --test tools/check-docs.test.mjs` 运行[交接回归测试](../tools/check-docs.test.mjs)。
- **设计与样例**　[产品需求](../docs/requirements.md)、[架构](../docs/architecture.md)、[技术选型](../docs/technology-selection.md)、[契约](../contracts/README.md)和 [CPU v2 样例](../contracts/examples/metric-v2.json)。[体积与容量实测](../docs/technology-selection.md#体积与容量实测)覆盖运行库、裁剪运行时与模拟数据，整机[性能预算](../docs/technology-selection.md#性能预算)待验证。
- **联调范围**　[采集端程序](../agent/README.md)与[中心 CPU 查询](../center/README.md#查看-cpu-指标)已接入，[Windows 发行包复验](../MEMORY.md#cpu-终端预览复审记录)已覆盖指标 v2、长短暂停、历史断档与首次心跳写入失败后的自动恢复。Linux 实机和双设备负载见[未完成事项](../MEMORY.md#未完成事项)。页面仍待开发。名称按[仓库布局](../docs/architecture.md#仓库布局)解释。用当前检出的文件核对，发现差异以实际文件为准并指出索引过期。

## 选取上下文

**学习**　匹配任务关键词，先读该行的行为与设计依据。只需理解项目全貌时，读[运行边界](../docs/architecture.md#运行边界)和[依赖方向](../docs/architecture.md#依赖与持久化)。解释某段实现时，再查源码、调用者和测试。

**修改**　从责任模块开始，按“联动检查”决定还要读哪些文件。关联模块只需核对影响，不代表都要改。验收编号可直接定位到索引行和需求中的预期结果。以下命令以 E02 为例。

```sh
git grep -n -F E02 -- knowledge/README.md docs/requirements.md
```

| 任务关键词 | 责任模块与入口 | 最小阅读范围 | 联动检查与易错点 | 验收依据 |
|---|---|---|---|---|
| 绑定、暂停、撤销 | [注册表](../center/src/main/java/io/github/llyyyq/nodesight/center/device/DeviceRegistry.java) · [存储](../center/src/main/java/io/github/llyyyq/nodesight/center/device/DeviceStore.java) · [测试](../center/src/test/java/io/github/llyyyq/nodesight/center/device/DeviceRegistryTest.java) | [接入](../docs/requirements.md#31-首次接入) · [身份](../contracts/README.md#身份与会话) | 绑定码只能消费一次，重绑换身份。撤销清除凭证与活动会话。 | [D01、D04](../docs/requirements.md#91-m1a--设备和数据) |
| HTTPS、WSS、认证、限流、排队 | [服务](../center/src/main/java/io/github/llyyyq/nodesight/center/transport/DeviceServer.java) · [路由](../center/src/main/java/io/github/llyyyq/nodesight/center/transport/DeviceRoutes.java) · [队列](../center/src/main/java/io/github/llyyyq/nodesight/center/transport/DeviceWork.java) · [网络测试](../center/src/test/java/io/github/llyyyq/nodesight/center/transport/DeviceServerTest.java) | [设备接入 v1](../contracts/README.md#设备接入-v1) · [联调](../center/src/test/java/io/github/llyyyq/nodesight/center/transport/DeviceAccessIntegrationTest.java) | 预检不切换会话。心跳排队保留原会话和接收时刻。复核[过载限制](../contracts/README.md#接入限制)。 | [D01、D02、D03、D04](../docs/requirements.md#91-m1a--设备和数据) |
| 本机命令、目录锁、重启恢复 | [启动](../center/src/main/java/io/github/llyyyq/nodesight/center/NodeSightCenter.java) · [命令](../center/src/main/java/io/github/llyyyq/nodesight/center/OwnerConsole.java) · [控制台测试](../center/src/test/java/io/github/llyyyq/nodesight/center/OwnerConsoleTest.java) · [恢复测试](../center/src/test/java/io/github/llyyyq/nodesight/center/device/DeviceRecoveryTest.java) | [本机启动](../center/README.md#启动本机中心) · [恢复期](../docs/architecture.md#中心重启后如何重新确认) | 同目录只启动一个进程。就绪后开始计时，旧会话不复活。 | [D01、D02、D04、D05](../docs/requirements.md#91-m1a--设备和数据) |
| 心跳超时、断线、旧会话 | [中心会话](../center/src/main/java/io/github/llyyyq/nodesight/center/device/) · [交互测试](../center/src/test/java/io/github/llyyyq/nodesight/center/device/DeviceSessionsTest.java) · [边界测试](../center/src/test/java/io/github/llyyyq/nodesight/center/device/HeartbeatTest.java) | [状态](../docs/requirements.md#32-打开总览能区分谁失去了联系) · [会话](../docs/architecture.md#设备与会话) | 旧连接的回调不能断开新连接或延长有效期。心跳与指标新鲜度分开判断。 | [D02、D03](../docs/requirements.md#91-m1a--设备和数据) |
| 采集端绑定、凭据、证书 | [命令行](../agent/core/src/main/java/io/github/llyyyq/nodesight/agent/core/Agent.java) · [凭据](../agent/core/src/main/java/io/github/llyyyq/nodesight/agent/core/Binding.java) | [启动说明](../agent/README.md) · [权限测试](../agent/core/src/test/java/io/github/llyyyq/nodesight/agent/core/BindingTest.java) · [TLS 测试](../agent/core/src/test/java/io/github/llyyyq/nodesight/agent/core/TlsTest.java) | 先确认再兑换，保护凭据且不覆盖。区分实际终端输入与自动化测试输入。 | [D01、D04](../docs/requirements.md#91-m1a--设备和数据) |
| 采集端上报、回执、暂停与重连 | [连接](../agent/core/src/main/java/io/github/llyyyq/nodesight/agent/core/Channel.java) · [会话](../agent/core/src/main/java/io/github/llyyyq/nodesight/agent/core/ReportSession.java) · [消息](../agent/core/src/main/java/io/github/llyyyq/nodesight/agent/core/Protocol.java) | [授权编号](../contracts/README.md#暂停与恢复) · [会话测试](../agent/core/src/test/java/io/github/llyyyq/nodesight/agent/core/ReportSessionTest.java) · [契约测试](../agent/core/src/test/java/io/github/llyyyq/nodesight/agent/core/ProtocolTest.java) | 较旧的回执只清等待记录。授权编号升高就重建采样基准，仅新会话重置序号。 | [D01、D02、D03、D04](../docs/requirements.md#91-m1a--设备和数据) |
| 整机 CPU、计数回退、采样基准 | [采样器](../agent/core/src/main/java/io/github/llyyyq/nodesight/agent/core/CpuSampler.java) · [Windows](../agent/windows/src/main/java/io/github/llyyyq/nodesight/agent/windows/WindowsCpu.java) · [Linux](../agent/linux/src/main/java/io/github/llyyyq/nodesight/agent/linux/LinuxCpu.java) | [平台采集](../docs/technology-selection.md#平台采集) · [区间测试](../agent/core/src/test/java/io/github/llyyyq/nodesight/agent/core/CpuSamplerTest.java) | 首次和重连后先建立基准。区分没有前值、权限受限、无效区间和真实零值。 | [D01、D02](../docs/requirements.md#91-m1a--设备和数据) |
| 指标排队、授权变更、写入顺序 | [设备接入](../center/src/main/java/io/github/llyyyq/nodesight/center/device/DeviceRegistry.java) · [指标队列](../center/src/main/java/io/github/llyyyq/nodesight/center/device/CpuInbox.java) · [并发测试](../center/src/test/java/io/github/llyyyq/nodesight/center/device/CpuInboxTest.java) | [提交与权限](../docs/architecture.md#样本提交与权限变更) · [指标确认](../contracts/README.md#指标确认) | 入队与提交前复核同一授权版本。区分入库排队、回执积压和心跳超时。 | [D01、D02、D03、D04、D06](../docs/requirements.md#91-m1a--设备和数据) |
| 指标、去重、缺样、旧库迁移 | [样本](../center/src/main/java/io/github/llyyyq/nodesight/center/telemetry/CpuSample.java) · [历史](../center/src/main/java/io/github/llyyyq/nodesight/center/telemetry/CpuHistory.java) · [存储测试](../center/src/test/java/io/github/llyyyq/nodesight/center/telemetry/CpuHistoryTest.java) | [口径](../docs/requirements.md#41-从主机曲线看到故障发生时的状态) · [去重键](../contracts/README.md#指标样本) | 核对[样例](../contracts/examples/metric-v2.json)与[迁移规则](../center/README.md#升级到指标-v2)。授权编号参与内容比较，不改变去重键。 | [D01、D02、D03、D05、D06](../docs/requirements.md#91-m1a--设备和数据) |
| 中心延迟、JVM、自监控 | `center.health`、`web/console` | [健康页](../docs/requirements.md#32-打开总览能区分谁失去了联系) · [观测对象](../docs/architecture.md#指标与告警) | 区分中心积压与设备故障。用户业务 JVM 属于后续阶段。 | [D05](../docs/requirements.md#91-m1a--设备和数据) |
| CPU 告警、滑动窗口、恢复 | `center.alert` | [触发与恢复](../docs/requirements.md#42-只用一条规则把一次告警处理完整) · [状态归属](../docs/architecture.md#指标与告警) | 联查 `center.telemetry`。窗口对齐用哪个时间戳、同窗多点如何取舍仍待明确，勿自行当成既定规则。 | [E01、E02、E03](../docs/requirements.md#92-m1b--告警和本机排障) |
| 进程树、PID、TCP 采样 | `agent/windows` | [进程归属](../docs/requirements.md#62-哪些进程属于本次观察) · [观察窗口](../docs/requirements.md#64-观察窗口与时间线) | 进程重启须分段。无权限、短连接漏采均不能推出没有联网。 | [A01、A02、A03、A04、A05、A06](../docs/requirements.md#92-m1b--告警和本机排障) |
| 代理入口、Clash、单条记录 | `agent/windows` | [入口](../docs/requirements.md#63-配置监听与实际连接) · [证据](../docs/requirements.md#65-可选的代理证据) | 同时核对连接归属和结果文案。入口已连、代理已收、上游成功分别取证。 | [B01、B02、B03、B04、B06a、B07](../docs/requirements.md#92-m1b--告警和本机排障) |
| 本机页、复测、导出、隐私 | `agent/windows`、`web/local` | [数据范围](../docs/requirements.md#7-复测报告与数据边界) · [页面隔离](../docs/architecture.md#页面与访问) | 核对两轮对比、脱敏、重开授权和本机留存。对外共享另查 F05。 | [C01、C02、C03、C04](../docs/requirements.md#92-m1b--告警和本机排障) |
| 联合诊断、准备超时、回执超时、时钟偏差 | `center.diagnosis` | [异常时序](../docs/requirements.md#52-不完整的诊断也要有用) · [任务编排](../docs/architecture.md#联合诊断) | 追踪 Windows 发起、Linux 准备与执行、中心到期、本机合并。超时不丢已有证据。 | [F01、F02、F03、F06](../docs/requirements.md#93-m1c--联合诊断) |
| 任务授权、Linux 预设服务 | `center.diagnosis`、`agent/linux` | [所有者登录](../docs/requirements.md#51-从-windows-发起一次服务检查) · [允许字段](../contracts/README.md#联合任务) | 检查 Linux 二次授权、Windows 出站字段与[打包边界](../docs/architecture.md#采集与本机证据)。 | [F04、F05](../docs/requirements.md#93-m1c--联合诊断) |
| M2 批量日志、跨行归属 | `agent/windows` | [版本范围](../docs/requirements.md#8-后续版本与最终目标) · [本机证据](../docs/architecture.md#采集与本机证据) | 与 M1 单条核对分开。仅有连接编号时，不能把错误归到某个请求。 | [B05、B06b](../docs/requirements.md#94-m2--延续原有日志验收) |

## 验证入口

下列命令供实现者自测和 `code-review` 独立复跑使用。主理按[工程分工](../CONTRIBUTING.md#工程分工与审查)核对候选提交、验证结果与未覆盖范围。

- **Java 工程**　用 JDK 21 从根目录运行 `.\mvnw.cmd clean verify`（Windows 上的 PowerShell 7）或 `./mvnw clean verify`（Linux、macOS）。[入口测试](../center/src/test/java/io/github/llyyyq/nodesight/center/NodeSightCenterTest.java)覆盖命令行输出和返回值。JAR 版本和进程退出码单独按[构建说明](../center/README.md#构建与运行)核对。
- **采集端绑定、通信和 CPU 采样**　从根目录执行 `.\mvnw.cmd -pl agent/core,agent/linux,agent/windows test`。Windows 加 `"-Dnodesight.localCpu=true"` 启用[本机 5 秒只读测试](../agent/windows/src/test/java/io/github/llyyyq/nodesight/agent/windows/WindowsCpuTest.java)。[Linux 解析测试](../agent/linux/src/test/java/io/github/llyyyq/nodesight/agent/linux/LinuxCpuTest.java)使用固定输入，实机读取另验。
- **Windows 发行包联调**　按[打包与显式启用步骤](../agent/README.md#windows-发行包联调)运行 [PackagedCpuTest](../agent/core/src/test/java/io/github/llyyyq/nodesight/agent/core/PackagedCpuTest.java)。核对两个 JAR 来自同一候选版本。逐项核对短暂停、首写故障自动恢复、长暂停与重启、历史断档判断，默认跳过不计为通过。
- **中心 CPU 接收、展示与历史**　从根目录执行 `.\mvnw.cmd -pl center "-Dtest=DeviceAccessIntegrationTest#cpu*,OwnerConsoleTest#cpu*,DeviceRecoveryTest#cpu*,CpuInboxTest,CpuHistoryTest" test`。按[首条 CPU 联调路径](../docs/architecture.md#首条-cpu-联调路径)核对已交付的模块和跨端验收缺口。
- **接入与认证**　按[中心验证说明](../center/README.md#开发与验证)单跑联调，或运行 `.\mvnw.cmd -pl center "-Dtest=DeviceRegistryTest,DeviceRecoveryTest,OwnerConsoleTest,DeviceServerTest,DeviceAccessIntegrationTest,NodeSightCenterTest" test`。本机测试不覆盖两端采集、页面或公网部署。
- **会话试点**　按[分场景命令](../center/README.md#心跳与会话隔离)单独复现旧连接断开、迟到心跳和 30 秒边界。仅跑命令行入口测试无法验证会话逻辑。
- **业务逻辑**　查表中编号，按[测试约定](../docs/coding-standards.md#测试与审查)选择边界输入。编号是验收场景。只有找到并执行模块测试后，才能报告相应测试结果。
- **文档与索引**　检查工具源码在 [tools/check-docs.mjs](../tools/check-docs.mjs)。仓库根目录执行 `node tools/check-docs.mjs`。检查某条导航为何报错时，先看 Git 收录的路径大小写、目标标题和用例所属小节。
- **维护**　首次实现时，将该行的规划名改为相对源码链接，附测试入口和模块验证命令，更新上方状态。迁移或删除时同步修正。保持模块粒度，函数细节由 AI 现场检索。更新规则见[文档规范](../CONTRIBUTING.md#文档怎么写)。
