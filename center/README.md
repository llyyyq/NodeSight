# NodeSight Center

当前交付命令行自检和[心跳与会话隔离](#心跳与会话隔离)逻辑。运行 `--version` 输出构建版本后退出。会话试点通过单元测试运行，不监听端口、不访问数据库，也没有接入真实设备。

## 构建与运行

以下命令均从仓库根目录执行。推荐 JDK 21，编译目标为 Java 21。首次运行 [Maven Wrapper](../.mvn/wrapper/maven-wrapper.properties) 时需要从 Maven Central 下载并校验 Maven 3.9.11，随后获取构建插件和 JUnit 依赖。本机无需另装 Maven 或 Node.js 来构建 Java 模块。

### Windows

使用 PowerShell 7。下方的运行命令通过 `JAVA_HOME` 查找 Java。若该变量未设置或指向旧版 JDK，先在当前终端执行 `$env:JAVA_HOME = Read-Host '请输入 JDK 21 根目录'`，输入含有 `bin\javac.exe` 的目录。此设置在关闭终端后失效。

```powershell
.\mvnw.cmd --version
.\mvnw.cmd clean verify
& (Join-Path $env:JAVA_HOME 'bin\java.exe') -jar .\center\target\nodesight-center.jar --version
```

### Linux 与 macOS

将 `JAVA_HOME` 指向 JDK 21。首次下载需要 `unzip`，还需 `sha256sum` 或 `shasum` 进行校验。缺少 `unzip` 时 Wrapper 会改为下载 tar.gz，导致校验值与锁定的 ZIP 发行包不符。安装 `unzip` 后重试，保留校验配置。

```sh
./mvnw --version
./mvnw clean verify
"$JAVA_HOME/bin/java" -jar center/target/nodesight-center.jar --version
```

第一条命令应显示 Maven 3.9.11 和 Java 21 或更高版本。构建通过后，最后一条应打印 `NodeSight Center` 和[父工程](../pom.xml)中的版本，退出码为 0。直接从 IDE 运行类时没有 JAR 清单，显示 `dev`。去掉最后一条命令的 `--version` 会打印用法并以 0 退出。将它换成 `--unknown` 会向标准错误输出用法，退出码为 2。运行后立即在 PowerShell 中查看 `$LASTEXITCODE`，在 Linux 或 macOS 终端中用 `echo $?`。

## 开发与验证

- [中心构建文件](pom.xml)配置可执行 JAR 的入口与版本。当前只有测试依赖。
- [命令行入口](src/main/java/io/github/llyyyq/nodesight/center/NodeSightCenter.java)和[对应测试](src/test/java/io/github/llyyyq/nodesight/center/NodeSightCenterTest.java)使用平行的包路径。只跑中心测试可执行 `.\mvnw.cmd -pl center test` 或 `./mvnw -pl center test`。
- 测试报告位于 `center/target/surefire-reports/`。命令行测试验证开发版本、用法和错误处理。

## 心跳与会话隔离

[会话管理](src/main/java/io/github/llyyyq/nodesight/center/device/DeviceSessions.java)接收已认证的设备编号，为每次连接签发新的会话标识。接入层应将返回的会话绑定到该连接，处理心跳和断开时传回原会话。若回调到达时按设备编号重新查找当前会话，旧事件就可能被误认成新事件。

[心跳判定](src/main/java/io/github/llyyyq/nodesight/center/device/Heartbeat.java)按中心接收时刻计算。以下是内存中的判定结果，页面还需另行考虑授权与中心可用性。

| 条件 | 状态 |
|---|---|
| 从未收到有效心跳 | `WAITING_FOR_HEARTBEAT` |
| 最后一次有效心跳未满 30 秒，来自当前会话 | `ONLINE` |
| 最后一次有效心跳未满 30 秒，原连接已断开或被替换 | `WAITING_FOR_HEARTBEAT` |
| 最后一次有效心跳已满 30 秒 | `REPORT_TIMEOUT` |

从仓库根目录运行以下命令。每条命令单独执行一个[会话交互测试](src/test/java/io/github/llyyyq/nodesight/center/device/DeviceSessionsTest.java)，预期各通过 1 项。测试控制时间推进，无需等待 30 秒。Linux 或 macOS 将 `.\mvnw.cmd` 换成 `./mvnw`。

```powershell
# D03 旧连接在第 10 秒断开，新连接仍在线
.\mvnw.cmd -pl center "-Dtest=DeviceSessionsTest#d03LateDisconnectLeavesReplacementOnline" test

# D03 旧心跳在第 20 秒到达，新连接仍在第 30 秒超时
.\mvnw.cmd -pl center "-Dtest=DeviceSessionsTest#d03LateHeartbeatCannotPostponeTimeout" test

# D02 第 29.999 秒在线，恰好第 30 秒超时
.\mvnw.cmd -pl center "-Dtest=DeviceSessionsTest#d02TimesOutAtExactlyThirtySeconds" test
```

[时间边界测试](src/test/java/io/github/llyyyq/nodesight/center/device/HeartbeatTest.java)还覆盖纳秒计数回绕。试点仅涉及 [D02、D03](../docs/requirements.md#91-m1a--设备和数据) 中的会话逻辑，指标新鲜度、历史缺口和去重等仍需联调。

## 更新构建工具

[Apache Maven Wrapper](https://maven.apache.org/tools/wrapper/) 采用 3.3.4 的 `only-script` 模式。Windows 启动脚本使用 `pwsh` 和 PowerShell 7 的目录链接 API。升级时保留这两处适配，更新发行包 URL 和 SHA-256，核对 Unix 启动脚本的可执行位并在空缓存复测。上游[许可证](../.mvn/wrapper/LICENSE)和[声明](../.mvn/wrapper/NOTICE)随脚本保留。
