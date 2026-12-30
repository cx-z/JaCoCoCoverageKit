# JaCoCoCoverageKit

**简体中文** | [English](README.md)

**CodeCoverageHub 的 Android 覆盖率采集 SDK、构建工具与 JaCoCo 分析 helper。**

本项目是 [CodeCoverageHub](https://github.com/cx-z/CodeCoverageHub) 的组成部分。当前面向 Android 内部 Coverage Debug 包的主进程，采集并持久化 JaCoCo exec 数据，由用户主动上传到 [CodeCoverageServer](https://github.com/cx-z/CodeCoverageServer)，再由服务端分析并关联 GitLab MR 变更。

主要面向 Kotlin 应用，也兼容 Java，适用于内部调试包的真机测试与人工测试。SDK 保存运行证据并由用户主动上传，服务端负责增量覆盖率与报告；本仓库提供配套的 JaCoCo 分析工具。

SDK 版本为 **0.1.2**。runtime AAR 使用该项目版本；JaCoCo、AGP 和其他依赖各自独立版本管理。源码可获取不代表已有远程 AAR 发布或服务部署，使用时按组件文档构建并固定兼容版本。

AAR、源码包及 SHA-256 校验清单见 [GitHub Releases](https://github.com/cx-z/JaCoCoCoverageKit/releases)。0.1.2 的源码范围协议与兼容要求见[变更记录](CHANGELOG.md)，跨启动合并仍保持关闭。

## 与 Hub 和服务端的关系

| 项目 | 职责 |
| --- | --- |
| [CodeCoverageHub](https://github.com/cx-z/CodeCoverageHub) | 平台架构、仓库导航与整体接入流程 |
| JaCoCoCoverageKit（本仓库） | 构建身份与分析材料导出、Android 本地采集和上传、JaCoCo helper |
| [CodeCoverageServer](https://github.com/cx-z/CodeCoverageServer) | 项目登记、Cycle / Build / Run 接收、可信引擎分派、分析、历史映射和报告 |
| [GitLabCoverageExtension](https://github.com/cx-z/GitLabCoverageExtension) | 可选的 MR diff 展示，从服务端读取结果 |
| [LLVMCoverageKit](https://github.com/cx-z/LLVMCoverageKit) | 另一移动端采集组件 |

```mermaid
flowchart LR
    Build["构建工具 + Gradle exporter"] -->|"注册 Build 与分析材料"| Server["CodeCoverageServer"]
    Runtime["Android runtime AAR"] -->|"主动上传 exec Run"| Server
    Server --> Helper["匹配的 JaCoCo helper"]
    Helper --> Server
    Server --> Web["Web 报告"]
    Server --> Extension["GitLabCoverageExtension"]
```

SDK 不计算 MR diff 或历史覆盖继承。服务端按已登记项目选择分析引擎，并独立分析每个 Build。Android 与 iOS 共用服务地址、Cycle 页面和浏览器扩展，但每个业务项目仍需登记、安装有效分析依赖并上传真实数据。

## 仓库内组件

| 入口 | 用途 |
| --- | --- |
| [build_tool/README.md](build_tool/README.md) | `prepare → build → register`、构建上下文与分发校验 |
| [gradle/coverage.init.gradle](gradle/coverage.init.gradle) | 可选的 Coverage Debug exporter，通过公开 AGP API 导出分析材料并注入运行时 |
| [runtime/README.md](runtime/README.md) | 独立 AAR、快照队列、接收凭据与原生控制台 |
| [helper/README.md](helper/README.md) | 锁定的 JaCoCo 引擎、安装验证与服务端分析包 |
| [verification/README.md](verification/README.md) | 验证工具及其证明范围 |

## 接入前准备

1. 按 [服务端部署指引](https://github.com/cx-z/CodeCoverageServer/blob/main/README.zh-CN.md) 部署兼容服务，登记 Android 业务项目，并准备 GitLab 与业务源码的读取权限。
2. 按 runtime / helper 文档准备匹配的 JDK、Gradle、AGP 和 Android SDK。当前 runtime 文档指定 AGP 8.10.1、JDK 21 和 SDK 35；宿主完整工具链以所选版本的构建说明为准。
3. 构建独立 runtime AAR 和 helper 安装目录，并在服务端配置有效的 Android 分析引擎。安装缺失或身份校验失败时，应明确显示不可用。
4. 在 Web `/cycles/` 提交已登记项目的 MR，取得 `cycle_id`。

构建工具复用服务端 Python 分析与校验模块，可用 `COVERAGE_SERVER_ROOT` 指定 CodeCoverageServer 源码位置。服务端可用 `COVERAGE_ANDROID_SDK_ROOT` 指定本 SDK 源码位置。两者的相对配置分别以配置所属仓库根目录为基准；也支持绝对路径，无需依赖特定父目录名称。

用于真实浏览器验证的 `COVERAGE_EXTENSION_ROOT` 相对本 SDK 仓库根目录解析。宿主 App 不需要打包服务端或插件源码。服务端所需 JDK、helper 来源材料及安装身份要求见 helper 文档与 [Android 协议](https://github.com/cx-z/CodeCoverageServer/blob/main/docs/android_protocol.md)。

## 从源码构建运行时与分析工具

使用文档对应的工具链：JDK 21、Gradle 8.13、AGP 8.10.1 和 Android SDK 35。本仓库不包含 Gradle Wrapper，需要提供已安装的 Gradle 可执行文件。先为 Gradle 配置 Android SDK，再从本仓库根目录执行：

```bash
JAVA_HOME=/absolute/jdk-21 /absolute/gradle-8.13/bin/gradle -p runtime assembleDebug
JAVA_HOME=/absolute/jdk-21 /absolute/gradle-8.13/bin/gradle -p helper installDist
```

预期产物：

- `runtime/build/outputs/aar/coverage-runtime-debug.aar`：供 `coverage_android prepare/build` 使用。
- `helper/build/install/android-coverage-helper/`：包含 `engine.json`、锁定的 Jar 和上游来源的 helper 安装目录，作为构建工具的 `--helper` 参数。

helper 构建会核对依赖与引擎身份；不要修改依赖摘要或生成清单来绕过不匹配。按 [helper 文档](helper/README.md) 保留源码与安装材料，在注册真实 Build 前配置并验证服务端的匹配安装。产出这些文件不等于发布 AAR、部署服务或验证宿主 APK。

## 构建与测试流程

1. 固定干净的业务源码提交，为完整 Debug variant 创建私有构建上下文。标准 `debug` 和带 flavor 的完整名称可按构建文档选择。
2. 使用彼此不同的 `COVERAGE_PACKAGING_TOKEN` 与 `COVERAGE_RUN_UPLOAD_TOKEN` 提供构建和上传权限；不要通过命令行参数传递 Token。
3. 按构建说明执行 `prepare → build → register`。从本仓库根目录可使用以下命令入口查看参数：

   ```bash
   PYTHONPATH=build_tool python3 -m coverage_android --help
   ```

4. `build` 和 `register` 使用匹配的进程级 `JAVA_HOME`；helper 的 `--java` 参数不能替代 Gradle 或 apksigner 的 Java 配置。
5. 仅分发注册与产物校验成功的 APK。注册重试使用同一份冻结产物，重新构建需要新的构建上下文。
6. 在宿主 Debug 菜单提供控制台入口，执行测试后主动上传，并在服务端查看该 Cycle 的成功分析结果。

控制台入口由宿主提供，页面与采集逻辑由 SDK 维护：

```java
CoverageRuntime.install(application).openConsole(activity);
```

具体类型引用与运行时初始化方式见 runtime 文档。可选 exporter 只在 Coverage Debug 注入 AAR 与 metadata；普通 Debug 和 Release 不应携带它们。

## 采集、上传与分析边界

- 启动及生命周期快照在本地执行；只有明确的上传、健康检查或探测操作联网。
- 只恢复、统计、上传和退役当前包 Cycle；其他 Cycle 保留并忽略，同 Cycle 旧 Build 保留原身份可上传。上传接收凭据必须通过完整校验，失败或未知响应保留相应数据。
- 当前仅支持主进程；Native、Release / R8、动态代码和 IPC 不在支持范围内。客户端跨启动 exec 合并因引擎内部内存保护待重新完成设备验收，当前默认关闭且不可由包合同或公开开关越过；继续逐份原始 gzip 上传。不自动后台上传。
- 服务端仅在同一 Build 内合并匹配的原始 class / exec；历史继承需独立的源码及编译证据。部分指令命中的行保留未完全覆盖语义。
- 引擎使用固定的 `jacoco-0.8.16-asm-bounds-v1` 派生核心及完整性清单，设备 agent 保持上游 0.8.16。来源、预算与复现说明见 helper 文档。
- Android 原始输入与完成证据的保留规则由服务端维护，LLVM compaction 不能授权 Android 删除。容量需计入分析输出和历史证据，不能只计算 exec 字节。

## 接入完成检查

- 服务端已登记正确项目，且 Android 分析引擎有效；`/health` 可达本身不足以证明接入成功。
- 已验证测试 APK 的 Cycle / Build / variant 与预期一致。
- 执行测试后产生待上传数据，显式上传得到有效接收凭据。
- 服务端完成分析并显示适用报告；如安装插件，MR diff 展示同一服务的结果。

源码测试、设备生命周期验证、SDK 发布与真实服务启用是不同事项。构建成功不能证明突然断电安全、设备资源预算或所有宿主兼容性。

## 开发与问题定位

从本仓库根目录运行构建工具单元测试：

```bash
PYTHONPATH=build_tool python3 -m unittest discover -s build_tool/tests -q
```

runtime 的 `assembleDebug`、`testDebugUnitTest`、`lintDebug` 和 helper 验证按各自 README 执行。运行配置、凭证、构建上下文和验证产物保持在 Git 之外。

Android 构建、采集或 helper 问题提交到 [本仓库 Issues](https://github.com/cx-z/JaCoCoCoverageKit/issues)；服务端登记、协议或报告问题见 [CodeCoverageServer](https://github.com/cx-z/CodeCoverageServer)。整体接入导航见 [Hub 指南](https://github.com/cx-z/CodeCoverageHub/blob/main/docs/getting-started.md)。

## 许可

本仓库自有内容采用 [Apache License 2.0](LICENSE)。第三方依赖及其派生组件保留各自的许可证与声明，本仓库许可证不替代这些条款。
