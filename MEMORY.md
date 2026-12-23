# NodeSight 共享记忆

## 当前进度

M1a 正在实现设备接入与身份认证。功能实现1负责编写绑定、授权和本机管理入口及其测试，功能实现2负责编写安全接入、构建配置和跨模块联调测试。项目主理1维护架构和契约，组织集成验收，交 `code-review` 审查后与项目主理2共同终审。

## 未完成事项

- [ ] **绑定与认证**　同名设备相互独立，绑定码十分钟失效且只能消费一次。拒绝无效凭证，暂停保留心跳，撤销关闭连接并拒绝重连。重启后权限仍生效。参照 [D01、D03、D04](docs/requirements.md#91-m1a--设备和数据)。
- [ ] **首条联调路径**　按[架构计划](docs/architecture.md#当前取舍)验证绑定、上报一个指标、中心展示、断开后重连。参照 [D01、D02、D03](docs/requirements.md#91-m1a--设备和数据)，另验指标过期、重连不补传、历史缺口、重复及乱序样本。完成后由两位主理评估是否提测。

## 会话试点验证记录

本次试点只覆盖 [D02、D03](docs/requirements.md#91-m1a--设备和数据) 的会话部分。各场景独立运行。中心正常，同一设备的新会话 B 已通过认证并取代 A，中心在第 0 秒收到 B 最后一次有效心跳。依据见[设备状态](docs/requirements.md#32-打开总览能区分谁失去了联系)和[会话契约](contracts/README.md#身份与会话)。

- [x] **旧连接断开**　第 10 秒才收到 A 的断开回调，当前会话仍为 B，设备不因 A 断开而掉线。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d03LateDisconnectLeavesReplacementOnline" test` 通过。
- [x] **旧心跳迟到**　第 20 秒收到 A 的心跳，B 的最后心跳时间不变，第 30 秒仍显示“上报超时”。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d03LateHeartbeatCannotPostponeTimeout" test` 通过。
- [x] **超时边界**　B 未再发心跳，29 秒 999 毫秒时仍在线，恰好第 30 秒显示“上报超时”。验证 `.\mvnw.cmd -o -B -ntp -pl center "-Dtest=DeviceSessionsTest#d02TimesOutAtExactlyThirtySeconds" test` 通过。
- [x] **独立复现**　无聊天历史的 AI 从 `46aa436` 的全新副本出发，仅凭仓库说明找到实现和测试，分别运行以上三条命令，各通过 1 项。另验证 `.\mvnw.cmd clean verify` 通过。

## 延期事项

- 实现设备撤销时明确会话表的回收时机，覆盖撤销与重连并发。普通断开仍需保留最后心跳。接入真实连接时，补测旧回调执行中发生换代的特定线程顺序。
- M1a 首次联调前固定依赖版本，补齐[双端契约测试](contracts/README.md#兼容性检查)。联调时记录发行包体积、常驻内存、CPU 和上报延迟的实测基线。
- M1b 实现 CPU 告警前，明确[窗口对齐与同一时段多点取舍](knowledge/README.md#选取上下文)。
- 并行开发或频繁改需求导致规格冲突、跨模块变更难以追踪时，再选一个功能评估 OpenSpec。Superpowers 可由开发者自行选用。

## 长期约定

- 两位主理负责架构、文档和验收。项目主理1负责日常协调，集中请项目主理2评估关键取舍及共同终审。所有代码和测试由两位实现者编写。
- 保持系统小而精巧、性能好。增加常驻组件或依赖时，说明收益并按[性能预算](docs/technology-selection.md#性能预算)比较前后开销。
- [项目架构](docs/architecture.md#当前取舍)以 Java 中心为主。[跨模块约束](AGENTS.md#跨模块约束)包括本机诊断数据边界及设备授权。
- 按[工程分工与审查](CONTRIBUTING.md#工程分工与审查)执行，交接时标明当前负责人和待审事项。清单只记录约定，实际工作范围以当前用户指令为准。
- 按 [dev → test → master](CONTRIBUTING.md#一次变更如何交付) 交付。两位主理共同决定提测时机。用户明确确认对应的 `test` 版本实测通过后，才能经 PR 合入 `master`。
