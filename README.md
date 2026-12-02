# 通用机械：紧凑产线

**Mekanism: Compact Production Lines (MCPL)** — Minecraft 1.21.1 NeoForge 开发工程。

通用产线控制器支持编辑物品富集产线，并提供富集和 D-T 聚变燃料示例。工程独立于相邻的旧 mekcf 源码和恢复工程。

## 环境与依赖

- JDK 21
- Gradle 8.14.8，由项目 Wrapper 提供
- NeoForge 21.1.238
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

`build` 会运行核心回归检查。`runGameTestServer` 在 `build/game-test-run` 中启动独立测试世界，验证机械管道供水、编辑后的 D-T 产线与化学品抽取、氧气销毁、跨夜续作、蓝图往返、旧版 D-T 状态迁移和整机打包恢复。开发依赖固定于 `.85` 发布文件，模组列表中按该文件声明显示为 `10.7.19`。

## 游戏内验收

把构建出的 MCPL JAR、Mekanism 和 Mekanism Generators 装到 Minecraft 1.21.1、NeoForge 21.1.238。创造栏的功能性方块分类提供「通用产线控制器」。生存可用 4 钢锭、4 高级控制电路和 1 钢制机壳合成空白控制器。

- **编辑产线。** 从主界面进入「流程图 → 编辑产线」。在画布上拖动卡片调整位置，点击输出端口再点击输入端口即可连线，也可直接拖线。右键点连线可删除。选中已配置的入口或出口后点「侧面」，可在六面图中选择接管面。角标显示已有绑定数量，悬停可查看各端口和具体冲突。不同物品的入口可以共用一面，出口也可以各自共用一面。每面最多一个流体端口和一个化学品端口，供电也可以共用。点「应用」后切换实际接口。对外物料口合计最多 6 个，电力单独计算。
- **用 JEI 选择物料和配方。** 在编辑器中可以从 JEI 列表把物料拖到入口或出口卡片，也可选中卡片再点「选物料」。选中机器节点并点「选配方」，会打开对应的 Mek 配方类别。在目标配方上点「+」可把配方和物料端口填入草稿。点「应用」后生效。电动泵的重水工况可在节点内直接绑定。未安装 JEI 时可使用内置搜索。
- **配置供电。** 新控制器和内置示例默认开放六面。编辑器的「供电面」可同时启用多个面，应用后生效。各面共用电池和整机每 tick 的 FE 输入上限。旧存档和旧蓝图会保留原先的供电面。
- **载入 D-T 示例。** 在空白控制器的编辑器中打开「蓝图 → D-T 示例」。示例的节点、配方和连线可以继续修改。给控制器供水、供电，安装机器和泵的过滤升级，再组装两段蒸馏塔并安装加热器。太阳能活化需要可直视天空。默认正面输出 D-T、底面输出氧气。在编辑器选中电解分离器的氧气端口可切换保留或销毁。销毁只作用于新产出的氧气，之前的库存仍能取出。
- **取料和维护。** 点主界面或节点内的储罐，暂停后用光标携带的一件合适容器取料，或确认销毁当前库存。蒸馏塔节点的入口仪表显示进料缓冲，出口仪表汇总各塔的产物。下游可接收时，由连线从塔罐直接取料。选中一座塔后可以单独打开「单塔储罐」。悬停储罐可同时查看库存和最近的连线流速。核废料和放射性化学品受保护。空手点机器槽取到光标上，每次最多一叠。取下的机器丢弃当前加工进度，共享升级留在节点。
- **数量调节。** 蒸馏塔的高度和组装数量、共享升级的应用台数和每台件数、等级安装器的应用台数支持修饰键。普通点击增减 1，Shift 增减 8，Ctrl 增减 5，同时按住增减 40。
- **内部转运和容量。** 每 tick 按来源库存和下游可用空间批量转运。出口连线和蒸馏塔向各塔分料也遵循这条规则。机器节点的缓存以至少一个通道的容量为底，普通机器计 1 个通道，工厂按其等级实际通道数计。蒸馏塔节点进料缓冲按塔数扩大，产物存在单塔罐中。设备取回后保留超出新容量的库存和剩余批次的预留量，腾出空间后恢复收料。对外端口的缓存容量独立于内部机器节点。
- **分享和搬迁。** 编辑器的「蓝图」菜单可以把当前配置复制到剪贴板，再导入到空白控制器。蓝图没有库存和设备。主界面的「打包整机」保留实际设备、在制品和库存，需背包有空格。旧固定 D-T 蓝图、世界中的控制器和打包方块在读取时转为可编辑图，旧方块 ID 仍映射到通用控制器。

## 目录

```text
src/main/java/cn/mcpl/McplMod.java       注册入口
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

## 模板来源与许可

基于 [官方 NeoForge 1.21.1 ModDevGradle MDK](https://github.com/NeoForgeMDKs/MDK-1.21.1-ModDevGradle)，获取日期为 2026年12月1日。保留官方 Gradle 启动脚本和 Wrapper，并针对本项目精简构建配置、移除示例业务代码，采用已验证的工具版本而非跟随模板最新版本。

模板许可保留在 `TEMPLATE_LICENSE.txt`。MCPL 自身许可尚未选择，模组元数据暂用模板默认的 `All Rights Reserved`，不将模板许可自动套用于新模组。
