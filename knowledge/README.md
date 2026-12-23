# NodeSight 知识地图

先在表里找你遇到的现象。**看行为**点需求，**找负责人和数据流**点设计，**准备改动**看代码入口和验收编号。

当前处于设计阶段。带“规划”的名称是未来的 Java 包或构建单元，尚无业务源码。已有文件可以直接点击。目录约定见[仓库布局](../docs/architecture.md#仓库布局)。

## 从问题出发

| 我想知道 | 需求 | 设计 | 代码入口 | 验收 |
|---|---|---|---|---|
| 绑定后为什么不能上报？如何撤销？ | [首次接入](../docs/requirements.md#31-首次接入) | [授权关系](../contracts/README.md#身份与会话) | 规划 `center.device` | [D01、D04](../docs/requirements.md#91-m1a--设备和数据) |
| 显示在线，曲线却断了，谁判断超时？ | [设备状态](../docs/requirements.md#32-打开总览能区分谁失去了联系) | [会话切换](../docs/architecture.md#设备与会话) | 规划 `center.device`、`agent/core` | [D02、D03](../docs/requirements.md#91-m1a--设备和数据) |
| 指标为何去重，采样缺口怎么处理？ | [采集口径](../docs/requirements.md#41-从主机曲线看到故障发生时的状态) | [消息身份](../contracts/README.md#指标样本) | 规划 `center.telemetry` · [指标样例](../contracts/examples/metric-v1.json) | [D03、D06](../docs/requirements.md#91-m1a--设备和数据) |
| 怎么判断是管理中心自己变慢了？ | [中心健康](../docs/requirements.md#32-打开总览能区分谁失去了联系) | [观测对象](../docs/architecture.md#指标与告警) | 规划 `center.health`、`web/console` | [D05](../docs/requirements.md#91-m1a--设备和数据) |
| CPU 缺一个采样点，告警会消失吗？ | [告警窗口](../docs/requirements.md#42-只用一条规则把一次告警处理完整) | [告警状态](../docs/architecture.md#指标与告警) | 规划 `center.alert` | [E01、E02、E03](../docs/requirements.md#92-m1b--告警和本机排障) |
| 多个同名进程，哪一个在联网？ | [应用实例](../docs/requirements.md#62-哪些进程属于本次观察) | [平台采集](../docs/architecture.md#采集与本机证据) | 规划 `agent/windows` | [A01、A02、A03、A04、A05、A06](../docs/requirements.md#92-m1b--告警和本机排障) |
| 连接了代理入口，能证明转发成功吗？ | [代理证据](../docs/requirements.md#65-可选的代理证据) | [本机证据](../docs/architecture.md#采集与本机证据) | 规划 `agent/windows` | [B01、B02、B03、B04、B06a、B07](../docs/requirements.md#92-m1b--告警和本机排障) |
| 复测和导出时，什么会离开电脑？ | [保留范围](../docs/requirements.md#72-哪些信息会离开设备) | [页面隔离](../docs/architecture.md#页面与访问) | 规划 `web/local`、`agent/windows` | [C01、C02、C03、C04](../docs/requirements.md#92-m1b--告警和本机排障) |
| 联合诊断超时，已经采到的结果怎么办？ | [部分完成](../docs/requirements.md#52-不完整的诊断也要有用) | [任务编排](../docs/architecture.md#联合诊断) | 规划 `center.diagnosis`、`agent/linux`、`agent/windows` | [F01、F02、F03、F06](../docs/requirements.md#93-m1c--联合诊断) |
| 谁阻止远程检查未授权端口？ | [任务发起](../docs/requirements.md#51-从-windows-发起一次服务检查) | [端侧复核](../contracts/README.md#联合任务) · [发行包隔离](../docs/architecture.md#采集与本机证据) | 规划 `agent/linux`、`center.diagnosis` | [F04、F05](../docs/requirements.md#93-m1c--联合诊断) |
| 什么时候支持跨行合并代理日志？ | [后续阶段](../docs/requirements.md#8-后续版本与最终目标) | [本机边界](../docs/architecture.md#采集与本机证据) | 规划 `agent/windows` | [B05、B06b](../docs/requirements.md#94-m2--延续原有日志验收) |

## 两条阅读路线

- **从指标到告警**　[CPU 样例](../contracts/examples/metric-v1.json) → [中心去重与消费](../docs/architecture.md#指标与告警) → [触发和恢复](../docs/requirements.md#42-只用一条规则把一次告警处理完整)。心跳、指标新鲜度和告警各有自己的状态。
- **从本机到服务器**　[用户重试](../docs/requirements.md#1-产品目标与使用场景) → [任务许可](../contracts/README.md#联合任务) → [远端结果回到本机](../docs/architecture.md#联合诊断) → [用户确认](../docs/requirements.md#7-复测报告与数据边界)。任务完成、服务监听和业务恢复分别查看。

## 维护入口

[文档放哪里](../CONTRIBUTING.md#一件事只在一处定义) · [怎样写代码](../docs/coding-standards.md) · [格式配置](../.editorconfig) · [导航检查源码](../tools/check-docs.mjs)

新增、移动或删除业务入口时，在同一变更里更新对应行。首份实现落地就把该项规划名替换成可点击的相对链接，保留其他尚未实现的项。只收录模块入口，局部细节留给模块和测试。
