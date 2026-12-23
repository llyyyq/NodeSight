# NodeSight 共享记忆

## 当前进度

M1a 设备接入候选 `4b75189` 已通过 `code-review` 独立复审。范围仅限 Java 中心、受控本机终端和回环 HTTPS/WSS。两位主理的终审结论随交接提交记录。下一步是采集端上报首个指标并在中心展示，暂不提测。

## 未完成事项

- [ ] **首条联调路径**　按[架构计划](docs/architecture.md#当前取舍)验证绑定、上报一个指标、中心展示、断开后重连。参照 [D01、D02、D03](docs/requirements.md#91-m1a--设备和数据)，另验指标过期、重连不补传、历史缺口、重复及乱序样本。完成后由两位主理评估是否提测。
- [ ] **所有者访问与操作记录**　M1a 开放远程管理前，验证所有者登录及越权拒绝。按[访问和停止](docs/requirements.md#73-访问和停止)记录时间、设备代号、操作类型和结果，核对[保留与清除](docs/requirements.md#72-哪些信息会离开设备)，不得记录凭据。当前本机终端依赖操作系统权限。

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
- 两端采集程序接入前，核对本机授权确认、凭证保存和暂停后停止新上报。开放远程访问前补齐部署证书和按来源限流。
- 双端联调前补齐[双端契约测试](contracts/README.md#兼容性检查)。联调时记录发行包体积、常驻内存、CPU 和上报延迟的实测基线。
- M1b 实现 CPU 告警前，明确[窗口对齐与同一时段多点取舍](knowledge/README.md#选取上下文)。
- 并行开发或频繁改需求导致规格冲突、跨模块变更难以追踪时，再选一个功能评估 OpenSpec。Superpowers 可由开发者自行选用。

## 长期约定

- 项目主理1维护项目总览、架构决策、契约、文档、分工和进度。方案定稿前两位主理交流备选设计和取舍，按阶段共同终审。与主理2交流不限定回复长度或推理强度。实现者编写代码与测试并自测，`code-review` 独立审查和复跑验证。主理只核对证据，不编写代码或测试，不复跑测试。
- 给功能实现1、功能实现2 和 `code-review` 派发或转交任务时，直接使用已有会话，沿用用户各自设定的模型和思考等级。
- 保持系统小而精巧、性能好。增加常驻组件或依赖时，说明收益并按[性能预算](docs/technology-selection.md#性能预算)比较前后开销。
- [项目架构](docs/architecture.md#当前取舍)以 Java 中心为主。[跨模块约束](AGENTS.md#跨模块约束)包括本机诊断数据边界及设备授权。
- 按[工程分工与审查](CONTRIBUTING.md#工程分工与审查)执行，交接时标明当前负责人和待审事项。清单只记录约定，实际工作范围以当前用户指令为准。执行者完成后通知下一位。项目主理2完成任务或遇到阻塞时，主动把结论发回项目主理1的会话。主会话派发后结束，收到通知再继续，不轮询。
- 按 [dev → test → master](CONTRIBUTING.md#一次变更如何交付) 交付。两位主理共同决定提测时机。用户明确确认对应的 `test` 版本实测通过后，才能经 PR 合入 `master`。
