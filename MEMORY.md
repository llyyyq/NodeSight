# NodeSight 共享记忆

## 当前进度

**开发继续，手测延后。** `test` 保留在 `9b1d416`，对应 Windows 同机 CPU 终端预览。用户稍后按[手测步骤](agent/README.md#windows-终端手测)验收。新开发留在 `dev`，不改变手测版本。按[交付流程](CONTRIBUTING.md#一次变更如何交付)，用户明确确认所测版本通过后，才可经 PR 合入 `master`。

**M1a-2 开发版**　中心 `152fa00` 与采集端 `d85e838` 合为 `f95f9d9`，支持按本机授权联合上报 CPU 与内存。[独立复验](#联合上报独立复验)通过后，项目主理1（GPT-6 Codex）和项目主理2（Google Gemini）共同核对[架构决定](docs/architecture.md#m1a-2-设计决定)、权限、迁移、断点和两轮发行包报告，同意仅交付 `dev`。`a962874` 已推送。后续中心修复 `29989ea` 和发行包测试修复 `180981b` 合为 `cfb1e8f`，已通过[收尾复验](#m1a-2-收尾复验)。两位主理对该候选的终审结论随交付提交记录。

**M1a-3a 开发中**　项目主理2（Google Gemini）提出分批方案，项目主理1（GPT-6 Codex）结合现行代码确定[开发计划](docs/architecture.md#m1a-3-开发计划)。首批在独立分支并行开发，暂以 `cfb1e8f` 为基线。基线有修订时先同步并复验。M1a-3b 统一接入三项主机指标，之后再做所有者登录、操作记录和管理页面。

**`test` 手测范围（`9b1d416`）**　同一台 Windows 主机上的绑定、心跳、整机 CPU 采集、历史、短暂停与恢复、重启重连、撤销。指标 v2 用[会话内授权编号](contracts/README.md#暂停与恢复)隔离暂停前后的采样，设备接入地址保留 v1。临时服务故障允许退避重连，撤销后停止重连。

完整 M1a 仍在开发。手测版本不含中心管理页和本机网页、远程所有者登录与操作审计、内存／磁盘／网卡／TCP 指标、Linux 实机及双设备验收。性能与异常路径的证据边界见[未完成事项](#未完成事项)和[延期事项](#延期事项)。

## 未完成事项

- [ ] **中心健康终端**　功能实现1按 [D05](docs/requirements.md#91-m1a--设备和数据) 实现只读 `health`。验证重启后尚无新提交、控制与指标积压、最近一分钟延迟统计、未知值和提示恢复。中心处理耗时与 D06 终端可见耗时分别验收。
- [ ] **采样与心跳隔离**　功能实现2先验证 CPU 与可选内存的慢读取、暂停、超时和重连。阻塞时不堆积任务或拖住心跳，旧结果和基准不能影响新授权。保留[短暂停与重连](contracts/README.md#暂停与恢复)回归。
- [ ] **磁盘与 TCP 本机验证**　采样隔离完成后，由功能实现2单独验证系统卷、选定卷失效和跨卷保护，以及双栈已建立连接数、拒权和部分不可读。此步不接入上报。
- [ ] **三项主机指标接入**　M1a-3b 按[后续三项能力](docs/architecture.md#后续三项能力)接入磁盘、网卡和 TCP。实测旧授权与旧库、网卡换代和单向重置、各项缺失与越权、联合去重和两端发行包。确认目标标识与连接明细留在本机。
- [ ] **升级兼容性**　下次提测前用届时的发行包复核旧凭据仅启用 CPU、旧中心不确认内存则停止上报，以及新中心的交互式联合绑定。已有[旧中心复验](#旧中心兼容性复验)范围保留。
- [ ] **所有者访问与操作记录**　M1a 开放远程管理前，验证所有者登录及越权拒绝。按[访问和停止](docs/requirements.md#73-访问和停止)记录时间、设备代号、操作类型和结果，核对[保留与清除](docs/requirements.md#72-哪些信息会离开设备)，不得记录凭据。当前本机终端依赖操作系统权限。
- [ ] **页面验收**　进入页面阶段后由前端实现负责。另验授权、自动刷新时限、曲线断点与缩放、中心不可达及健康页。控制台验证只覆盖接入和数据路径。

## M1a-2 收尾复验

`code-review`（GPT-6 Codex）在 Windows、PowerShell 7.7.1、JDK 21.0.9 复验 `cfb1e8f`。相对 `a962874` 只改动中心 2 个生产文件、5 个测试文件及采集端 1 个测试文件。以下三组命令首跑通过，专项与全量有重叠。

- [x] **收尾全量构建**　验证 `.\mvnw.cmd -o -B -ntp "-Dnodesight.localCpu=true" "-Dnodesight.localMemory=true" clean verify` 通过 159 项，含 Windows CPU 与内存实采。跳过的 1 项双设备长测和 7 项发行包用例在以下两组专项中执行。
- [x] **内存与队列边界**　验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dnodesight.d06=true" "-Dtest=DeviceIsolationTest,MemoryIntegrationTest,CpuHistoryTest,MemoryTest,CpuInboxTest,DeviceRecoveryTest#d02CpuOnly*" test` 通过 31 项，无跳过。功能实现1（GPT-6）改为先计算整数差值，再除以总量、乘 100。覆盖可用量为零、总量极大且仅用 1 字节、纯 CPU 帧不延长内存有效期及独立断档。队列关闭时拒绝等待项，已在写入的事务完成后才关库，迟到断开不再重复提交清理。内部计数由源码核对。
- [x] **联合候选发行包**　验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=PackagedCpuTest" "-Dnodesight.packagedCpu=true" "-Dnodesight.packagedMemory=true" test` 通过 7 项，无跳过。4 项使用真实中心和 Windows 采集端、受控输入绑定，覆盖短暂停、联合采样、重启、首写失败恢复和撤销。另 3 项使用模拟输入或进程。未发现残留测试进程或新增临时目录。

**D06 回环结果**　上述中心专项用两条 WSS 连接发送合成样本。计时前，A、B 各收到一次心跳确认，A 的首个样本已入库。随后 60.012 秒内，A 重发该样本 120 次，B 的 12 个联合样本全部可查，丢失 0 个点。两端在计时期间各收到 6 次心跳确认，全程各 7 次。从 B 发送前到收到回执并完成进程内 `list` 和 `history` 查询，耗时上界最大为 12.417 毫秒。第 7 点耗时上界为 4.438 毫秒，按浮点结果 `7.000000000000001` 精确核对内存使用率。24 小时边界用可控时钟验证。未覆盖跨机、页面、Linux 实机或长期运行。

- [x] **发行包测试清理**　`code-review`（GPT-6 Codex）在 Windows、JDK 21.0.9 对 `180981b` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=PackagedCpuTest" "-Dnodesight.packagedCpu=true" "-Dnodesight.packagedMemory=true" test` 通过。首跑 7 项全部执行，耗时 89.85 秒，含 4 项真实双包和 3 项模拟用例。项目主理1（GPT-6 Codex）和项目主理2（Google Gemini）核对源码和报告，同意此单项仅进 `dev`。此处是合并前的单项复验。

原版 `firstHeartbeatWriteFailureRetries` 已验证恢复和撤销，随后 JUnit 删除临时库时报告文件占用。首次修复 `49f0530` 可能漏报中心提前退出。功能实现2（GPT-6）用模拟进程复现退出码 7 被忽略，在 `180981b` 修正。显式停机和首次自动关闭都要求进程存活、收到停机请求后在 10 秒内以 0 退出。写入失败或超时再强制回收。早退、非零退出及超时由模拟进程覆盖，未强制真实中心崩溃。本轮未复现文件占用，持锁者仍未知。若后续回归重现，保留首份失败报告并追查占用来源。

## 联合上报独立复验

**配套文档**　`code-review` 核对 `a962874` 对应的最终暂存树 `178bff5`。相比代码 `f95f9d9` 仅变更 8 份 Markdown。`node tools/check-docs.mjs` 检查 12 份文档、391 条本地链接和 33 个验收编号，`node --test tools/check-docs.test.mjs` 通过 10 项，`git diff --cached --check` 通过。

`code-review`（GPT-6 Codex）在 Windows、PowerShell 7、JDK 21.0.9 复核 `f95f9d9`。两端和双设备测试使用采集端提交的[同一份样例](contracts/examples/metric-v2-memory.json)。运行库数量保持中心 41、Windows 5、Linux 4，JNA 仅用于 Windows。以下专项与全量有重叠。

- [x] **指标存储依赖**　验证 `.\mvnw.cmd -o -B -ntp "-Dnodesight.localCpu=true" "-Dnodesight.localMemory=true" clean verify` 通过 154 项，跳过 7 项，包含 Windows 两项实采。注册表组装存储，通过 `MetricStore` 注入队列。覆盖停机只关闭一次、授权与提交互斥、暂停换代和独立新鲜度。
- [x] **双设备负载与可见延迟**　验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dnodesight.d06=true" "-Dtest=DeviceIsolationTest,MemoryIntegrationTest,CpuHistoryTest" test` 通过 22 项，无跳过。[D06 回环测试](center/README.md#双设备隔离测试)计时前，双方各确认一次心跳，纯 CPU 端首个样本已入库。随后 60.007 秒内，纯 CPU 端重发 120 次，另一端 12 个联合样本全部可查，双方各再确认 6 次心跳。正常端从发送前到回执、当前值与历史查询均返回的最坏耗时为 17.292 毫秒。24 小时留存边界使用可控时钟验证。已补缺实时行、单项过期、错序号反例和欢迎消息校验失败的连接回收。
- [x] **扩展上报范围**　验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dnodesight.d06=true" "-Dtest=DeviceIsolationTest,MemoryIntegrationTest,CpuHistoryTest" test` 通过。与上一行是同一次运行。中心按绑定能力拒收越权帧，区分全缺、只有总量及有效零值。内存差异纳入同键冲突判断，验证旧库迁移、写入回滚和清理水位。旧绑定与旧中心另见[兼容性复验](#旧中心兼容性复验)。
- [x] **联合上报发行包测试**　验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=PackagedCpuTest" "-Dnodesight.packagedCpu=true" "-Dnodesight.packagedMemory=true" "-Dsurefire.reportNameSuffix=retry" test` 通过 6 项，无跳过。首跑未加报告后缀，5 项通过、1 项清理错误。复跑仅增加后缀以保留原报告。两轮的 `jointMemoryLifecycle` 均通过。用受控输入绑定，同版中心和 Windows 采集端实际运行。暂停跨心跳不增点，恢复后同设备在线、两项从过期转为新鲜。同会话首个新增序号有双断点，采集时间距发出恢复命令至少 5 秒，撤销后采集端退出。

两项证据校验用例使用合成输入。此次未验证真实交互式联合绑定、浏览器刷新、双机网络、长期负载或迁移过程中强制终止。上一版兼容性和首批数据只用于各自记录的范围。

## M1a-2 首批复验

`code-review`（GPT-6 Codex）在 Windows、PowerShell 7.7.1、JDK 21.0.9 复核隔离候选 `946aff7`。它合并了功能实现1的 `ad0450a` 和功能实现2的 `a144509`（均为 GPT-6）。此时中心生产代码仍是 `9b1d416`，内存采样尚未连接上报通道。专项与全量有重叠。

- [x] **内存采样**　验证 `.\mvnw.cmd -o -B -ntp "-Dnodesight.localMemory=true" clean verify` 通过 136 项，跳过 6 项。内存相关 9 项全部执行，涵盖 Windows 本机只读、Linux 固定输入、零值、部分缺失、权限错误和数值边界。Linux 缺少可用量时只保留总量。
- [x] **CPU 回环隔离**　验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dnodesight.d06=true" "-Dtest=DeviceIsolationTest,CpuHistoryTest#d06*" test` 通过 8 项，无跳过。两个同名设备使用独立绑定和真实回环 WSS 发送合成 CPU 样本。计时前，双方各确认一次心跳，一端首个样本已入库。随后 60.002 秒内，该端重发 120 次，历史仍只有首条，原值按时过期。另一端 12 个点均可查，双方各再确认 6 次心跳，未出现误超时。另用可控时钟验证 24 小时保留边界及清理后重放。

从正常端每次发送前到收到回执并完成中心进程内的 `list` 和 `history` 两次查询，12 个点中的最大耗时为 22.820 毫秒。该值包含网络回环和命令处理，仅反映本轮终端可见时间上界。浏览器和跨机网络尚未覆盖。

## 旧中心兼容性复验

`code-review`（GPT-6 Codex）在 Windows、PowerShell 7、JDK 21.0.9 独立复验 `3d96598`。该提交的中心与 `9b1d416` 一致。功能实现2（GPT-6）在 `c355e80` 接入内存上报，在 `3d96598` 修正了联合测试会将 CPU 过期、内存新鲜误判为两项新鲜的问题。

- [x] **绑定提示中的授权编号**　验证 `.\mvnw.cmd -o -B -ntp -pl center,agent/core,agent/windows -am package "-DskipTests"` 通过后，另在隔离终端用临时证书和两个 JAR 实测[绑定流程](agent/README.md#绑定一次)。`--memory` 预览包含字节单位和 `epoch`。输入 `NO` 后没有凭据文件或新增设备，原码随后可用 `YES` 兑换。运行时旧中心未确认内存能力，采集端提示升级并以 1 退出，中心没有心跳记录或历史点。单独使用默认 CPU 绑定可达 `ONLINE` 和 `FRESH`，撤销后 12 秒内退出。未抓包统计握手次数。
- [x] **采集端授权与合成断言**　验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dnodesight.packagedCpu=true" "-Dtest=PackagedCpuTest#historyEvidence+jointEvidence,MemoryReportTest,BindingTest,TlsTest,ReportSessionTest,ProtocolTest" test` 通过 22 项，无跳过。覆盖旧凭据只启用 CPU、非法组合、中心多报能力不扩权及缺失原因。合成数据验证两项状态来自同一设备同一行，恢复后取同会话首个新增序号检查两个断点。此轮未执行新中心的 `jointMemoryLifecycle`。

## CPU 终端预览复审记录

**提测后回归**　项目主理1（GPT-6 Codex）与项目主理2（Google Gemini）共同终审通过，两项 P2 均已关闭。`test` 提交 `9b1d416` 相对 `7afcd89` 仅增加已审文档变更。合入后 `code-review` 在独立的 Windows 测试目录复跑下列全量构建（126 项通过，5 项默认跳过）、发行包联调（4/4）及协议与 Windows 实采（5/5），专项均无跳过，结果有重叠。此次绑定使用受控输入，交互式绑定证据来自提测前复验。用户手测尚未完成。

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
- 两端实机验收时补验 Linux 实际读取 `/proc/stat`、`/proc/meminfo` 与凭据权限 `0600`、Windows 多处理器组和真实拒权。按[平台采集](docs/technology-selection.md#平台采集)核对受限原因，禁止将缺失显示为零。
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
