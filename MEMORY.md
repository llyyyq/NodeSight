# NodeSight 共享记忆

## 当前进度

**开发继续，手测延后。** `test` 保留在 `9b1d416`，对应 Windows 同机 CPU 终端预览。用户稍后按[手测步骤](agent/README.md#windows-终端手测)验收。新开发留在 `dev`，不改变手测版本。按[交付流程](CONTRIBUTING.md#一次变更如何交付)，用户明确确认所测版本通过后，才可经 PR 合入 `master`。

**M1a-2 开发版**　中心 `152fa00` 与采集端 `d85e838` 合为 `f95f9d9`，支持按本机授权联合上报 CPU 与内存。[独立复验](#联合上报独立复验)通过后，项目主理1（GPT-6 Codex）和项目主理2（Google Gemini）共同核对[架构决定](docs/architecture.md#m1a-2-设计决定)、权限、迁移、断点和两轮发行包报告，同意仅交付 `dev`。`a962874` 已推送。后续中心修复 `29989ea` 和发行包测试修复 `180981b` 合为 `cfb1e8f`，已通过[收尾复验](#m1a-2-收尾复验)。两位主理同意仅交付 `dev`，终审记录见提交 `ffca29c`。

**M1a-3a 终端健康与离线采集**　项目主理2（Google Gemini）提出分批方案，项目主理1（GPT-6 Codex）结合现行代码确定[开发计划](docs/architecture.md#m1a-3-开发计划)。中心健康和采样隔离 `c0c35bc` 通过[第一批终审](#中心健康与采样联合复验)。`1148907` 加入离线磁盘和 TCP 组件，已通过[组合复验](#m1a-3a-组合复验)。项目主理1与项目主理2同意仅交付 `dev`。`code-review` 核对 7 份 Markdown，通过 12 份文档、465 条本地链接、33 个验收编号及 10 项检查器测试。交付提交 `9851a94` 已推送。


**M1a-3b 五项主机指标**　从 `9851a94` 开始，按[三项主机指标约定](contracts/README.md#磁盘网卡与-tcp)和[架构约定](docs/architecture.md#后续三项能力)推进。中心 `e37c109` 的[两项数值兼容 P2](#数值兼容性复审)已关闭，[中心组合复验](#中心组合独立复验)通过 148/148。[双主理终审](#中心候选终审)同意该版本作为五项联调基础。采集端[五项编码](#五项指标编码与调度)、[磁盘与 TCP 周期修复](#核心恢复与其他指标的采样周期)和 [CPU 单项恢复](#cpu-恢复与同路指标)均已通过独立复验。网卡菜单、命令行核心和[两平台入口与五项回环](#启动入口与五项回环联调)已通过独立复审。[Linux](#linux-挂载冲突与读后检查) 和 [Windows 卷身份修复](#windows-卷身份修复)已通过分支复验，汇合到隔离候选 `355b590`。[五项联调候选](#五项联调候选) `8708c22` 已纳入命令行修复与卷名称补测，[联合复验](#五项联合复验)通过，[Windows 原目录升级](#windows-原目录升级与四项实采)通过。[联合终审](#五项主机指标联合终审)同意文档独审通过后仅交付 `dev`。项目主理2（Google Gemini）主导设计，项目主理1（GPT-6 Codex）复核后确定[采集目标识别](docs/architecture.md#采集目标识别)和[多路采样汇合](docs/architecture.md#多路采样汇合)。实现与验收见下列待办。

**`test` 手测范围（`9b1d416`）**　同一台 Windows 主机上的绑定、心跳、整机 CPU 采集、历史、短暂停与恢复、重启重连、撤销。指标 v2 用[会话内授权编号](contracts/README.md#暂停与恢复)隔离暂停前后的采样，设备接入地址保留 v1。临时服务故障允许退避重连，撤销后停止重连。

完整 M1a 仍在开发。手测版本不含中心管理页和本机网页、远程所有者登录与操作审计、内存／磁盘／网卡／TCP 指标、Linux 实机及双设备验收。性能与异常路径的证据边界见[未完成事项](#未完成事项)和[延期事项](#延期事项)。

## 未完成事项

- [ ] **网卡实机与绑定联调**　[离线复审](#网卡目标识别复审)只覆盖合成输入。接入本机绑定后，在明确指定网卡的验收机上核对按名选择、目标保存、重新启动、首个采样区间和双向速率。核对未授权时不读取，绑定请求、样本和日志均不含本机目标。没有指定网卡时保留未验项，不自动挑选接口。真实改名与热插拔单独记录。
- [ ] **Linux 持久卷实测**　`b666b97` 新增[系统卷按记录重开用例](agent/README.md#linux-系统卷重开验证)。Windows 已核对[编译和跳过记录](#系统卷重开测试入口)。仍需在满足条件的 Linux 主机上显式启用并核对 `persistentSystemVolume` 实跑结果。跨进程加载、系统重启和真实换卷另验。
- [ ] **跨版验证临时文件清理**　验证进程均已退出。自动审批阻止了文件清理，验证机上两个私有临时目录各保留 9 个测试文件，含临时绑定、证书、密钥库、测试库和夹具。项目主理1核对目录和文件均仅授权当前用户。待在允许清理的环境中核对原清单并移除，仅限这两次生成的材料。三个隔离工作树和手测目录保持原样。
- [ ] **所有者访问与操作记录**　M1a 开放远程管理前，验证所有者登录及越权拒绝。按[访问和停止](docs/requirements.md#73-访问和停止)记录时间、设备代号、操作类型和结果，核对[保留与清除](docs/requirements.md#72-哪些信息会离开设备)，不得记录凭据。当前本机终端依赖操作系统权限。
- [ ] **页面验收**　进入页面阶段后由前端实现负责。另验授权、自动刷新时限、曲线断点与缩放、中心不可达及健康页。控制台验证只覆盖接入和数据路径。

## M1a-3b 分项复验

### 五项联调候选

隔离工作树 `8708c229039fbcae15b20d96fe15934f38df481b`（树 `2c3fb4a11676b299e10cb5c4edbea80196d148d7`）相对 `9851a94` 改动 62 个文件。中心 15 个、采集端核心 23 个、Linux 12 个、Windows 11 个，另含一份五项共享样例。未改依赖。文档在独立工作树汇总。本候选只用于联调，尚未交付。

| 汇合提交 | 本次带入的内容 |
|---|---|
| [`256039e`](#启动入口与五项回环联调) | 两平台启动入口、TCP 来源和五项回环用例。中心沿用 `e37c109`。 |
| `94fd398` | `398ea9e` 的原文数值帧测试，中心生产代码不变。 |
| [`db6b617`](#linux-挂载冲突与读后检查) | 已审共享采样器、Windows 暂失处理和 Linux 卷身份检查，来自 `481ec5b`。 |
| [`355b590`](#windows-卷身份修复) | `69ea0a6` 的 Windows 卷身份早期判定和三阶段测试。 |
| [`4ed5929`](#空白显示名和绑定失败检查) | `7ce4428` 的空白名称过滤和绑定响应失败检查，仅 4 个文件。 |
| `8708c22` | `a21ea4e` 的同序列号异名用例，仅改 `WindowsDiskTargetTest`。 |

项目主理1核对了合并父提交和文件内容。相对 `256039e` 的 11 个文件与各自审查版本逐一匹配。已将 `256039e` 的 7 份 XML 与 7 份文本报告另存到本机工作树外并逐份核对哈希。

### 五项联合复验

`code-review`（GPT-6 Codex）在 Windows、pwsh、JDK 21.0.9 上独立复审 `8708c22`，未发现阻断项。两条命令首轮均成功，`git diff --check 9851a94..HEAD` 通过。项目主理1（GPT-6 Codex）核对候选树、55 份常规 XML 和 2 份带后缀的专项 XML。

```powershell
.\mvnw.cmd -o -B -ntp "-Dnodesight.d06=true" "-Dnodesight.localCpu=true" "-Dnodesight.localMemory=true" "-Dnodesight.localDisk=true" "-Dnodesight.localTcp=true" clean verify
.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=PackagedCpuTest,PackagedHostTest" "-Dnodesight.packagedCpu=true" "-Dnodesight.packagedMemory=true" "-Dnodesight.packagedHost=true" "-Dsurefire.reportNameSuffix=qa8708pkg" test
```

| 常规构建 | 通过 | 跳过 | 范围 |
|---|---:|---:|---|
| 中心 | 149 | 0 | 含 `MemoryIntegrationTest` 20 项（原文 6 项）、`HostRestartTest` 和 D06 长测。 |
| 采集端核心 | 83 | 9 | 发行包用例在第二条命令单独启用。 |
| Linux | 60 | 4 | Windows 环境跳过普通卷、持久卷、TCP 表和网卡实采。 |
| Windows | 46 | 1 | 已读本机 CPU、物理内存、系统卷和 TCP 表，未选择真实网卡。 |
| 合计 | 338 | 14 | 共 352 项，零失败、零错误。专项单列，不累加。 |

- [x] **三项主机指标接入**　联合验证 `PackagedHostTest.d01ToD04HostFlow` 通过。磁盘、网卡和 TCP 已接入绑定、调度、中心授权、历史和终端查询。五项同帧使用合成源，网卡换代与单向重置使用桩。Windows 已完成[含系统卷和 TCP 的四项实采](#windows-原目录升级与四项实采)，指定网卡和 Linux 主机的实测仍列在[未完成事项](#未完成事项)。
- [x] **合并后的授权回归**　验证 `clean verify` 通过。核心交互 9 项、平台装配 2 项、连接前能力检查 3 项、授权和回执 10 项、多路采样 14 项均执行。取消、身份变化、已有文件不覆盖、中心确认不足停报、首次确认前禁采及单项异常隔离均有对应测试。重连复用原卷采样器由下述回环专项验证。
- [x] **Windows 同序列号文件系统名检查**　验证 `WindowsDiskTargetTest` 通过 16/16，参数化第 10 项独立执行。原 GUID 与序列号不变时，已完整返回的不同名称足以判冲突。三个检查阶段和暂失对照见[卷身份修复](#windows-卷身份修复)。

**双设备隔离。** 计时前双方各确认一次心跳，A 的 CPU 原点已入库。随后 60.002 秒内双方各再确认 6 次心跳，A 收到 120 次重复确认，原点仍按原时间过期。B 的 12 个五项样本全部接受，零丢点，六路逐点可查。从客户端发送前到收到回执且进程内 `list` 和 `history` 均返回，最大耗时上界 14.883 毫秒。该值包括两次查询。使用回环 WSS 和合成样本，未经过浏览器。

**发行包专项。** `qa8708pkg` 共 9/9 通过，零跳过。两平台各有 5 个同级依赖，两个采集端 JAR 无参均退出 2。检查结束时没有匹配测试目录的 Java 进程。

| 用例 | 实际执行范围 |
|---|---|
| `PackagedCpuTest` 中 4 项真实双包 | 中心及 Windows 采集端 JAR，受控绑定输入。覆盖 CPU 生命周期、短暂停采满 5 秒、首写故障解除后同进程恢复、CPU 与内存联合上报。 |
| `PackagedCpuTest` 中 4 项合成验证 | `cpuEvidence`、`historyEvidence`、`jointEvidence`、`centerCloseEvidence` 验证断言与进程回收。 |
| `PackagedHostTest` 中 1 项五项回环 | 真实中心 JAR、进程内 `Agent.start`、假交互和合成读数。覆盖[四个历史点、暂停、出现异卷后重连及撤销](#启动入口与五项回环联调)。用例耗时 25.606 秒。 |

这两轮未验旧中心升级、真实交互终端、指定网卡、Linux 主机或真实换卷。新版采集端绑定旧中心及升级后的实测见[原目录升级与四项实采](#windows-原目录升级与四项实采)。

### 五项主机指标联合终审

**决定**　项目主理1（GPT-6 Codex）和项目主理2（Google Gemini）核对同一代码候选 `8708c22`（树 `2c3fb4a`），没有发现代码阻断项。两位主理同意在配套文档通过独立复审后仅交付 `dev`。不提测，`test` 保留 `9b1d416`，`master` 不动。完整 M1a 仍待验收。

- 项目主理2复核了平台装配、授权交集、卷身份冲突与暂失、网卡双向计数、三路采样和重连复用。项目主理1核对了 62 个变更文件的范围、关键实现和各轮报告。相对已终审的中心 `e37c109`，中心与契约只有原文测试 `MemoryIntegrationTest` 发生变化。未新增依赖。
- 独立审查与[联合回归](#五项联合复验)通过。[Windows 四项实采与跨版复验](#windows-原目录升级与四项实采)满足旧中心停报、升级后原目录继续运行的交付条件。终审时约定的七份配套文档加上根目录说明，共八份 Markdown，全部纳入文档复审。
- 若网卡列表靠后的名称不适合显示，终端可能先显示前面的合法名称，然后中止选择。此时不会读取绑定码。中心可能已创建绑定但响应未送达，此时采集端未必能显示保存失败的专用提示，应先按[绑定失败处理](agent/README.md#绑定失败或重连停止)核对设备。
- 指定网卡实采、Linux 及 `0600` 权限、真实换卷、裁剪运行时与长时间常驻开销、所有者认证和页面验收继续保留在后续计划中。

### 五项指标编码与调度

功能实现2（GPT-6）在 `5f96c55` 上分两步提交，限 `agent/core`。项目主理1（GPT-6 Codex）核对两个提交、6 个 Java 文件和三模块 XML。

| 提交 | 实现者定向验证 | 证据范围 |
|---|---|---|
| `3b20736` | 编码、协议与内存共 9 项，初次 1 失败、1 错误，修后 9/9 | `HostSample.encode` 通过 `HostMetricTest` 实读与中心 `50d11ce` 相同的 `metric-v2-full.json`。验证 16 种授权组合、双向独立缺失、零值与超长 UTF-8 帧拒绝。 |
| `9b81483` | 调度、隔离、会话和内存初次 3 失败、1 错误，修后 31/31，扩充后 34/34 | `HostSamplingTest` 注入采样器和执行器，核对共同起始时间、逐路截止、持续占用、暂停与重连。 |

Windows、pwsh、JDK 21 下，`.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows clean verify` 通过 121 项，跳过 16 项（发行包 7 项、实机 9 项）。其中 `HostMetricTest` 2 项、`HostSamplingTest` 7 项，定向结果不累加。命令行、平台入口和绑定流程未变。没有运行五项双包或中心联调。

- [x] **五项指标帧编码**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 对 `9b81483` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows clean verify` 通过 121 项，跳过 16 项。项目主理1核对树 `9438627` 和各模块 XML，核心、Linux、Windows 分别通过 60、37、24 项。`HostMetricTest` 2/2，`HostSamplingTest` 7/7，`SamplingIsolationTest` 11/11。`3b20736` 的编码与中心 `fe76976` 使用同一份样例（文件对象 `43dd20d`）。16 种组合只验证编码，未逐一运行调度。

**调度首审未通过。** 项目主理1和 `code-review` 独立核对 `ReportSession.next`、`establishBaseline` 和 `Batch.collect`。第 5 秒启动的核心读取在第 6.5 秒超时，若第 9.9 秒完成基准重建，原定第 10 秒的磁盘与 TCP 读取会被共用的 `nextSample` 推至第 14.9 秒。CPU 重新取得第一份计数也会改写这个时间。当前证据来自静态推演。原用例只覆盖持续占用，三路使用手动队列，没有验证实际线程同时执行。

### 核心恢复与其他指标的采样周期

功能实现2在 `fe99216` 复现两处推迟。整路超时后在第 9.9 秒重建基准，第 10 秒心跳仍优先，但磁盘未按时投递。另一个用例中只有 CPU 读取失败，恢复后首次读取只建基准，第 15 秒磁盘也未按时投递。`ReportSession.coreInterval` 将核心路最早可用时间与已开始的磁盘、TCP 常规轮次分开。

Windows、pwsh、JDK 21 运行 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=HostSamplingTest,SamplingIsolationTest,ReportSessionTest,MemoryReportTest" test`，修复前 36 项中 2 项失败，修复后 36/36。可控时钟连续两轮模拟超时与恢复。第 10 秒心跳后磁盘和 TCP 正常取值，第 14.9 秒不补帧，第 25 秒全项恢复，序号为 5。

`8c9bd7f` 只补充测试。同步执行器跑完旧任务，重入占用新工作位，随后旧投递抛出拒绝异常。原异常保留，新任务仍能执行。与先拒绝再迟执行的反向时序合计 2/2。实现者运行 `.\mvnw.cmd -o -B -ntp -pl agent/core test`，通过 63 项，跳过发行包 7 项。项目主理1核对树 `0b1edf6` 与 XML，`HostSamplingTest` 10/10。定向结果不累加。

- [x] **磁盘与 TCP 采样周期及执行器重入**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 对 `e0c441d` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=HostSamplingTest,SamplingIsolationTest,ReportSessionTest,MemoryReportTest" test` 通过 37/37，零跳过。项目主理1核对树 `450afcd`、父提交 `40a3fac` 和 `8c9bd7f` 及 XML，四组分别通过 10、11、10、6 项。原 P2 和重入覆盖 P3 关闭。

两次核心超时恢复后，第 10 秒和第 20 秒均先处理心跳，再取磁盘和 TCP。第 14.9 秒和第 24.9 秒不补帧，第 25 秒五项恢复。只有 CPU 读取失败的原用例选了 CPU 和磁盘，TCP 在此场景只核对共用代码。执行器拒绝投递的两种交错顺序均已运行。此轮用手动队列，真实线程另验。

### CPU 恢复与同路指标

**修复前的行为。** 第 5 秒只有 CPU 读取失败，第 10 秒心跳后正常取样，第 10.9 秒重新取得 CPU 首份计数，内存和网卡均有有效值。旧版 `ReportSession.coreInterval` 将整个核心路的可用时间设为第 15.9 秒。项目主理1比对 `e0c441d` 和 `109d57b`，两版的 `ReportSession`、`SamplingLane`、`CpuSampler`、`HostSamplingTest` 文件相同。上述 37 项未实测这一反例。

| 选择范围 | 修复前路径 | 修复验收 |
|---|---|---|
| 五项全选 | 第 15 秒仍有一帧，但 `coreDue` 停掉整个核心路，内存和网卡双向随 CPU 一并缺失。 | 只让 CPU 等满差值区间。内存、网卡、磁盘和 TCP 按期取值并使用同一序号。 |
| CPU 与内存或网卡，未选磁盘和 TCP | `nextSample` 被推迟到第 15.9 秒，健康项也随之延后。 | 第 15 秒仍读取已选的健康项，不提前重置 CPU 计数，第 15.9 秒不补帧。 |
| 核心工作线程仍被阻塞 | 共享线程无法再接任务。 | 保持一个在途任务，不排队或增加线程。独立的磁盘和 TCP 继续采样。 |

功能实现2从 `e0c441d` 追加 `fc010c4`。Windows、pwsh、JDK 21 运行 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=HostSamplingTest,SamplingIsolationTest,ReportSessionTest,MemoryReportTest" test`，40 项中 3 项失败，分别复现全选时内存缺失、只加内存或只加网卡时整帧延后。修复后 40/40，增加读取次数断言和纯 CPU 对照后 41/41。

`ReportSession` 把 CPU 的最早可读时间与整路基准分开，`SamplingLane.Mode.WAIT_CPU` 跳过 CPU 读取。原反例中，第 5 秒 CPU 读取失败报 `UNAVAILABLE`，第 10.9 秒取得基准和第 15 秒尚未满区间均报 `NO_INTERVAL`。联合采集时第 15 秒照常读取已选内存和网卡，第 15.9 秒不补帧。第 20 秒先处理到期心跳，CPU 恢复有效值。仅选 CPU 时第 15.9 秒即可采样。首次授权、暂停恢复与重连仍按[多路采样汇合](docs/architecture.md#多路采样汇合)建立基准。

实现者运行 `.\mvnw.cmd -o -B -ntp -pl agent/core test`，通过 67 项，跳过发行包 8 项。项目主理1核对树 `62433f4`、15 份 XML 和 `HostSamplingTest` 的 14 项结果。此次用手动队列与合成源控制时序。组合候选 `1f82912`（树 `63c74e9`）相对 `109d57b` 仅更新 `ReportSession`、`SamplingLane`、`HostSamplingTest`，保留连接前检查、三路工作线程测试及发行包断言。

- [x] **CPU 恢复时的单项隔离**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 对 `1f82912` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core test` 通过 71 项，零失败、零错误，另有 8 项 `PackagedCpuTest` 默认跳过。同路指标被跳过或推迟的 P2 已关闭。项目主理1（GPT-6 Codex）核对 17 份 XML、父提交和 3 个变更文件。这些文件与 `fc010c4` 一致，后续 `5f447a8` 和 `fca48c2` 保留相同内容。

`HostSamplingTest` 的 14 项全部执行。新增 4 项用合成读数和可控时钟验证五项全选、CPU 加内存、CPU 加网卡及纯 CPU。按调用次数、值与帧序号确认只有 CPU 等待完整差值区间。第 15 秒其他已选项如期取值，联合采集时第 15.9 秒没有补帧。`WAIT_CPU` 中途暂停或超时只核对了源码，未单独注入。同期[真实三线程测试](#三路工作线程与磁盘阻塞)覆盖磁盘阻塞。未运行实机或双发行包。

### 连接前采样器检查

功能实现2在 `9b81483` 上追加 `cc98129`。原先 `Channel.run` 对磁盘、网卡和 TCP 做了检查，但缺少必选 CPU 或已选内存的采样器时仍会尝试访问客户端。新增用例使用空客户端，两个反例都在访问客户端时抛出空指针异常。修复后缺少任一已选项都由 `Protocol.require` 抛出 `IOException`。未选项可为空。已装配但运行中暂时读不到数据的情况仍按[单项缺失](docs/architecture.md#绑定与运行的能力校验)处理。

在 Windows、pwsh、JDK 21 运行 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=ChannelCapabilitiesTest,TlsTest" test`，修复前 4 项中 2 项失败，修复后 4/4。项目主理1核对树 `d2efc18` 和 XML。3 项合成检查覆盖 5 种缺项，原 TLS 用例使用临时回环和四参构造。源码确认五项检查均在创建执行器前，未实测线程数。未选项为空时的完整启动、实际采集与发行包仍需联调。

本地组合 `ae9438c`（树 `10b6119`）相对 `e0c441d` 仅增加上述两项生产检查和 `ChannelCapabilitiesTest`，文件与 `cc98129` 一致。该组合尚未接入新版命令行。

### 三路工作线程与磁盘阻塞

功能实现1从 `9b81483` 独立提交 `7b7c334`，只新增 `HostLaneThreadsTest`。Windows、pwsh、JDK 21.0.9 运行 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=HostLaneThreadsTest" test`，首次 1/1，无跳过。项目主理1核对树 `885a47b` 和 XML，套件耗时 0.398 秒，单个用例耗时 0.374 秒。

测试使用 `Channel.samplingWorker()` 创建三个工作线程，时间由可控单调时钟推进。第 5 秒三路都进入采样后，只放行核心路和 TCP。截止前 1 纳秒仍未发帧，满 1,500 毫秒时发出序号 1，仅磁盘报告 `UNAVAILABLE`。第 10 秒先发心跳再取第二帧，磁盘仍只读一次，执行器队列为空。放行后，迟到的磁盘读数没有产生补帧。第 15 秒第三帧使用第二次磁盘读取的新值。退出时解除阻塞并逐个确认执行器终止。

`109d57b`（树 `68c69fa`）相对 `ae9438c` 仅新增上述测试。采样源均为合成数据，未通过网络发送，也未模拟真实内核挂起。该用例专门验证磁盘阻塞，与[核心路重建基准](#核心恢复与其他指标的采样周期)分开验收。

- [x] **三路并发与连接前检查**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 对 `109d57b` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=ChannelCapabilitiesTest,TlsTest,HostLaneThreadsTest" test` 通过 5/5，零跳过。项目主理1（GPT-6 Codex）核对三份 XML，分别为 3、1、1 项。相对 `e0c441d` 只涉及 `Channel` 和两份新增测试，三个文件在 `5f447a8` 中保持一致。

[连接前检查](#连接前采样器检查)以空客户端覆盖五种缺项，先校验再创建工作线程的顺序由源码确认。回环 TLS 用例覆盖绑定和四参调用收到 401 的失败路径，未建立成功的 WSS 会话。三线程测试验证磁盘阻塞时心跳先返回，未在心跳确认前统计投递次数。磁盘锁闩的 10 秒实际等待上限跨越多次同步等待，极慢环境下仍有超时风险。[CPU 单项恢复](#cpu-恢复与同路指标)、[卷身份](#已读到新挂载编号后路径访问失败)与[命令行](#命令行授权与采样装配)分别留有验证记录。

### 启动入口与五项回环联调

`256039e`（树 `c897c12`，父 `686c431`、`d703d2d`）只用于隔离复验。中心沿用 `e37c109`，相对 `fca48c2` 只改 8 个文件。卷身份修复和原文测试加固另行汇合。两平台入口与五项回环测试的证据分开记录。

**启动入口。** 功能实现2（GPT-6）在 `d703d2d` 接入 Windows 和 Linux `Main.platform()`，通过 `Tcp.source()` 提供单栈读取，两栈共用采样预算。Windows、pwsh、JDK 21.0.9 下运行 `.\mvnw.cmd -o -B -ntp -fae -pl agent/core,agent/linux,agent/windows "-Dtest=MainTest,*TcpTest,TcpSamplerTest,AgentPlatformTest" test` 从 4 项失败转为 18 项通过、2 项跳过。再运行 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows clean verify`，150 项通过、17 项跳过。两包无参和错误 `run` 退出码均为 2。项目主理1核对两端 `MainTest` 各 3 项通过。未实际读取网卡或挂载点。

**五项回环。** 功能实现1（GPT-6）在 `686c431` 新增 `PackagedHostTest`。原 CPU 测试只开放 3 个包内成员供复用。先运行 `.\mvnw.cmd -o -B -ntp -pl center -DskipTests package`，再运行 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dnodesight.packagedHost=true" "-Dtest=PackagedHostTest" test`。首次通过，加强断言后 1/1，套件耗时 26.383 秒。中心为实际 JAR，采集端在测试进程中使用 `Agent.start`，交互和读数来自合成输入。覆盖绑定、六路新鲜度与断点、短暂停恢复满 5 秒、换卷后同一 `run` 在中心重启后重连、未重复打开目标及撤销退出。尚未验证五项真实双发行包。

- [x] **启动入口与五项回环独立复验**　`code-review`（GPT-6 Codex）在 Windows、pwsh、JDK 21.0.9 上对 `256039e` 执行 `.\mvnw.cmd -o -B -ntp -pl center,agent/windows,agent/linux -am package -DskipTests`，打包成功。验证 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows "-Dtest=MainTest,*TcpTest,TcpSamplerTest,AgentPlatformTest,PackagedHostTest" "-Dnodesight.packagedHost=true" test` 通过 19 项，2 项跳过，零失败、零错误。项目主理1核对 7 份 XML。两端各有 3 项 `MainTest` 通过。Linux 的 `localTables` 因系统不符跳过，Windows 的同名用例未启用实采。两个采集端 JAR 在 Windows 上无参启动均退出 2。

`PackagedHostTest` 套件耗时 28.848 秒，唯一用例 `d01ToD04HostFlow` 耗时 28.827 秒。真实中心 JAR 通过回环 HTTPS、WSS 与测试进程内的 `Agent.start` 通信。交互、目标和五项读数均为合成输入。前两点逐项核对 `list` 的六个有效时间和历史接收时间。短暂停后旧值先过期，同会话第二点距发出恢复命令至少 5 秒，相邻接收时间差不超过 10 秒，六路均断开。第三点换卷，仅磁盘缺失并断开。中心正常退出后原端口重启，同一次 `run` 自动重连，前三点未变。第四点为新会话序号 1，原卷标识恢复后磁盘仍缺失。全程卷和网卡各重开一次，容量取值两次，撤销后 `run` 返回 1。后两点未逐项核对 `list` 时间，未注入异常清理故障。

`94fd398` 在隔离工作树汇合 `256039e` 与 `398ea9e`，只新增后者对 `MemoryIntegrationTest` 的改动。上述实测对应首父。后续卷身份修复、命令行补测与完整组合回归另记。

### 本机授权记录复审

功能实现2（GPT-6）在 Windows、pwsh、JDK 21 上验证 `1918ae4`。核心用例先复现数字凭据被当成文本、超限记录仍能发布，平台用例另有 4 项失败。修复后 `.\mvnw.cmd -o -fae -B -ntp -pl agent/core,agent/linux,agent/windows "-Dtest=*Binding*Test,MemoryReportTest" test` 通过 16 项。三模块 `clean verify` 通过 112 项、跳过 16 项，定向结果不累加。项目主理1核对了该提交的源码和测试报告。

- [x] **本机授权与目标记录**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows "-Dtest=*Binding*Test,MemoryReportTest,TlsTest" test` 通过 17/17，零跳过。`git diff --check b666b97..HEAD` 通过。项目主理1核对树 `b3a2079`、7 个 Java 文件及 6 份 XML，核心 12 项、Linux 3 项、Windows 2 项。

`WindowsBindingTest` 用虚构目标遍历 CPU 必选、其他四项独立选择的 16 种组合。Linux 覆盖代表性组合和非法输入。Windows 文件权限与回环 TLS 有运行证据。POSIX 权限、非法 UTF-8 和孤立代理码仅作静态核对。未读取真实卷或网卡。

`1918ae4` 的 `Binding.load` 在连接前拒绝新增能力。`ReportSession` 已检查中心是否确认全部本机授权，但只启用了 CPU 和可选内存。直接替换加载入口会漏报已选项。选卷、选卡和五项上报仍待集成。

### 命令行授权与采样装配

功能实现2（GPT-6）从 `e0c441d` 依次提交 `c877c0f`、`d50b447`。`AgentPlatform.check` 核对已选能力，`channel` 只为启用的目标构造采样器。`Agent` 按固定能力顺序预览，先选卷后选卡，输入 `YES` 后按原输入或原名复核身份，再读取绑定码。`BindingStore.encode` 在兑换前用占位凭据排除已知超限，保存时以实际完整记录再验 64 KiB 和反解一致性。

Windows、pwsh、JDK 21 下，功能实现2以 `.\mvnw.cmd -o -B -ntp -pl agent/core` 加 `"-Dtest=AgentPlatformTest,ChannelCapabilitiesTest,TlsTest" test` 初次 2 项失败，修后 3/3。该基线尚无 `ChannelCapabilitiesTest`，只执行另两类。改用 `"-Dtest=AgentCliTest,AgentPlatformTest,TlsTest" test` 初次 5 项失败，修后 9/9，补测后 10/10。最后执行 `.\mvnw.cmd -o -B -ntp -pl agent/core test`，72 项通过、8 项发行包测试跳过。项目主理1（GPT-6 Codex）核对 17 份 XML 和源码。假平台与回环 HTTPS 覆盖 16 种授权组合、取消、同名异卡、201 后文件冲突和坏响应。`run` 收到 401 后停止，尚未验证真实平台启动、交互终端和 WSS 重连。

隔离候选 `5f447a8`（父 `b0f359f`、`d50b447`）相对首父只改 7 个核心文件，沿用首父的 `ChannelCapabilitiesTest`。`fca48c2` 仅供回环联调，中心与 `e37c109` 相同，采集端与 `5f447a8` 相同，共用同一份五项样例。该基线未接入两个平台的 `Main`，也未纳入后续 Linux 卷身份修复。

- [x] **核心命令行授权复验**　`code-review`（GPT-6）在 `5f447a8` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core test` 通过 80 项，8 项发行包测试默认跳过。`AgentCliTest` 7 项、`AgentPlatformTest` 2 项、`ChannelCapabilitiesTest` 3 项、`TlsTest` 1 项均执行。假交互与回环 HTTPS 验证 16 种能力、取消、身份变化、文件抢占和 401 停止。只构造一次的跨重连行为在此轮仅核查源码。

### 空白显示名和绑定失败检查

功能实现2（GPT-6）从 `d703d2d` 追加 `7ce4428`（树 `2790441`）。Windows、pwsh、JDK 21 下使用 `.\mvnw.cmd -o -B -ntp -pl agent/windows -am "-Dtest=AgentCliTest,WindowsNetworkTargetTest" "-Dsurefire.reportNameSuffix=space-green" test`。项目主理1核对 4 个文件和分阶段的 5 份 XML。

| 报告后缀 | 开发自测 |
|---|---|
| `cli-space-red` | 核心 9 项中 1 项失败，未在选择前拒绝空白名称。 |
| `win-space-red` | 核心 9 项通过，Windows 7 项中 1 项失败，候选表仍含空白名称。 |
| `space-green` | 核心 9 项、Windows 7 项全部通过，零跳过。 |

- [核心交互](#命令行授权与采样装配)与 [Windows 候选表](#网卡候选快照)拒绝仅含普通空格、不换行空格、窄不换行空格或混合空白的名称。核心交互同时拒绝替换字符。合成平台提供非法名称时，未读取选择、绑定码或发送兑换请求。合法中文名称保留首尾及内部空格，确认后仍按原名核验。
- 回环 HTTPS 两种失败情形各只收到一次请求。文件被抢先创建时保留已有内容，201 响应损坏时目标目录下没有 `binding.json`。后一个断言是覆盖性补测，补测前后生产行为一致。未枚举真实网卡或使用真实凭据。

- [x] **命令行复审跟进**　`code-review`（GPT-6 Codex）在 Windows、pwsh、JDK 21.0.9 对 `7ce4428` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/windows -am "-Dtest=AgentCliTest,WindowsNetworkTargetTest" "-Dsurefire.reportNameSuffix=qa7ce4428" test` 通过 16/16，零跳过。`git diff --check d703d2d..HEAD` 通过。项目主理1核对该后缀的两份 XML，核心交互 9 项、Windows 候选 7 项均执行。两条建议关闭。卷目标输入与显示名共用字符检查，空串选择系统卷，其他输入保留原样。这一部分按源码核对，未试真实特殊路径。

### 网卡候选快照

功能实现1（GPT-6）在 `0d40f51` 实现 `WindowsNetwork.candidates()` 和 `LinuxNetwork.candidates()`。Windows 在同一张接口表内按名称忽略大小写判重，包括过滤项，拒绝含控制或双向格式字符的名称。Linux 先筛选名称，再复用绑定时的目录与永久身份核验，不读取流量计数。两个平台都按原名保存身份，菜单编号规则见[本机选择与确认](docs/architecture.md#本机选择与确认)。

Windows、pwsh、JDK 21.0.9 下，功能实现1执行 `.\mvnw.cmd -o -B -ntp -fae -pl "agent/core,agent/windows,agent/linux" "-Dtest=*Network*Test" "-Dnodesight.localNetwork=false" test`，初次 3 项失败，修后 24 项通过、2 项实机跳过。项目主理1（GPT-6 Codex）核对差异与 XML。隔离候选 `b0f359f`（父 `1f82912`、`0d40f51`）相对首父仅增加两平台网卡实现与对应目标测试的改动，已交独立复审。本轮用合成表、桩和临时目录，未读取实际接口，原生调用、真实 sysfs 和命令行联调待验。

- [x] **网卡菜单候选复验**　`code-review`（GPT-6）在 `b0f359f` 验证 `.\mvnw.cmd -o -B -ntp -fae -pl "agent/core,agent/windows,agent/linux" "-Dtest=*Network*Test" "-Dnodesight.localNetwork=false" test` 通过 24 项，2 项实机跳过。覆盖同名过滤、快照独立、表释放和目录检查。只用了合成表、桩及临时目录，未读取真实接口。

### 网卡目标识别复审

- [x] **按保存记录识别网卡**　功能实现2（GPT-6）在 `6613953` 上追加 `0b4b10c`。定向自测首轮 Linux 2 项、Windows 3 项断言失败，扩测后 21 项通过、2 项跳过。三模块常规回归 104 项通过、15 项跳过。独立审查由 `code-review`（GPT-6）在 Windows、PowerShell 7、JDK 21.0.9 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows "-Dtest=*Network*Test" test` 通过 21 项，跳过 2 项。项目主理1核对树 `56029ec` 的五个 Java 文件和五份 XML。各轮不累加。

核心 5/5，Linux 目标 3/3，Windows 目标 5/5。原单次选卡测试各通过 4 项，两个 `localInterface` 分别因所在平台和未启用本机开关跳过。未枚举或读取本机网卡。

模拟输入覆盖[按记录识别](docs/architecture.md#采集目标识别)、失联恢复、拒绝异卡、实例变化时重建双向基准，以及单向失败不影响另一方向。原生结构布局仅静态核对。尚未验证真实枚举和资源释放、改名、热插拔、跨进程记录或上报。该结论不解除[卷身份阻断](#持久卷首审)。

### 系统卷重开测试入口

功能实现2（GPT-6）在 `0b4b10c` 上追加 `b666b97`，仅改 `LinuxDiskTest.java`。Windows 11、PowerShell 7、JDK 21 运行 `.\mvnw.cmd -o -B -ntp -pl agent/linux -am "-Dtest=DiskSamplerTest,LinuxDiskTest,LinuxVolumeSnapshotTest" test`。项目主理1核对提交树 `675a8b4` 与三份 XML，核心 3 项、Linux 合成 16 项通过，`systemVolume` 和 `persistentSystemVolume` 均因平台跳过。此提交没有修改卷身份判断，[持久卷首审](#持久卷首审)的结论仍有效。

### 持久卷首审

功能实现2（GPT-6）在 `6613953` 加入离线选卷和按记录重开。定向自测 24 项通过、2 项跳过，Windows 本机读盘专项 9/9，三模块常规回归 96 项通过、15 项跳过。

`code-review`（GPT-6 Codex）在 PowerShell 7、JDK 21.0.9 运行 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows "-Dnodesight.localDisk=true" clean verify`。项目主理1核对树 `2df0a2f` 与 XML，97 项通过、14 项跳过，其中磁盘 25 项通过、1 项跳过。Windows 实读系统卷并按保存记录重开。Linux 的文件系统 UUID、设备映射和换卷仅有模拟证据，未进行真实挂载、系统重启、跨进程凭据落盘或上报。

**首审未通过。** 以下两条均来自源码审查，首轮未跑对应反例。

- P2　锁定 A 后，若同一挂载点同时出现 A 和 B，`LinuxDisk.mount` 返回空值。`DiskSampler.sample` 在入口只拒绝本轮，移除 B 后可能继续读取 A。没有发现直接返回 B 容量的证据。该问题与[旧版跨卷拼接](#linux-卷容量复现)分开验证。
- P3　相同的短暂不可见发生在读取途中或末次复核时，可能被当作已确认换卷，导致原卷恢复后仍无数据。Windows 和 Linux 都需覆盖同一组时序。

### 叠挂与暂时不可见

功能实现2在 `5c2c496` 用合成挂载表复现。锁定 A，发现 A 与 B 同时挂在同一路径，再撤去 B，旧采样器错误地恢复了 A 的读数。修复后 `LinuxDisk.mount` 在筛选本地文件系统前检查同一路径的不同挂载编号。`DiskSampler` 保留已确认换卷的结论，按原目标重新打开才可恢复。未锁定时仍可重试。

实现者运行 `.\mvnw.cmd -o -B -ntp -fae -pl agent/core,agent/linux,agent/windows "-Dtest=*Disk*Test,LinuxVolumeSnapshotTest" test`，先有 1 项失败，修复后 25 项通过、2 项跳过。项目主理1核对提交树 `9563536`、源码和 XML。覆盖顺序颠倒、非本地覆盖、歧义拒绑、同一行重复和空表。未操作真实挂载。

**读取途中暂时失去身份。** 功能实现2（GPT-6）在 Windows、pwsh、JDK 21 上先复现两端第二次检查暂时读不到身份后，原卷再次可见仍无法恢复。修复 `f21829c`（树 `1258f19`）沿用上述定向命令，27 项通过，Windows 和 Linux 的系统卷实测各跳过 1 项。项目主理1核对五份 XML 和代码。合成用例覆盖 Linux 五个检查点、Windows 三个检查点的身份暂失、拒权和 I/O 错误。暂失后若先确认了 B，再看到 A 也不能恢复。

- [x] **双行叠挂与读取中暂失**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows "-Dtest=*Disk*Test,LinuxVolumeSnapshotTest" "-Dnodesight.localDisk=true" "-Dnodesight.localDiskTarget=true" test` 通过 28 项，跳过 2 项。项目主理1核对 `5dfc744`（树 `512acc9`）的两个父提交 `b666b97`、`f21829c` 和 5 份 XML。核心 3 项、Linux 18 项、Windows 7 项通过。`git diff --check b666b97..HEAD` 通过。

已锁定 A 时，合成挂载表中同路径的不同挂载编号会使采样器持续拒读，覆盖层类型和行序不影响结论。身份暂失、拒权和 I/O 错误后，同一 A 完整复核可恢复。暂失后先确认 B 再见 A，则保持缺失。Windows 系统卷实读、绑定目标与重开通过。Linux 的 `systemVolume` 和 `persistentSystemVolume` 因平台跳过，真实换挂和跨进程重开仍待验证。

### 单条异卷记录与文件系统 UUID

**非本地卷替换。** 功能实现2用合成挂载表复现。已锁定的 A（编号 35）被同路径唯一一条 NFS 记录（编号 37）替换，A 再出现后旧采样器错误地恢复了容量读数。`cf79f42` 在按记录重开时先用 `observeMount` 识别不受支持的替换卷，随后才允许访问目标路径。首次选择和绑定沿用 `mount` 过滤。测试核对打开、容量读取和关闭次数，原采样器持续缺失，未锁定的采样器可重新核验 A。实现者报告在 Windows、pwsh、JDK 21 上按[原三模块磁盘命令](#叠挂与暂时不可见)自测，初次失败 1 项，修后通过 28 项、跳过 2 项。

**UUID 与设备映射。** 功能实现2在 `cf79f42` 上追加 `aa07fd3`，仅修改 `LinuxDisk` 和 `LinuxVolumeSnapshotTest`。修复前，读容量前或读完后发现有效 UUID 已由 A 变为 B，映射核验失败却掩盖了这次变化。两个反例中，原卷重新出现后，已锁定的采样器都错误恢复了合成读数 100/80。

修复后，读取容量前先与绑定的 UUID 比较，读取后与本轮首次确认的 UUID 比较。发现不同的有效 UUID 时，前者不读容量，后者丢弃结果。即使映射查询会返回假或抛出异常，原采样器也持续报告 `TARGET_CHANGED`。同一 UUID 的映射暂失、拒权或未取得有效 UUID 时，允许下轮完整复核原目标。

实现者在 Windows、pwsh、JDK 21 运行 `.\mvnw.cmd -o -B -ntp -pl agent/linux -am "-Dtest=DiskSamplerTest,LinuxDiskTest,LinuxVolumeSnapshotTest" test`，修复前 2 项失败，修复后 25 项通过、1 项实机跳过。项目主理1核对树 `30db832` 与 XML，核心 3/3，Linux 磁盘 2 项通过、`systemVolume` 跳过，快照 20/20。此分支没有 `b666b97` 的第二个实机入口，不能把两份报告的跳过数混用。

**组合范围。** 项目主理1将 `5dfc744` 和 `aa07fd3` 合成 `e712922`（树 `59b7409`）。相对 `5dfc744` 仅修改 `LinuxDisk` 和 `LinuxVolumeSnapshotTest`，保留 Linux 持久卷实机入口。两份修改文件与 `aa07fd3` 逐一相同。尚无真实 Linux 换挂或设备映射故障的实测证据。

- [x] **单条非本地挂载和 UUID 变更**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 对 `e712922` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/linux -am "-Dtest=DiskSamplerTest,LinuxDiskTest,LinuxVolumeSnapshotTest" test` 通过 25 项，跳过 Linux 实机 2 项。项目主理1核对 XML，核心 3/3、Linux 磁盘 2 项通过且 2 项跳过、快照 20/20。已锁实例遇到同路径单条 NFS 时不打开外卷或读容量，读前或读后确认有效 UUID 不符时不受映射失败影响。使用合成输入，实际 `Proc` 对初选和重开的分流只做静态核查。

### 已读到新挂载编号后路径访问失败

**原 P2，`e712922`。** 已锁定编号 35 的 A。挂载表在同一路径只列出另一个受支持的本地 ext4 卷 B，编号为 37。`LinuxDisk.observeMount` 返回新记录，但 `Proc.current` 先访问路径和目录属性。若路径检查被拒、发生 I/O 错误或设备号不符，`DiskSampler.sample` 可能拿不到编号 37，仅将本次读数视为不可用。A 再次出现后，原采样器可能恢复采样。尚无证据表明已发布 B 的容量。

**合成复现与修复。** 功能实现2（GPT-6）在 `9ad1e28` 让 `LinuxVolumeSnapshotTest.Table` 仅替代文件和属性来源，实际经过 `Proc.current`、`descriptor` 及挂载表和描述符信息解析。修前两项测试均出现 A 恢复后误返 `100/80`。除了路径上的冲突，`fdinfo` 已给出不同 `mnt_id` 后属性读取失败也能触发问题。原 `PathStore` 直接组装身份，未经过这些检查。

`DiskSampler.Source.identity(expected)` 在入口传已锁身份，末检传本轮身份。Linux 在路径访问前比对完整挂载记录，在描述符属性读取前核对 `mnt_id`。测试覆盖五个路径检查阶段各遇拒权、I/O 异常或设备号不符，以及两个描述符检查阶段。按[恢复条件](docs/architecture.md#卷身份变化后的恢复条件)对照同编号暂失、首次末检失败、重新编号和重新打开后的行为，核对打开、读取和关闭次数。

Windows、pwsh、JDK 21.0.9 下，功能实现2执行 `.\mvnw.cmd -o -B -ntp -pl agent/linux -am "-Dtest=DiskSamplerTest,LinuxDiskTest,LinuxVolumeSnapshotTest" test`，修前 2 项失败，修后 29 项通过、2 项跳过。再执行 `.\mvnw.cmd -o -B -ntp -fae -pl agent/core,agent/linux,agent/windows "-Dtest=*Disk*Test,LinuxVolumeSnapshotTest" test`，35 项通过、3 项跳过。项目主理1（GPT-6 Codex）核对树 `6d794f8`、4 个变更文件和后一次 XML，核心 4 项、Linux 25 项、Windows 6 项通过。三项实机检查均未执行，未操作真实挂载。

- [x] **Linux 本地挂载编号变化**　`code-review`（GPT-6）在 `9ad1e28` 验证 `.\mvnw.cmd -o -B -ntp -fae -pl agent/core,agent/linux,agent/windows "-Dtest=*Disk*Test,LinuxVolumeSnapshotTest" test` 通过 35 项、3 项实机跳过。原路径和描述符属性失败掩盖换卷的 P2 已关闭。合成表从 35 切换至 37 时同时改变设备号和来源，纯编号差异只核对源码。真实内核、挂载和 udev 仍待验。

### 两平台卷身份核查

项目主理2（Google Gemini）核查 `e712922`，项目主理1（GPT-6 Codex）对照 `9ad1e28`。采纳[逐项判定和暂失恢复规则](docs/architecture.md#卷身份变化后的恢复条件)。最新版本已将不透明身份传给来源，并把普通挂载记录与描述符编号检查前移。以下是待复现的静态风险，本次核查不代替代码终审。

- Linux `parseTable` 先折叠重复行，可能把重复的异编号当成同编号暂失。验收须比较锁定 35 后观察 37、37 与观察 35、35 的后续行为，另用合成记录区分来源字段为空与整行截断。`snapshot` 读后先核对映射，失败时可能尚未查看挂载变化。该路径需与此前已读到冲突却被后续失败覆盖的情形分开验证。绑定目标的类型、挂载根和有效 inode 应先于 UUID 及映射核对。关闭失败不得掩盖已确认的冲突。
- 修复前 Windows `LOCAL.current` 将非固定、非可移动类型都当作暂失，在卷信息查询后才处理 GUID。核查时应对照类型未知与明确改为网络盘等情形，验证不同有效 GUID 后是否仍调用卷信息查询，以及成功取得的新序列号或文件系统名是否因另一字段缺失而丢失。原 `Probe.current` 直接给出完整目标，不能证明中间调用顺序。 [修复与自测记录](#windows-卷身份修复)。

### Windows 卷身份修复

功能实现1从 `9ad1e28` 起只改 `WindowsDisk` 和 `WindowsDiskTargetTest`，提交 `69ea0a6`。在 Windows、pwsh、JDK 21.0.9 下使用 `.\mvnw.cmd -o -B -ntp -pl agent/windows -am "-Dtest=DiskSamplerTest,WindowsDiskTest,WindowsDiskTargetTest" test`。修前 9 类冲突均能在原卷恢复后误读到合成容量 100/80。修后原 XML 中核心 4 项、卷身份 15 项、Windows 磁盘 2 项通过，系统卷实采 1 项跳过。主理1核对了提交、测试源码与这批报告，未另跑测试。

- 在入口、读取容量前和读后分别注入冲突。盘符类型变为网络盘、光驱或内存盘时停止查询。有效非零 GUID 改变时跳过卷信息调用。查询成功后，非零序列号和有效文件系统名分别比对，任一明确冲突都使已锁定实例持续缺失。用例逐项核对后续调用次数与重开行为。
- 类型未知、根目录暂时不可用或查询失败时不使用失败调用的输出。完整复核原卷后可恢复。首次完整采样前的失败不会锁定实例。绑定时复核两次，异常不带原始目标信息。
- 本轮用桩模拟系统调用。真实换盘、重新格式化和原生调用未验。

- [x] **Windows 盘符变化与卷信息失败**　`code-review`（GPT-6 Codex）在 Windows、pwsh、JDK 21.0.9 上对 `69ea0a6` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/windows -am "-Dtest=DiskSamplerTest,WindowsDiskTest,WindowsDiskTargetTest" "-Dsurefire.reportNameSuffix=qa69ea0a6" test` 通过 21 项，零失败、零错误，未启用的 `systemVolume` 跳过。`git diff --check 9ad1e28..HEAD` 通过。项目主理1核对树 `8dd3e6d` 与该后缀的三份 XML，核心 4/4、卷身份 15/15、Windows 磁盘 2 项通过、1 项跳过。

测试替换底层调用及错误码，实际执行 `Win32Probe` 的调用顺序和身份判定。9 类冲突与 9 类暂失均在入口、读前和读后检查，核对了截断后续调用、原卷恢复、首次未锁定和重新打开。每种情况的三个阶段在用例内循环，未另计为三项测试。原生容量缓冲的释放按源码核查。

隔离候选 `355b590`（树 `d211374`）在 `db6b617` 上汇合 `69ea0a6`，只改 `WindowsDisk` 和 `WindowsDiskTargetTest`，两个文件均与后者相同。核心、Linux、中心及契约均未变化。此时的复验结果分别来自两平台的修复分支。

**同序列号补测。** 功能实现1（GPT-6）从 `69ea0a6` 追加 `a21ea4e`，只改 `WindowsDiskTargetTest`。新增 `SAME_SERIAL_BAD_FS` 保持原 GUID 和无符号序列号 `0xffffffff`，卷信息查询成功且完整返回 `bad/name`。该名称不能保存为新目标，但足以判断它与原名不同。沿用入口、读前、读后三个阶段，分别核对当次丢值、原卷返回后仍缺失、重开及调用次数。

Windows、pwsh、JDK 21.0.9 下运行 `.\mvnw.cmd -o -B -ntp -pl agent/windows -am "-Dtest=DiskSamplerTest,WindowsDiskTest,WindowsDiskTargetTest" "-Dsurefire.reportNameSuffix=sameSerialFs" test`，开发自测首次通过 22 项，零失败、零错误。未启用系统卷实采，`systemVolume` 跳过。项目主理1核对了 `qa69ea0a6` 和 `sameSerialFs` 各三份 XML。新报告中核心 4 项、卷身份 16 项、Windows 磁盘 2 项通过，参数化冲突从 9 类增至 10 类。两轮结果不累加。候选 `8708c22` 的测试文件与 `a21ea4e` 一致，生产文件 `WindowsDisk` 与 `69ea0a6` 一致。

### Linux 挂载冲突与读后检查

功能实现2（GPT-6）从 `9ad1e28` 起只改 `LinuxDisk` 和 `LinuxVolumeSnapshotTest`。两步均在 Windows、pwsh、JDK 21 下使用 `.\mvnw.cmd -o -B -ntp -pl agent/linux -am "-Dtest=DiskSamplerTest,LinuxDiskTest,LinuxVolumeSnapshotTest" test`。两轮测试有重叠，分别记录。

| 提交 | 自测结果 | 核验重点 |
|---|---|---|
| `3043708` | 修前 4 项失败，修后 33 项通过、2 项跳过 | 已锁定 35 时，可信的 37 即使重复出现也判冲突。重复的 35、残缺记录而无其他冲突只影响当次读取。持久卷的文件系统、挂载根和有效 inode 不符时，在打开卷之前停止。 |
| `481ec5b` | 修前 2 项失败，修后 39 项通过、2 项跳过 | 单次容量读取后先核 UUID、描述符和挂载，再核设备映射，成功后仍做尾检。确认冲突后即使关闭失败也不续采。只有映射或关闭失败时，后续完整核验通过可以恢复。 |

项目主理1（GPT-6 Codex）核对树 `a77c4c7` 和现存 XML。核心 4 项、Linux 磁盘 2 项、快照 33 项通过，Linux 两个实机用例跳过。第一轮数量来自实现者交接。合成输入不能证明真实挂载、权限和 udev 行为。检查之间完全恢复且没有留下可见证据的切换无法据此判断。

- [x] **Linux 换卷证据与映射失败**　`code-review`（GPT-6 Codex）在 Windows、pwsh、JDK 21.0.9 对 `481ec5b` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/linux -am "-Dtest=DiskSamplerTest,LinuxDiskTest,LinuxVolumeSnapshotTest" "-Dsurefire.reportNameSuffix=qa481ec5b" test` 通过 39 项、跳过 2 项，零失败、零错误。`git diff --check 9ad1e28..HEAD` 通过。项目主理1只核对本次后缀的三份 XML，核心 4/4、快照 33/33、Linux 磁盘 2 项通过，`systemVolume` 和 `persistentSystemVolume` 因系统不符跳过。与开发自测不累加。

复验覆盖坏行后遇到可信新编号、来源为空的新挂载，以及读后映射或关闭失败与身份冲突同时出现的情况。原卷返回后，已确认换卷的采样器仍拒读。若短暂覆盖在两次检查之间完全消失，容量快照仍来自同一已打开的卷。原先混拼出的 100/20 未再出现。

隔离候选 `db6b617`（树 `ecf6bd1`）汇合 `94fd398` 与 `481ec5b`。两条开发线从 `b666b97` 分开，合并带入 6 个卷相关文件，包括此前已审的共享采样器和 Windows 暂失处理。两个 Windows 文件与 `f21829c` 相同。中心和契约未变。`69ea0a6` 的 Windows 增量另行复验。上述 39 项只覆盖 Linux 修复分支。

### 中心组合与双设备隔离

**展示与收包。** 功能实现1在 `5288a32` 合并 `f48473d` 与 `41bbb64`。项目主理1核对树 `584c148`、两个父提交和 XML。`DeviceRoutes` 与数值修复一致，其余生产文件与展示分支一致。唯一冲突文件 `MemoryIntegrationTest` 相对两个父提交分别只增 49 行和 53 行。实现者在 JDK 21.0.9 运行 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=MemoryIntegrationTest" test`，16 个不同用例全部通过，零跳过（原有 12 项、展示 2 项、原始数字 2 项）。本轮没有合入或运行 D06 长测，也未覆盖[后续发现的两处数值兼容问题](#数值兼容性复审)。

**五项指标自测。** 功能实现1在 `f48473d` 上追加 `0b21004`，仅改 `DeviceIsolationTest`。先复现历史错误断档未触发断言，修正后补验缺项、单向过期或错值、跨行拼接与第 7 点浮点精度。项目主理1核对树 `57e903d` 与 JDK 21.0.9 报告。`.\mvnw.cmd -o -B -ntp -pl center "-Dnodesight.d06=true" "-Dtest=DeviceIsolationTest" test` 首轮 2/2，无跳过。

两端计时前各确认一次心跳，A 已写入一个 CPU 样本。随后 60.001 秒内，A 的 120 次重复均收到 `DUPLICATE`，历史仍为一条且原点过期。B 的 12 个五项样本均收到 `ACCEPTED`，六条序列的当前值和历史均可查。双方各再确认 6 次心跳，丢点和丢弃均为 0，未观察到误超时。B 从发送前至回执及两条终端查询均返回的最大耗时上界为 31.259 毫秒。范围限同机回环 WSS 和合成数据，未含数值修复、实际采集进程及页面。

**合并和 D06 增量通过静态审查，中心候选未通过。** 项目主理1与 `code-review`（GPT-6 Codex）核对 `fe76976`（树 `19ca562`）。相对首个父提交 `5288a32` 仅改 `DeviceIsolationTest`，内容与第二个父提交 `0b21004` 一致。收包和展示的 16 项测试均保留。`DeviceRoutes` 沿用 `41bbb64`，仍有[两处数值兼容性阻断](#数值兼容性复审)。

`code-review` 确认 D06 逐点核对回执会话与序号、同设备六条实时序列、同会话同序号的历史行及连续性。反例包含跨行拼接、缺项、错值、异常断点、过期、超时和身份错配。`git diff --check 9851a94..HEAD` 通过。本轮未运行 Maven 或检查测试报告，没有新的耗时与延迟数据。

### 五项指标重启续写

功能实现1在 `fe76976` 上新增 `HostRestartTest`，提交 `47eb2dd`。此前 `OwnerConsoleTest.cpuHistoryShowsShortPauseAsGapAfterRestart` 在重开后只读历史。这次补测在同一 JVM 内正常关闭服务和注册表，再用同库和原凭据建立新会话。Windows、pwsh、JDK 21.0.9 运行 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=HostRestartTest" test`，首次通过 1/1，零跳过。项目主理1核对树 `7f2db10` 和 XML，测试套件耗时 3.288 秒，单个用例耗时 3.264 秒。

回环 HTTPS 和 WSS 使用 `metric-v2-full.json` 合成五项读数。重开后旧点完整保留，重连首拍后同一设备在线，CPU、内存、磁盘、接收速率、发送速率和 TCP 仍均为 `MISSING`。新会话从序号 1 开始，两点均收到对应的 `ACCEPTED`，`list` 中六路均 `FRESH`，读数与对应 `history` 行一致。两次会话的 `epoch` 均为 1，相邻接收间隔均不超过 10 秒，首个新点六个断点均为真，下一点均为假。未模拟强杀、真实采集端或跨进程重启。

### 中心组合独立复验

- [x] **中心收包、展示与重启续写**　`code-review`（GPT-6）在 Windows 11、pwsh、JDK 21.0.9 对 `e37c109` 验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dnodesight.d06=true" clean verify` 通过 148/148，首轮零失败、零错误、零跳过。项目主理1核对树 `df76431`、中心子树 `5885dd8` 和 17 份 XML。相对 `a46a67f` 仅新增 `47eb2dd` 的 `HostRestartTest`。其中 `MemoryIntegrationTest` 19 项包含 5 项原始数字测试，`HostRestartTest` 1 项耗时 0.857 秒，`DeviceIsolationTest` 2 项含 60 秒负载及可见性反例。以上均已计入 148 项。
- [x] **五项指标双设备隔离**　同轮启用 `nodesight.d06=true`，验证 `DeviceIsolationTest.d06DuplicateFloodKeepsBothDevicesOnlineAndEveryNormalPointVisible` 通过。测试文件与 `0b21004` 完全一致。整条用例耗时 66.117 秒，负载窗口 60.015 秒。计时前双方各确认一次心跳，A 的 CPU 原点已写入。窗口内各再确认 6 次心跳，全程各 7 次。

| 观测项 | 本次组合实测 |
|---|---|
| A 重复发送 | 间隔 497.548 至 502.462 毫秒。120 次均为 `DUPLICATE`，原点接收时间不变，历史仍为一条，CPU 如期变为 `STALE`。 |
| B 正常上报 | 间隔 4,988.000 至 5,007.112 毫秒。12 个五项样本均为 `ACCEPTED`，同设备实时六路均新鲜，历史会话与序号一致，连续且零丢点。 |
| B 逐点可见性 | 客户端发送前至收到回执、进程内 `list` 和 `history` 均返回，12 次最大耗时上界为 7.446 毫秒，向上取整到微秒。包含网络与查询耗时。 |
| 窗口结束 | 双方在线，健康统计未截断，待写、丢弃和存储错误均为 0。 |

[重启续写](#五项指标重启续写)在同一 JVM 内重开服务与数据库。终端读数来自合成数据和实际回环 WSS。本轮未测固定端口、进程重启、发行包、真实采集或页面。单次观测不能推断长期负载下的上界。

### 中心候选终审

- [x] **中心候选终审**　以 `code-review` 的[中心组合报告](#中心组合独立复验)为依据，验证 `e37c109 中心组合报告（17 份 XML）` 通过，148 项均执行，零失败、零错误、零跳过。项目主理1（GPT-6 Codex）与项目主理2（Google Gemini）同意将此中心版本用于 M1a-3b 五项联调。相对 `9851a94` 仅修改中心源码、测试和共享样例，共 16 个文件，未增加依赖。项目主理1核对联调基线 `fca48c2` 的中心子树 `5885dd8` 与样例 `43dd20d` 均与终审版一致。

两位主理复核了绑定声明与已实现能力取交集、越权整帧拒收、三个小数路径和未知扩展、九列事务迁移、六路独立新鲜度与断点，以及同库重开后续写。中心在一次事务内保存整帧，已有样本的去重与冲突判定包含全部已识别的数值和缺失原因。

本次批准范围限中心联调。另行核对[原文测试增量](#原始帧样例改写)、采集端两个平台、双发行包与文档。尚无完整运行包体积、长期常驻内存或持续写入负载的测量结论。`test` 保留 `9b1d416`，`master` 不变。

### 五项指标展示复审

- [x] **五项指标实时视图与历史**　功能实现1（GPT-6）在 `50d11ce` 上追加 `f48473d`。仅改中心三个生产文件和三个测试。首次运行 `MemoryIntegrationTest` 有 2 项断言失败，修后 14/14，扩展专项 17/17。中心自测通过 141 项，跳过 D06 长测。独立复审由 `code-review`（GPT-6）在 PowerShell 7、JDK 21.0.9 验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=MemoryIntegrationTest,DeviceRecoveryTest#d02Host*,OwnerConsoleTest" test` 通过 25/25，零跳过。项目主理1核对树 `12fa1ea` 与三份 XML，分别为 14、1、10 项。各轮结果不累加。

[终端展示](center/README.md#主机指标展示)增量通过。覆盖单向缺失与对向零值、权限子集、低序号不刷新、15 秒新鲜度和 24 小时留存边界。历史用例先写五点再重新打开数据库读取，核对跨授权、跨会话和超过 10 秒时断档，恰满 10 秒不断档。重开后未追加五项新点。本轮独立复审未跑全量、长测或发行包，[数值解析 P2](#五项指标接收首审)仍阻断交付。

### 发行包实时状态断言

功能实现2（GPT-6）在 `b666b97` 上追加 `9572a3c`，仅修改 `PackagedCpuTest.java`。原先在整段输出中分别找 `FRESH` 和 CPU 数值。合成测试复现四种误判，分别是只有内存新鲜、其他设备新鲜、设备编号前缀相同、状态和数值分属两行。此前单设备实测未观察到这些误判。

五处等待 CPU 新鲜的调用均传入目标编号。按行去掉末尾别名后，精确匹配同一设备的 `ACTIVE`、`ONLINE` 和 `metricStatus=FRESH`，要求两个时间可解析、CPU 百分比在 0 到 100 之间。项目主理1核对树 `40cc198`、五处调用及中心 `fe76976` 的 `list` 字段。实现者在 Windows、pwsh、JDK 21 运行 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dnodesight.packagedCpu=true" "-Dtest=PackagedCpuTest#cpuEvidence" test`，修复前 1 项失败，修复后 XML 1/1，零跳过。此次仅用合成文本，未启动双包。

- [x] **发行包 CPU 状态判断**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 上对 `9572a3c` 验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dnodesight.packagedCpu=true" "-Dtest=PackagedCpuTest#cpuEvidence+historyEvidence+jointEvidence+centerCloseEvidence" test` 通过 4/4，零跳过。项目主理1核对 XML，`cpuEvidence`、`historyEvidence`、`jointEvidence`、`centerCloseEvidence` 均为合成用例。时间字段只验能否解析，未实测新鲜度时限或进程退出。

项目主理1把 `9572a3c` 与五项采样 `9b81483` 合为本地联调基础 `40a3fac`。相比 `9b81483` 仅 `PackagedCpuTest.java` 变化，文件与独立复验版本一致。合并后尚未运行双包。

### 跨版本能力确认

项目主理2（Google Gemini）主导核查，项目主理1（GPT-6 Codex）对照 `9b1d416`、`9851a94` 和 `50d11ce` 确认[升级规则](contracts/README.md#升级时的能力确认)。旧版采集端分别声明 CPU 或 CPU 加可选内存。中心保留原登记，在认证时筛选已实现能力。若中心确认不足，采集端停报，不以部分匹配继续运行。无需改动 `DeviceStore` 或 `DeviceRegistry` 的能力筛选逻辑。

**旧采集端和原库升级通过。** `code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 上，分别在 `9b1d416`、`9851a94` 执行 `.\mvnw.cmd -o -B -ntp -pl center,agent/windows -am package "-DskipTests"`，在 `41bbb64` 仅构建中心。三次打包成功。两轮临时 Java 夹具通过。项目主理1核对三份工作树的版本、中心包和夹具断言，未复跑测试。

| 验证对象 | 升级前 | 同库、同址、同证书换为 `41bbb64` 后 |
|---|---|---|
| `9b1d416` Windows 采集端 | 本机文件无 `capabilities`，旧欢迎消息无 `metricCapabilities` | 仅确认 CPU，原目录重新运行可新增 CPU 历史。 |
| `9851a94` Windows 采集端 | 本机和旧中心均为 CPU 加内存 | 仍只确认这两项，原目录重新运行可新增联合历史。 |
| `9851a94` 合成客户端 | HTTPS 登记 `cpu,disk,future`，旧中心仅确认 CPU，未发指标 | 确认 `cpu,disk`，过滤 `future`。合成 CPU 加磁盘样本获 `ACCEPTED`。历史只有一条，正常退出后用 `CpuHistory` 核对磁盘两项字节值。 |

前两轮旧版绑定由受控输入经真实 HTTPS 完成。中心正常退出后升级，原设备编号和历史条数保留。分别在升级前后启动原版 Windows JAR，观察在线和对应指标新鲜，绑定文件逐字节不变。用原凭据分别发送未授权的磁盘、网卡、TCP 数值或缺失原因，两台设备各 6 种，全部以 1008 拒收，历史全文不变。

这两轮未验真人交互、原进程自动重连或新版采集端的停报和恢复，没有读取实际磁盘指标或选取网卡。授权专项通过不解除[数值兼容性阻断](#数值兼容性复审)。临时文件清理见[未完成事项](#未完成事项)。

### Windows 原目录升级与四项实采

`code-review`（GPT-6 Codex）在 Windows 上复用旧中心 `9851a94`、新中心和新版采集端 `8708c22` 的 JAR 与同级 `lib`，未重新构建。项目主理1核对两个提交及工作树，两个中心各 41 个依赖，Windows 采集端 5 个依赖，均与清单相符。命令行实测使用隔离交互终端、临时私有目录、临时证书和回环 HTTPS/WSS。读数来自本机 CPU、物理内存、系统卷和 TCP 表。未选择或枚举真实网卡。

初始整段命令被自动审批拒绝，改用私有临时目录。首次交互因未匹配提示末尾的空格而超时，尚未输入绑定码，旧中心正常退出。修正匹配后，在新的隔离环境完成下列过程。

| 步骤 | 观察结果 |
|---|---|
| 用新版采集端绑定旧中心 | 选卷时输入 `q` 退出 0，未生成绑定文件。原码仍可用。再次绑定时回车选择系统卷，核对四项预览、输入 `YES`，无回显输入绑定码，保存成功。 |
| 用 `run` 连接旧中心 | 采集端提示先升级中心，自行退出 1。该设备无心跳时间，历史样本数为 0，没有降级上报。未抓包统计连接次数。 |
| 保持原库、端口和证书升级中心 | 旧中心 `quit` 退出 0。启动新中心并用原目录重新执行 `run`。设备编号不变，绑定文件的内容和修改时间不变。设备在线，四项均为 `FRESH`，数值和有效时间与历史一致。网卡收发均为 `NOT_ENABLED`。 |
| 暂停约 1 秒再恢复 | 旧值四项均为 `STALE`，随后恢复 `FRESH`。旧点保留，同会话下一序号的采集时间距发出恢复命令前的计时点约 5.0047 秒。两点接收间隔不超过 10 秒，四项断点均为真。 |
| 撤销和退出 | 采集端退出 1，新中心 `quit` 退出 0。本轮相关进程和临时材料均已清理。 |

这次升级由测试主动重启采集端。原 `run` 在中心重启后自动重连的证据来自[进程内合成采集端](#启动入口与五项回环联调)。真实网卡、跨机访问和 Linux 主机仍待验。此前另两轮临时材料的状态见[未完成事项](#未完成事项)。

### 五项指标接收首审

功能实现1（GPT-6）在 `50d11ce` 接入五项能力，新增 `metric-v2-full.json`。自测初次 3 项断言失败，修正后 10/10，扩展后 12/12。`code-review`（GPT-6 Codex）在 PowerShell 7、JDK 21.0.9 运行 `.\mvnw.cmd -o -B -ntp -pl center clean verify`，通过 138 项，跳过 D06 长测。项目主理1核对树 `80a4da8` 和 XML，其中 `MemoryIntegrationTest` 12/12、`DeviceAccessIntegrationTest` 13/13、`HostMetricsTest` 5/5。真实回环 WSS 覆盖越权、保留键、半组、冲突及单向缺失，未验五项实时视图、双包和跨版授权。

**首审未通过。** 静态审查发现 `DeviceRoutes` 在范围检查前已将浮点输入转成双精度，`-1e-400` 可能被当作零速率。CPU 百分比也在转换后才判断上下界。首轮没有发送这些原始数字，不能以已有通过项代替复现。

### 数值边界复现与修复

功能实现1（本次未单独报告模型）按[小数范围与零值](contracts/README.md#小数范围与零值)直接替换共享样例中的原始数字。运行 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=MemoryIntegrationTest#d01Raw*" test`，首次 2 项中 1 项失败，`networkRxBytesPerSec=-1e-400` 收到 `ACCEPTED`。修复途中另发现极端指数可能触发 1011。

`41bbb64` 将十进制解析限定在 WSS 读取路径，验证 CPU、接收和发送速率的原始范围后才转双精度。读取数字时遇到非法指数走 1008，绑定解析不变。同命令自测 2/2。项目主理1核对树 `712b990` 与实现者的 `.\mvnw.cmd -o -B -ntp -pl center clean verify` 报告，140 项通过、1 项 D06 跳过，含两个原始数字用例。

两位主理同意先校验原始数值范围，再检查双精度转换结果，保留真实零和可表示的正次正规数。项目主理2核对的是旧版解析路径和设计，修复版以独立复验为准。

### 数值兼容性复审

**原负速率下溢通过，候选未通过。** `code-review`（GPT-6 Codex）在 Windows、pwsh、JDK 21.0.9 下运行 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=MemoryIntegrationTest,DeviceAccessIntegrationTest" test`。项目主理1核对 `41bbb64`（树 `712b990`）和 XML，分别通过 14、13 项，零跳过。真实回环 WSS 拒绝 14 组非法输入，关闭码为 1008，无新历史或提交。科学计数、正次正规数、常规零值等价和 `future=1e-400` 通过。

**两个新 P2 共用同一解析路径。** 审查者在 JShell 中用同版 Jackson 2.23.1 对比两版读法。`41bbb64` 对整帧浮点数使用 `BigDecimal`，在识别具体字段前就抛出 `NumberFormatException`。这次仅在解析器中复现。后续修复前，功能实现1通过 WSS 证实了两个 1008 关闭码。

- 未知可选字段 `future=1e999999999999999999999` 在旧版可忽略，新版提前失败。
- 已知 CPU 字段中的 `0e999999999999999999999` 和 `-0e-999999999999999999999` 在旧版按零读取，新版提前失败。

**原始 WSS 回归。** 功能实现1从 `fe76976` 开始，运行 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=MemoryIntegrationTest#d01Raw*" test`，首次 5 项中 2 项失败。未知字段的巨大指数和三项测量的巨大指数零值分别触发 1008。修复 `a46a67f` 后同命令 5/5。修改或省略未知扩展时原样本仍判重复，CPU 与网卡双向的真零落库为零。嵌套重复键、非法数字和整数位置的 `0e0` 仍拒收。

项目主理1核对 `a46a67f`（树 `d9ed92e`）的 3 个文件及 JDK 21.0.9 构建报告。生产代码只改 `DeviceRoutes`，测试端 `WebSocketPeer` 的失败提示补充关闭码。实现者运行 `.\mvnw.cmd -o -B -ntp -pl center clean verify`，146 项通过、1 项 D06 长测跳过。包含 `MemoryIntegrationTest` 19/19 和 `DeviceAccessIntegrationTest` 13/13，未跑双包。

- [x] **主机指标授权与收包**　`code-review`（GPT-6）在 Windows、pwsh、JDK 21.0.9 对 `a46a67f` 验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=MemoryIntegrationTest,DeviceAccessIntegrationTest" test` 通过 32/32，零跳过。项目主理1核对树 `d9ed92e` 及 XML，19 项内含 5 个 `d01Raw` 用例，另有 13 项接入集成测试。两项数值兼容 P2 均关闭。此次未跑 D06、重启或双包。

1. [未知扩展](contracts/README.md#兼容性检查)含巨大指数时可接收。改成嵌套同名字段或省略后仍判重复，回执保持四个字段，历史仍为原点，转义后的 CPU 键保留 42.5。依据为真实回环 WSS、历史查询和源码，未直接扫描日志或原始库文件。
2. [小数范围与零值](contracts/README.md#小数范围与零值)按直接字段路径解释。CPU 和网卡收发速率的巨大指数正负零均与普通零等价。非零下溢、溢出、CPU 精确越界、整数位置的 `0e0`、重复键和非法语法仍以 1008 拒收。首次心跳内部写入失败仍为 1011。

`e37c109` 只新增 `HostRestartTest`，`DeviceRoutes` 与 `MemoryIntegrationTest` 均与数值复验版一致。今后新增浮点测量须同步登记[收帧路径](docs/architecture.md#后续三项能力)，核对非零小数的实际入库值。

### 原始帧样例改写

功能实现1（GPT-6）提交 `398ea9e`，相对 `e37c109` 只改 `MemoryIntegrationTest`。`replaceOnce` 在发送前检查待改原文恰好出现一次。`number` 连同字段名、原值和分隔符一起定位，保留原始数字写法。接收速率在样例中本来就是零，不能用替换后仍然为零来证明已替换。新增内存用例验证空白变化导致零命中、重复命中均触发断言，唯一命中时允许零换零。

- [x] **原始帧测试的替换检查**　`code-review`（GPT-6）在 `398ea9e` 验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=MemoryIntegrationTest#d01Raw*" test` 通过 6/6，零跳过。5 项真实回环 WSS 和 1 项内存断言检查均执行。项目主理1核对 XML，测试增量未改生产或样例，不与原 148 项相加。

Windows、pwsh、JDK 21.0.9 下，功能实现1执行 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=MemoryIntegrationTest#d01Raw*" test`，6/6 通过，零跳过，耗时 4.254 秒。项目主理1（GPT-6 Codex）核对树 `a5fe775`、样例原文和 XML。包含 5 项原有回环测试与 1 项新增内存检查，未改生产代码或共享样例，未复跑全量、长测或发行包。

- [x] **中心指标持久化**　功能实现1（GPT-6）在 `7d3984f` 增加同帧磁盘、网卡收发和 TCP 存取。`HostMetricsTest` 首次因旧库缺少九列失败，修后 4/4 通过。`code-review`（GPT-6 Codex）在独立工作树用 Windows、PowerShell 7、JDK 21.0.9 验证 `.\mvnw.cmd -o -B -ntp -pl center clean verify` 通过 132 项，唯一跳过的是 D06 长测。`HostMetricsTest` 4 项和 `CpuHistoryTest` 14 项均包含在内。项目主理1按提交和树 `fdc5ceb` 核对了报告。与 `9851a94` 相比只有四个存储层文件改动，未接入授权、收包或展示。

`7d3984f` 的单元测试用删列模拟旧库。分别验证缺少主机九列、缺少授权编号和内存列、仅缺内存列时的升级。迁移和重开后旧值保留，新增可选项不补零。单向计数重置、极值、单字段变更冲突保留首帧、写入失败回滚与重试均有覆盖。样本在恰满 24 小时时仍可查，超过 1 纳秒后清理，重开后拒绝重放。此处故障由写入触发器引发。启动时的索引冲突由 `7c1280c` 另行验证。

### 启动迁移失败与重试

- [x] **启动迁移失败回滚**　功能实现1在 `7c1280c` 只新增一项测试，中心生产代码与 `7d3984f` 一致。`code-review`（本次未单独报告模型）在 PowerShell 7、JDK 21.0.9 验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=HostMetricsTest" test` 通过 5/5，无跳过。项目主理1核对了树 `bf4ff16` 与 XML，新增用例实际执行 0.614 秒。

1. **故障位置。** 在模拟旧库中用同名表阻止创建 `cpu_expiry` 索引。异常明确指向该名称。按启动事务的执行顺序，此时已经加完九列并创建了 `cpu_history` 索引。
2. **撤除故障前。** 独立连接查到九列和 `cpu_history` 均不存在，清理水位、冲突和重放计数仍各为 1。此时未直接读取原样本。
3. **重试和再开后。** 两条原记录完整相等，包括 CPU 零值、内存可用量零值和授权编号 1、5。原帧重发均判重复，清理过的序号仍被拒绝，重放计数依次为 2、3，冲突计数仍为 1。未直接查询两项索引的重建结果。

本次仅覆盖启动事务中建索引失败。强制终止恢复和 D06 双设备负载另验。

### 早期 CPU 库直接升级

- [x] **历史库直接升级**　`code-review`（本次未单独报告模型）在 PowerShell 7、JDK 21.0.9 为早期开发版 `b616d75` 打包，验证 `.\mvnw.cmd -o -B -ntp -pl center -am package "-DskipTests"` 通过。另用 JDK 源文件模式启动三个独立 JVM，依次用旧版建库、`7d3984f` 直接升级、同一新版再次打开，三个阶段均通过。每次核对 `CpuHistory` 来自对应 JAR。新版复用已有 JAR 和依赖。只通过存储接口写入，SQL 仅用于读取和核对。

1. 旧版以固定时钟写入三个点。序号 1 超过 24 小时 1 纳秒后清理，保留序号 2 的 CPU 读数 12.25 和序号 3 的 `NO_INTERVAL`。此时表有 8 列，清理水位、冲突和重放计数各为 1。
2. 新版首次打开后表有 21 列。两个旧点的 `epoch` 均为 1，内存三列与主机九列均为 `NULL`。采集和接收时间保留纳秒，最新序号为 3，最近有效序号为 2。仅变更接收时间或重发原缺失点均判重复，同键改值判冲突。即使用新的接收时间重发序号 1，仍判重放。
3. 再开后仍为 21 列，原有样本未改，清理水位为 1，冲突和重放计数各为 2。

本次使用历史版本创建的临时库。没有连接用户数据库、启动网络服务或模拟异常停机。终端预览 `9b1d416` 和开发版 `9851a94` 分别已有授权编号和内存列，本次未用它们的发行包建库。

### 采样工作位与网卡计数

功能实现2（GPT-6）提交 `32e8570`、`ebf85b1`。`code-review`（GPT-6 Codex）在 Windows、PowerShell 7 和 JDK 21.0.9 的独立工作树复验。项目主理1核对了 `ebf85b1` 的树 `d8b96c1` 和三个模块的 XML。以下结果来自同一次运行。

- [x] **采样任务被拒绝后的恢复**　验证 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows clean verify` 通过 88 项，跳过发行包 7 项和实机 8 项。包含 `SamplingIsolationTest` 11/11。功能实现2先复现投递被拒后工作位仍占用，修后验证原异常上抛、可再次投递和单工作位互斥。此项只证明工作位可复用，不保证连接层自动重试。
- [x] **独立网卡速率采样**　同轮验证 `NetworkSamplerTest` 通过 5 项。Windows 和 Linux 各通过 4 项合成用例，各跳过 1 项实机用例。覆盖无符号计数、单向倒退或缺失、无效间隔和目标变化。仅限单次明确选卡，未接入绑定和上报。

未选择实机网卡。Windows 原生结构偏移由审查者按 SDK 独立核对，Linux 读取路径由源码和模拟输入核对。两次观察间若设备被替换后所有可见标识都恢复，当前实现可能无法识别。

## M1a-3a 组合复验

`1148907` 由 `c0c35bc` 与 `480c75b` 合成。相对 `ffca29c` 共 39 个文件，相对 `c0c35bc` 的 15 个文件与 `47c6049..480c75b` 的变更一致。`code-review`（GPT-6 Codex）在 Windows、PowerShell 7 和 JDK 21.0.9 首次运行以下两组命令均通过。

- [x] **磁盘与 TCP 本机验证**　验证 `.\mvnw.cmd -o -B -ntp "-Dnodesight.localCpu=true" "-Dnodesight.localMemory=true" "-Dnodesight.localDisk=true" "-Dnodesight.localTcp=true" clean verify` 通过 206 项。跳过 10 项，包括 D06 长测 1 项、发行包 7 项、Linux 实机 2 项。Windows 四类测试 14 项均通过，含 CPU、内存、系统卷和 TCP 本机只读。采样隔离 10 项及 Linux 卷快照 9 项也计入全量。
- [x] **组合后发行包回归**　验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=PackagedCpuTest" "-Dnodesight.packagedCpu=true" "-Dnodesight.packagedMemory=true" test` 通过 7 项，零跳过。4 项为中心与 Windows 双包 CPU／内存回归，3 项使用模拟输入。磁盘与 TCP 尚未接入上报。

**Linux 卷容量一致性**　[跨卷拼接 P2](#linux-卷容量复现) 在离线组件范围关闭。复核旧报告及新快照测试，稳定卷、持续换卷、临时覆盖、打开时已换卷、身份不符、读取失败、数值边界和描述符回收均有合成证据。平台调用约定只做了源码核对。Linux 的 `systemVolume` 和 `localTables` 未在实机运行。

**复用与限制**　中心子树仍为 `7e2f5002`，沿用[中心专项与 D06](#m1a-3a-首轮复验)和[双包健康观测](#d05-双包恢复观测)，本轮未重跑。中心、Windows、Linux 的 JAR 清单分别匹配 41、5、5 个运行库。两端共享核心包内容一致，JNA 5.17.0 仅在平台模块引入。真实挂载变更、运行时裁剪及页面仍待验。

## M1a-3a 首轮复验

**联合候选未通过。** `code-review`（GPT-6 Codex）在 Windows、PowerShell 7、JDK 21.0.9 复验 `7bc9a9d`。采集端 `47c6049` 的普通轮可能丢弃按时完成的结果。原有测试未模拟连接线程稍晚取值，见[采样与心跳隔离](docs/architecture.md#采样与心跳隔离)。本轮未跑联合双包，采集端单独复验的结果只适用于原组合。

**采样端复现与修复**　`47c6049` 单独开启本机 CPU 和内存后，三模块构建 44 项通过、7 项跳过，发行包专项 7 项通过，均未覆盖迟取。功能实现2（GPT-6）在 Windows、JDK 21 用 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=SamplingIsolationTest" test` 复现读取在第 1,499 毫秒完成、第 1,500 毫秒取值却报缺失。修复 `d85e3a8` 后同组 6 项通过。随后补测慢基准、异常和断线，先复现空唤醒、异常逃逸和空队列断线漏检，再提交 `5555bd4`。实现者自测采样隔离、内存上报和会话共 26 项通过，三模块默认构建 48 项通过、9 项跳过。

- [x] **中心健康终端**　功能实现1（GPT-6）提交 `9db4f6c`。在联合候选上验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dnodesight.d06=true" "-Dtest=DeviceIsolationTest,CenterHealthTest,MetricHealthTest,OwnerConsoleTest#d05*,NodeSightCenterTest#d04OnlyOneProcess*,DeviceRecoveryTest#d05*,CpuInboxTest#d05*+d03Close*,DeviceServerTest#d01FullAndExpired*,DeviceAccessIntegrationTest#cpuBusy*+cpuContract*+d03FirstHeartbeat*" test` 通过 17 项，零跳过。覆盖真实写锁、控制队列积压、恢复期和会话计数、新提交时间、60 秒边界、1,024 条上限与未知项降级。另以临时证书启动实际中心 JAR，在回环环境依次执行 `help`、`health`、`quit`，进程正常退出。仅覆盖 [D05](docs/requirements.md#91-m1a--设备和数据) 的本机终端部分。

**构建与 D06**　`.\mvnw.cmd -o -B -ntp "-Dnodesight.localCpu=true" "-Dnodesight.localMemory=true" clean verify` 通过 172 项，跳过双设备长测 1 项和发行包测试 7 项。上述中心专项另行执行了长测，与全量结果有重叠。两条回环 WSS 使用合成样本，计时前两端各确认一次心跳，A 首点已入库。随后 60.001 秒内双方各再确认 6 次心跳，A 重发 120 次，B 的 12 个联合样本全部可查。B 从发送前到收到回执并完成进程内 `list` 和 `history` 查询的最大耗时上界为 15.884 毫秒。`health` 中的处理延迟只计中心收帧至写线程完成处理。未验证浏览器、跨机及长期负载。

## 中心健康与采样联合复验

`c0c35bc` 汇合 `ffca29c`、中心 `9db4f6c` 和采集端 `5555bd4`。相对 `7bc9a9d` 仅变更 4 个采集端 Java 文件。中心子树均为 `7e2f5002`，沿用[首轮复验](#m1a-3a-首轮复验)中 D05、D06 专项和中心 JAR 的证据，本轮未重跑长测。此候选不含磁盘或 TCP。

- [x] **采样与心跳隔离**　`code-review`（GPT-6 Codex）在 Windows、JDK 21.0.9 验证 `.\mvnw.cmd -o -B -ntp "-Dnodesight.localCpu=true" "-Dnodesight.localMemory=true" clean verify` 通过 178 项，跳过 D06 长测 1 项及发行包 7 项。含采样隔离 10 项，覆盖按时完成后在第 1,500 或 1,501 毫秒取值、到期未发布、恰满预算、暂停与换代、慢基准重试、通知与空队列断线、读取异常和中断退出。采样 P2、P3 均已关闭。迟取保留原 UTC 由源码确认。
- [x] **采样隔离后双包回归**　同轮验证 `.\mvnw.cmd -o -B -ntp -pl agent/core "-Dtest=PackagedCpuTest" "-Dnodesight.packagedCpu=true" "-Dnodesight.packagedMemory=true" test` 通过 7 项，无跳过，报告用时 84.96 秒。实际双包 4 项覆盖短暂停、联合采样、首次写失败恢复与重启撤销，另有 3 项模拟测试。两组均首跑通过。

**第一批终审**　项目主理1（GPT-6 Codex）与项目主理2（Google Gemini）分别核对 `c0c35bc`、树 `f3612ff`、源码及复验报告，同意将中心健康和采样隔离作为后续 `dev` 组合基础。本次审查不覆盖磁盘与 TCP，未提前合入。队满并发交错只做了静态复核，未验证不可中断的实机故障或长期唤醒开销。

### D05 双包恢复观测

- [x] **双包健康状态切换**　`code-review` 复用 `c0c35bc` 的中心和 Windows 采集端 JAR，在私有临时证书、本机回环和隔离终端下交互绑定一台 CPU 设备，单轮验证 `health` 通过。未重新构建或运行 Maven，此项不计入前述 7 个发行包测试。

设备首次在线且已有有效样本后，受控停止采集端。中心的连接、在线、待确认计数均为 0。中心正常退出，以原库和原端口启动，在 30 秒确认期内用原绑定重新启动采集端。[三次快照](center/README.md#单设备重启示例)记录了待确认、心跳在线、首个新点提交的区别。旧历史保留，新会话首点 `sequence=1`、`gap=true`。撤销后采集端退出码为 1，中心两次正常退出码均为 0，临时资源已清理。本轮未验证原进程自动重连、恰满 30 秒或页面行为。

## 磁盘与 TCP 离线复验

功能实现2（GPT-6）在 `47c6049` 上新增磁盘 `ef4571d` 和 TCP `4fcc76b`，共 12 个 Java 源码与测试文件。尚未接入命令、绑定、调度、持久化或上报。`code-review`（GPT-6 Codex）在 Windows、JDK 21.0.9 执行 `.\mvnw.cmd -o -B -ntp -pl agent/core,agent/linux,agent/windows "-Dnodesight.localDisk=true" "-Dnodesight.localTcp=true" clean verify`，58 项通过、11 项跳过。其中磁盘和 TCP 六个测试类合计 16 项通过、2 项 Linux 实机用例跳过。Windows 只读系统卷和双栈表均成功返回，未独立比对数值。TCP 离线组件通过，磁盘仅 Windows 限定范围通过。未验真实换卷、配额、拒权和系统调用卡死。

- [x] **Linux TCP 坏行识别**　功能实现2先复现正确记录与一条队列字段损坏的记录被计为两个连接，再以 `817dd89` 修复。`code-review` 在 Windows、JDK 21.0.9 验证 `.\mvnw.cmd -o -B -ntp -pl agent/linux -am "-Dtest=TcpSamplerTest,LinuxTcpTest" test` 通过 7 项，跳过 Linux 实机 `localTables`。合成测试含两栈共 42 组坏行混入，整表按无效处理，合法的 `TIME_WAIT`、`LISTEN`、变宽时钟和可变尾部样例均通过。数字列仅核对格式，不检查数值上限和可选尾部含义。P3 关闭。

### Linux 卷容量复现

功能实现2（GPT-6）基于 `817dd89` 在 `fix/linux-volume-snapshot` 引入包内查询依赖，保留原容量组合和身份复核逻辑。Windows、JDK 21 下执行 `.\mvnw.cmd -o -B -ntp -pl agent/linux -am "-Dtest=DiskSamplerTest,LinuxVolumeSnapshotTest" test`，核心 3 项通过，Linux 2 项通过、1 项断言失败，无错误或跳过。项目主理1核对了未提交差异、测试输入和 Surefire 报告。

测试经过 `DiskSampler.sample` 和 `LinuxDisk.capacity`。稳定卷 A 返回总量 100、可用 80，持续切换到 B 时报告缺失。仅在查询可用量期间换成 B、终检前恢复 A 时，`d02TemporaryReplacementCannotMixVolumes` 得到 A 的总量 100 与 B 的可用量 20。修复后只能接受完整的 A 或缺失。此处用合成数据模拟路径变化，未操作真实挂载。

项目主理2（Google Gemini）提出[短时打开目录并读取一次容量](docs/technology-selection.md#linux-卷容量读取)，项目主理1采纳。功能实现2将改动限制在 `agent/linux`，保留共享采样接口和 Windows 卷 GUID 读取路径。`480c75b` 在相同命令下通过 12 项，其中 9 项为 [Linux 快照测试](agent/linux/src/test/java/io/github/llyyyq/nodesight/agent/linux/LinuxVolumeSnapshotTest.java)。临时切换用例另行断言路径可见值确为 20，打开时就指向 B 的用例要求容量读取次数为 0。实现者在 Windows 执行 Linux 模块及其依赖的离线构建，58 项通过、9 项跳过。系统调用由测试替身模拟。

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
- Linux x86-64 glibc 验收覆盖 [卷容量与裁剪运行时](docs/technology-selection.md#linux-卷容量读取)及双栈连接计数。用隔离测试卷核对同卷容量、覆盖挂载、卸载后回落、拒权、资源释放和加载失败降级。记录内核、文件系统及实际运行模块，不把 Windows 上的合成测试计为 Linux 实机通过。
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
