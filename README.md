# 通用机械：紧凑产线

**Mekanism: Compact Production Lines (MCPL)** — Minecraft 1.21.1 NeoForge 开发工程。

当前只有构建环境、模组元数据和空的加载入口，没有注册方块、物品、配方、界面或产线逻辑。工程独立于相邻的旧 mekcf 源码和恢复工程。

## 环境与依赖

- JDK 21
- Gradle 8.8，由项目 Wrapper 提供
- NeoForge 21.1.200
- ModDevGradle 2.0.140
- Mekanism 和 Mekanism Generators 1.21.1-10.7.19.85
- 技术模组 ID：`mcpl`；Java 包名：`cn.mcpl`

依赖版本固定为本工作区已验证的开发基线，集中配置于 `gradle.properties`。使用 Mojang 官方映射，不配置 Parchment。JEI、Extras、mekmm 等第三方依赖暂不加入。

## 构建

在此目录执行 PowerShell：

```powershell
$env:JAVA_HOME = 'D:\Eclipse Adoptium\jdk-21.0.12.8-hotspot'
.\gradlew.bat build
```

其他电脑请将 `JAVA_HOME` 指向自己的 JDK 21。当前电脑默认 Java 为 25，因此需要选择上述 JDK 21。构建脚本不包含本机绝对路径。

Linux 或 macOS 使用 JDK 21 后执行 `sh gradlew build`。

输出在 `build/libs/`，其中 `-sources.jar` 是源码包，普通 JAR 才是模组文件。Mekanism 和 Generators 不打入 MCPL JAR，安装时需另行提供。

## IDE 与开发运行

使用 IntelliJ IDEA 打开此目录并按 Gradle 工程导入，Gradle JVM 选择 JDK 21。元数据在 Gradle 同步或构建时从 `src/main/templates` 生成。

```powershell
.\gradlew.bat runClient
.\gradlew.bat runServer
```

首次启动需要下载 Minecraft 游戏资源。服务端创建世界前需要正常接受 Minecraft EULA。运行依赖已配置 Mekanism 和 Generators；仅新建工程不会自动启动游戏。

可单独执行 `gradlew.bat verifyRuntimeDependencies` 检查模组依赖，无需启动游戏或下载游戏资源。

初始化验证已通过 `gradlew.bat build verifyRuntimeDependencies`。生成 JAR 仅包含 `McplMod` 入口类、资源声明和已展开的模组元数据；Mekanism 与 Generators 运行依赖解析成功。尚未启动客户端或服务端，当前没有测试用例和业务逻辑。

## 目录

```text
src/main/java/cn/mcpl/McplMod.java       空模组入口
src/main/resources/pack.mcmeta          资源包声明
src/main/templates/META-INF/            构建时展开的模组元数据
reference/mekanism-10.7.19.85/           精确版本上游源码与配方，仅供核对
gradle.properties                      名称与版本配置
```

## 设计依据

[Mekanism 参考源码](reference/mekanism-10.7.19.85/README.md)已放在本工程下，可直接在 IDE 查看。该目录不属于 Gradle 源集，不参与编译或打包；实际依赖仍由 Maven 解析。

- [首版 D-T 全链方案](../docs/fusion-fuel-mvp.md)
- [通用产线设计](../docs/universal-production-line-design.md)
- [整体代码架构设计](../docs/mcpl-code-architecture.md)
- [Mekanism 10.7.19.85 源码能力核对](../docs/mekanism-10.7.19.85-source-audit.md)

首版目标为外部普通水和电力输入，内部完成泵、两段蒸馏、加热及 D-T 后半链。当前工程尚未实现这些功能。

## 模板来源与许可

基于 [官方 NeoForge 1.21.1 ModDevGradle MDK](https://github.com/NeoForgeMDKs/MDK-1.21.1-ModDevGradle)，获取日期为 2026年12月1日。保留官方 Gradle 启动脚本和 Wrapper，并针对本项目精简构建配置、移除示例业务代码，采用已验证的工具版本而非跟随模板最新版本。

模板许可保留在 `TEMPLATE_LICENSE.txt`。MCPL 自身许可尚未选择，模组元数据暂用模板默认的 `All Rights Reserved`，不将模板许可自动套用于新模组。
