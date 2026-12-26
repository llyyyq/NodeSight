# NodeSight 共享记忆

## 当前进度

**Windows 同机 CPU 终端预览已通过终审。** 项目主理1（GPT-6 Codex）与项目主理2（Google Gemini）共同核对代码 `7afcd89`、原文档树 `8da5abd` 和[独立复审证据](#cpu-终端预览复审记录)。两项 P2 均已关闭。双方同意交付 `dev`，并同意将该范围合入 `test` 供用户[手测](agent/README.md#windows-终端手测)。按[交付流程](CONTRIBUTING.md#一次变更如何交付)，仅在用户明确确认对应 `test` 提交通过后，才能通过 PR 合入 `master`。

**提测范围**　同一台 Windows 主机上的绑定、心跳、整机 CPU 采集、历史、短暂停与恢复、重启重连、撤销。指标 v2 用[会话内授权编号](contracts/README.md#暂停与恢复)隔离暂停前后的采样，设备接入地址保留 v1。临时服务故障允许退避重连，撤销后停止重连。

完整 M1a 仍在开发。此次不含中心管理页和本机网页、远程所有者登录与操作审计、内存／磁盘／网卡／TCP 指标、Linux 实机及双设备验收。性能与异常路径的证据边界见[未完成事项](#未完成事项)和[延期事项](#延期事项)。

## 未完成事项

- [ ] **指标存储依赖**　独立审查判为非阻断。`device.CpuInbox` 直接构造 `telemetry.CpuHistory` 并处理 SQL 异常。按[依赖与持久化](docs/architecture.md#依赖与持久化)收敛为构造器注入，明确谁负责关闭。保留提交与授权互斥、存储层不反向等待设备锁的约束。
- [ ] **绑定提示中的授权编号**　当前绑定提示列明采集内容、频率与保留期。下次调整提示时补充说明指标携带中心签发的 `epoch`，与[采集端说明](agent/README.md#绑定一次)一致。该编号用于隔离暂停前后的采样区间。
- [ ] **双设备负载与可见延迟**　按 [D06](docs/requirements.md#91-m1a--设备和数据) 验证一端持续 60 秒按正常频率的 10 倍发送重复样本，另一端每个正常样本在 5 秒内可见，心跳不误超时，历史不重复。单次回环观测不能证明持续负载下的表现。
- [ ] **所有者访问与操作记录**　M1a 开放远程管理前，验证所有者登录及越权拒绝。按[访问和停止](docs/requirements.md#73-访问和停止)记录时间、设备代号、操作类型和结果，核对[保留与清除](docs/requirements.md#72-哪些信息会离开设备)，不得记录凭据。当前本机终端依赖操作系统权限。
- [ ] **页面验收**　进入页面阶段后由前端实现负责。另验授权、自动刷新时限、曲线断点与缩放、中心不可达及健康页。控制台验证只覆盖接入和数据路径。

## CPU 终端预览复审记录

**复验范围**　代码 `7afcd89`，中心 `b7c29cd`、采集端 `d276818`，配套文档暂存树 `8da5abd`。功能实现1和功能实现2使用 GPT-6。`code-review`（GPT-6 Codex）在 Windows、PowerShell 7.7.1、JDK 21.0.9、Node.js 24.15.0 上独立复验通过。下列数字来自本机回环环境，专项结果与全量有重叠。

- [x] **首条联调路径**　验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=PackagedCpuTest" "-Dnodesight.packagedCpu=true" test` 通过 4 项，无跳过。覆盖历史断档判定、长暂停与重启、短暂停、首次心跳写入失败后的自动恢复。长暂停跨两次心跳不增点，中心正常重启后保留旧历史，新会话从序号 1 开始并标记断档。另用隔离交互终端完成无回显绑定，首次从中心接收到 `list` 可见为 109 毫秒。
- [x] **P2-01 短暂停跨区间采样**　在上述发行包测试中验证 `shortPauseRequiresFullInterval` 通过。同一会话暂停约 1 秒后恢复，旧值保持 `STALE`，第一条新有效样本的采集时间距恢复命令至少 5 秒，序号递增且 `gap=true`。独立交互观测在恢复命令返回后 5,031 毫秒见到 `FRESH`。此时长含重新采样，不能当成入库延迟。中心拒收旧授权的序号 99，仍能接收当前授权的序号 2。
- [x] **P2-02 指标 v2 集成回归**　在上述发行包测试中验证 `firstHeartbeatWriteFailureRetries` 通过。首写故障触发时心跳时间为空，设备等待心跳。解除故障后原 Windows 进程自动恢复 `ONLINE` 和 `FRESH`，撤销后 12 秒内退出，退出码 1。另由 WSS 用例断言临时故障 1011 和策略拒绝 1008，采集端覆盖 401、1008 停止及 1011、1013 允许重试。单个样本写入失败返回 `STORAGE_ERROR`，保留连接。
- [x] **指标与心跳分开验收**　验证 `.\mvnw.cmd -o -B -ntp clean verify` 通过 126 项，其中中心 102 项。默认跳过 5 项，另行显式验证。有效值恰满 15 秒仍新鲜，超过后过期，上报指标不能延长 30 秒心跳期限。两端实读[共享样例](contracts/examples/metric-v2.json)。确认拒收旧版和缺授权编号的消息、授权变更失败不推进编号、迁移保留旧历史、重启后仍能识别短暂停。仅覆盖 [D01–D06](docs/requirements.md#91-m1a--设备和数据) 中已实现的设备和数据路径。
- [x] **Windows 实机采样**　验证 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/windows "-Dtest=ProtocolTest,WindowsCpuTest" "-Dnodesight.localCpu=true" test` 通过 5 项，含一次 5 秒真实采样。只指定 Windows 类会导致核心模块找不到匹配测试，联建时保留两项选择器。中心、Windows、Linux 运行库分别为 41、5、4 个，仅 Windows 包含 JNA。中心 `--version` 退出 0，两个采集端无参退出 2。
- **文档基线**　`8da5abd` 的 `node tools/check-docs.mjs` 通过 12 份文档、334 条链接和 33 个用例编号的检查。`node --test tools/check-docs.test.mjs` 通过 10 项。基线到候选及暂存文档的差异格式检查通过。

**原始失败与修复依据**　`b616d75` 在短暂停后 3,968 毫秒已出现新点，且首次心跳写库失败会错误关闭为 1008。`e2c1435` 将两处故障固化为独立测试，分别复现 3,919 毫秒的跨段样本和原进程退出。`8194d2b` 修正关闭码，`9f5afb5` 在指标 v1 上验证自动恢复。授权编号与状态通知的修复随后在同一份 v2 候选上通过复验。

## 设备接入验证记录

- [x] **绑定与认证**　覆盖 [D01–D05 的设备接入部分](docs/requirements.md#91-m1a--设备和数据)。同名设备独立，绑定码一次有效。暂停保留心跳，撤销关闭连接并拒绝重连。服务就绪后有完整的 30 秒确认期。`code-review` 在 Windows、JDK 21.0.9 对 `4b75189` 验证 `.\mvnw.cmd -o -B -ntp clean verify` 通过，74 项。
- [x] **排队与会话隔离**　心跳排队 1 秒后仍按接收时间判活，29.999 秒在线、满 30 秒超时。旧会话排队的心跳不能使新会话上线。绑定等待 SQLite 写锁时其他设备仍能发心跳和换代。`code-review` 验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceServerTest,DeviceAccessIntegrationTest,DeviceRecoveryTest,DeviceRegistryTest" test` 通过，45 项，包含在全量测试内。

## 会话试点验证记录

本次试点只覆盖 [D02、D03](docs/requirements.md#91-m1a--设备和数据) 的会话部分。各场景独立运行。中心正常，同一设备的新会话 B 已通过认证并取代 A，中心在第 0 秒收到 B 最后一次有效心跳。依据见[设备状态](docs/requirements.md#32-打开总览能区分谁失去了联系)和[会话契约](contracts/README.md#身份与会话)。

- [x] **旧连接断开**　第 10 秒才收到 A 的断开回调，当前会话仍为 B，设备不因 A 断开而掉线。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d03LateDisconnectLeavesReplacementOnline" test` 通过。
- [x] **旧心跳迟到**　第 20 秒收到 A 的心跳，B 的最后心跳时间不变，第 30 秒仍显示“上报超时”。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d03LateHeartbeatCannotPostponeTimeout" test` 通过。
- [x] **超时边界**　B 未再发心跳，29 秒 999 毫秒时仍在线，恰好第 30 秒显示“上报超时”。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d02TimesOutAtExactlyThirtySeconds" test` 通过。
- [x] **独立复现**　无聊天历史的 AI 从 `46aa436` 的全新副本出发，仅凭仓库说明找到实现和测试，分别运行以上三条命令，各通过 1 项。另验证 `.\mvnw.cmd clean verify` 通过。

## 延期事项

- 首次性能联调要测同设备首次心跳写库与换代并发、管理写入与鉴权或断开并发时的等待。补验 WSS 开始处理前等待恰满 2 秒、长期负载及强制终止后重连。当前[接入限制](contracts/README.md#接入限制)不构成端到端延迟承诺。
- 两端实机验收时补验 Linux 实际读取 `/proc/stat` 与凭据权限 `0600`、Windows 多处理器组和真实拒权。按[平台采集](docs/technology-selection.md#平台采集)核对受限原因，禁止将缺失显示为零。
- 开放远程访问前补齐部署证书和按来源限流。
- 首次性能联调时记录发行包体积、常驻内存、CPU 和上报延迟的实测基线。另验写线程同步触发发送与断开的延迟、极慢读取下的 64 个[指标回执位置](contracts/README.md#指标确认)耗尽行为。直接注入底层发送与序列化故障仍待验证。
- M1b 实现 CPU 告警前，明确[窗口对齐与同一时段多点取舍](knowledge/README.md#选取上下文)。
- 并行开发或频繁改需求导致规格冲突、跨模块变更难以追踪时，再选一个功能评估 OpenSpec。Superpowers 可由开发者自行选用。

## 长期约定

- 项目主理1维护项目总览、架构决策、契约、文档、分工和进度。方案定稿前两位主理交流备选设计和取舍，按阶段共同终审。与主理2交流不限定回复长度或推理强度。实现者编写代码与测试并自测，`code-review` 独立审查和复跑验证。主理只核对证据，不编写代码或测试，不复跑测试。
- 给功能实现1、功能实现2、前端实现和 `code-review` 派发或转交任务时，直接使用已有会话，沿用用户各自设定的模型和思考等级。
- 保持系统小而精巧、性能好。增加常驻组件或依赖时，说明收益并按[性能预算](docs/technology-selection.md#性能预算)比较前后开销。
- [项目架构](docs/architecture.md#当前取舍)以 Java 中心为主。[跨模块约束](AGENTS.md#跨模块约束)包括本机诊断数据边界及设备授权。
- 按[工程分工与审查](CONTRIBUTING.md#工程分工与审查)执行，交接时标明当前负责人和待审事项。清单只记录约定，实际工作范围以当前用户指令为准。执行者完成后通知下一位。项目主理2完成任务或遇到阻塞时，主动把结论发回项目主理1的会话。主会话派发后结束，收到通知再继续，不轮询。
- 按 [dev → test → master](CONTRIBUTING.md#一次变更如何交付) 交付。两位主理共同决定提测时机。用户明确确认对应的 `test` 版本实测通过后，才能经 PR 合入 `master`。
