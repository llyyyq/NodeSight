# NodeSight 共享记忆

## 当前进度

M1a 正在集成设备接入与身份认证。功能实现1负责授权、管理入口、重启恢复及测试，功能实现2负责加密接入、连接清理及联调测试。项目主理1维护全局架构和文档。`code-review` 负责独立审查、集成构建和回归验证，两位主理依据证据终审。

## 未完成事项

- [ ] **绑定与认证**　同名设备相互独立，绑定码十分钟失效且只能消费一次。拒绝无效凭证，暂停保留心跳，撤销关闭连接并拒绝重连。重启后权限仍生效，曾上报设备有 30 秒重新确认期。参照 [D01–D05 的设备接入部分](docs/requirements.md#91-m1a--设备和数据)。
- [ ] **首条联调路径**　按[架构计划](docs/architecture.md#当前取舍)验证绑定、上报一个指标、中心展示、断开后重连。参照 [D01、D02、D03](docs/requirements.md#91-m1a--设备和数据)，另验指标过期、重连不补传、历史缺口、重复及乱序样本。完成后由两位主理评估是否提测。
- [ ] **所有者访问与操作记录**　M1a 开放远程管理前，验证所有者登录及越权拒绝。按[访问和停止](docs/requirements.md#73-访问和停止)记录时间、设备代号、操作类型和结果，核对[保留与清除](docs/requirements.md#72-哪些信息会离开设备)，不得记录凭据。当前本机终端依赖操作系统权限。

## 会话试点验证记录

本次试点只覆盖 [D02、D03](docs/requirements.md#91-m1a--设备和数据) 的会话部分。各场景独立运行。中心正常，同一设备的新会话 B 已通过认证并取代 A，中心在第 0 秒收到 B 最后一次有效心跳。依据见[设备状态](docs/requirements.md#32-打开总览能区分谁失去了联系)和[会话契约](contracts/README.md#身份与会话)。

- [x] **旧连接断开**　第 10 秒才收到 A 的断开回调，当前会话仍为 B，设备不因 A 断开而掉线。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d03LateDisconnectLeavesReplacementOnline" test` 通过。
- [x] **旧心跳迟到**　第 20 秒收到 A 的心跳，B 的最后心跳时间不变，第 30 秒仍显示“上报超时”。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d03LateHeartbeatCannotPostponeTimeout" test` 通过。
- [x] **超时边界**　B 未再发心跳，29 秒 999 毫秒时仍在线，恰好第 30 秒显示“上报超时”。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d02TimesOutAtExactlyThirtySeconds" test` 通过。
- [x] **独立复现**　无聊天历史的 AI 从 `46aa436` 的全新副本出发，仅凭仓库说明找到实现和测试，分别运行以上三条命令，各通过 1 项。另验证 `.\mvnw.cmd clean verify` 通过。

## 延期事项

- 两端采集程序接入前，核对本机授权确认、凭证保存和暂停后停止新上报。开放远程访问前补齐部署证书和按来源限流。
- 双端联调前补齐[双端契约测试](contracts/README.md#兼容性检查)。联调时记录发行包体积、常驻内存、CPU 和上报延迟的实测基线。
- M1b 实现 CPU 告警前，明确[窗口对齐与同一时段多点取舍](knowledge/README.md#选取上下文)。
- 并行开发或频繁改需求导致规格冲突、跨模块变更难以追踪时，再选一个功能评估 OpenSpec。Superpowers 可由开发者自行选用。

## 长期约定

- 项目主理1维护项目总览、架构决策、契约、文档、分工和进度。方案定稿前两位主理交流备选设计和取舍，按阶段共同终审。实现者编写代码与测试并自测，`code-review` 独立审查和复跑验证。主理只核对证据，不编写代码或测试，不复跑测试。
- 保持系统小而精巧、性能好。增加常驻组件或依赖时，说明收益并按[性能预算](docs/technology-selection.md#性能预算)比较前后开销。
- [项目架构](docs/architecture.md#当前取舍)以 Java 中心为主。[跨模块约束](AGENTS.md#跨模块约束)包括本机诊断数据边界及设备授权。
- 按[工程分工与审查](CONTRIBUTING.md#工程分工与审查)执行，交接时标明当前负责人和待审事项。清单只记录约定，实际工作范围以当前用户指令为准。
- 按 [dev → test → master](CONTRIBUTING.md#一次变更如何交付) 交付。两位主理共同决定提测时机。用户明确确认对应的 `test` 版本实测通过后，才能经 PR 合入 `master`。
