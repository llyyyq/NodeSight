# NodeSight

NodeSight 是面向个人开发者的分布式系统监控与应用网络诊断平台。用一台 Windows 开发机和一台 Linux 服务器，就能把应用连接、代理记录、服务监听和资源变化放在一起核对。

**当前进度**　Windows 同机终端可用 [Java 管理中心](center/README.md#启动本机中心)绑定设备，查看 CPU、历史和暂停恢复后的断点。开发版可在绑定时[选择上报内存](agent/README.md#可选的内存采集)，旧绑定仍只上报 CPU。在中心终端输入 `health` 可[查看中心连接、积压和延迟](center/README.md#查看中心健康)。中心只监听本机回环地址。Linux 已有独立发行包，实机采集与文件权限待验。详见[联合上报复验](MEMORY.md#联合上报独立复验)和[产品需求 v0.5](docs/requirements.md)。

## 从这里开始

准备 JDK 21，在仓库根目录构建。Windows 上用 PowerShell 7 执行 `.\mvnw.cmd clean verify`，Linux 和 macOS 执行 `./mvnw clean verify`。首次运行需要联网。详见[环境配置、版本自检和测试](center/README.md)。

使用 AI 学习或修改本项目时，请让助手先读取仓库根目录的 [AGENTS.md](AGENTS.md)，再按任务选取上下文。

| 我想做什么 | 去哪里看 |
|---|---|
| 理解 Java 中心、两端采集程序和页面怎样协作 | [架构与数据流](docs/architecture.md) |
| 查看首版技术选型、体积实测和性能目标 | [技术选型文档](docs/technology-selection.md) |
| 核对一条消息由谁发送，哪些字段能离开本机 | [跨端契约](contracts/README.md) |
| 写代码、补测试、处理错误 | [编码规范](docs/coding-standards.md) |
| 增加文档、提交或合并变更 | [协作与文档规范](CONTRIBUTING.md) |

## 首版能解决什么问题

开发工具访问自建服务超时时，在 Windows 本机选择应用和远端预设服务，重试一次。Java 管理中心协调本次检查，Linux 采集端只检查已授权的服务。本机对照两端结果并保留证据缺口。没有服务器时，仍可独立排查应用是否连接预期代理。

| 阶段 | 交付目标 | 当前进展与验收 |
|---|---|---|
| M1a | 两端接入、心跳、实时指标、24 小时历史与中心健康 | 开发中。Windows 同机 CPU 与内存已联调。终端支持 `health`。[磁盘与 TCP](MEMORY.md#m1a-3a-组合复验) 仅有离线读取，上报、网卡速率、网页与跨机联调待完成。[设备与数据验收](docs/requirements.md#91-m1a--设备和数据) |
| M1b | 持续高 CPU 告警、本机进程与 TCP 诊断、单条代理记录、复测与脱敏导出 | 规划中。[告警和本机排障验收](docs/requirements.md#92-m1b--告警和本机排障) |
| M1c | 跨设备联合诊断、部分结果与超时处理 | 规划中。[联合诊断验收](docs/requirements.md#93-m1c--联合诊断) |

**体验终端预览**　先按[启动本机中心](center/README.md#启动本机中心)配置证书，再打开第二个终端，按[采集端说明](agent/README.md)执行绑定和启动。可按[手测步骤](agent/README.md#windows-终端手测)检查暂停、历史断档、重连与撤销。各模块职责见[项目架构](docs/architecture.md#仓库布局)，实现入口和待办分别见[任务索引](knowledge/README.md)和[共享记忆](MEMORY.md)。

首版可用 Linux 虚拟机验收，不要求购买云服务器、更改 Clash 或开启 TUN。后续逐步增加进程与流量分析、业务 JVM 监控、自有站点测试和可选代理规则管理。Java 负责后端，C++ 按需用于原生采集与部分网络核心。

## 需求导航

- [产品目标与使用场景](docs/requirements.md#1-产品目标与使用场景)
- [交付范围与产品分工](docs/requirements.md#2-交付范围与产品分工)
- [联合诊断](docs/requirements.md#5-联合诊断)
- [独立本机诊断](docs/requirements.md#6-windows-本机应用诊断)
- [分阶段验收用例](docs/requirements.md#9-验收用例)
