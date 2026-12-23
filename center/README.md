# NodeSight Center

当前交付 Java 管理中心的构建和命令行入口。运行 `--version` 输出构建版本后退出。此阶段不监听端口、不访问数据库，也没有接入设备。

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
- 测试报告位于 `center/target/surefire-reports/`。命令行测试验证开发版本、用法和错误处理。[设备会话试点](../MEMORY.md#未完成事项)仍待开发。

## 更新构建工具

[Apache Maven Wrapper](https://maven.apache.org/tools/wrapper/) 采用 3.3.4 的 `only-script` 模式。Windows 启动脚本使用 `pwsh` 和 PowerShell 7 的目录链接 API。升级时保留这两处适配，更新发行包 URL 和 SHA-256，核对 Unix 启动脚本的可执行位并在空缓存复测。上游[许可证](../.mvn/wrapper/LICENSE)和[声明](../.mvn/wrapper/NOTICE)随脚本保留。
