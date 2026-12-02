# 通用机械：紧凑产线

**Mekanism: Compact Production Lines (MCPL)** — Minecraft 1.21.1 NeoForge 开发工程。

首版提供聚变燃料产线控制器。给控制器供应普通水和电，内部设备负责生产重水、盐水、液态锂、氘与氚，最终输出 D-T 燃料和副产氧气。工程独立于相邻的旧 mekcf 源码和恢复工程。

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

`build` 会运行核心回归检查。`runGameTestServer` 在 `build/game-test-run` 中启动独立测试世界，验证机械管道供水、整条 D-T 配方链、两路化学品抽取、蒸馏塔组装和拆除、存档读回及打包恢复后取回旧暂存物品。开发依赖固定于 `.85` 发布文件，模组列表中按该文件声明显示为 `10.7.19`。

## 游戏内验收

将 `build/libs/mcpl-neoforge-1.21.1-0.1.0-dev.jar` 与匹配的 Mekanism 和 Generators 发布文件放入 Minecraft 1.21.1、NeoForge 21.1.238 实例。控制器可从创意物品栏取得，也可用 4 钢锭、4 高级控制电路和 1 钢制机壳合成。建议先在可直视天空的白天地面测试。

1. 右键控制器打开主界面。上方是普通水 → 产线 → D-T／氧气，下方是玩家背包。悬停仪表可看精确储量和出口入罐速率。左侧打开侧面浮窗和储能信息，右侧是红石控制。侧面浮窗的左边图标切换流体、化学品和能量，悬停六面格可查看接口和相邻方块。正面朝北时，水从东侧进，电从南侧进。D-T 从正面抽取，氧气从底面用另一条加压管抽取。
2. 点主界面中央的「流程图」，点普通机器节点后，把对应机器放到设备槽，或从背包 Shift 点击。空手点击设备槽取回一台，Shift 点击取回整组。加工中的设备等当前轮结束后在该节点的领取槽领取。选中泵组，从右侧打开升级浮窗，在过滤槽放入每台一个的过滤升级，或空手 Shift 点击过滤槽从背包支付。默认操作整组，数量按钮可选部分，按住 Shift 每次调整 16 台。Esc 先关闭升级窗，再从节点返回流程图。点外部端口可查看对应类别的侧面接法。
3. 分别点击盐水塔和液态锂塔节点，点「新增蒸馏塔」，选择高度和数量。材料清单显示背包已有数和所需数，确认后直接从背包扣除。先试每段各一座 3 格高的塔，每座需要 33 个蒸馏方块、1 个蒸馏控制器、2 个蒸馏阀门。选中单塔后，将电阻式加热器放入专用槽，或从背包 Shift 点击安装，空手点击槽位取回。输入并设置功率，例如 2,500 或 5,000 J/t，观察温度和两个储罐的变化。
4. 等待产线升温并完成初始加工。节点显示已安装数量，悬停查看产出速率、当前环境产能、理论产能与状态。连线显示物料实际进入下游缓冲的最近 100 个服务器 tick 平均速率，悬停还可查看上一 tick 的输送量。出口节点显示储量，其连线测量移入出口缓冲的量。氧气或 D-T 的出口缓冲堵塞后，对应速率随取样窗口降至 0。切到夜间应停止新增氚，恢复日照后继续。
5. 验证设备取回、升级补退和打包。已参与批次的设备变更会等待轮末，可在「回收」页取消等待。单塔面板的「回收」会定位到该塔，暂停后可用合适的容器灌装中间物料。小于一桶的余量请使用可部分灌装的流体储罐。储罐清空且没有未结算批次后，可拆塔并将部件和仍在塔上的加热器退到背包。拆塔会放弃该塔余热。旧存档留在暂存槽和返还槽的物品也可在「回收」页取回。生存挖下控制器，或在「回收」页点「打包整机」并留一格背包空间，重新放置后核对库存、储能和热状态。

本验收构建的初始限制为每段最多 16 座塔、每塔一个加热器、每台控制器最多 256 台普通设备和 32 个标准配置组。批量组装所需材料可以按背包容量分批准备。控制器基础容量为 1,000,000 J，输入上限 100,000 FE/t。

### 取回与拆除

- 普通取回优先取空闲机器。需要取正在加工的机器时，会等当前批次结束。暂停、缺电或活化器缺少日照都可能延长等待。公共电量高于取回后的容量时，可断开外部供电并让产线消耗电量后重试。批量返还需要领取槽或背包空间。
- 普通机器面板的「强制取回整组」会在确认后销毁该组尚未结算的原料，释放为该组预留的产物空间，设备连同升级退到领取槽。塔面板的「强制拆塔」会清空选中塔的储罐、在途原料和余热，部件及加热器退回背包。两种操作都保留共享库存和电量。
- 首版 D-T 流程没有核废料配方。受保护的化学品包括核废料、用尽的核废料和带 Mek 放射性的化学品。强制取回不能销毁这些物料。开启 Mek 辐射时，破坏控制器会把实际持有的受保护化学品释放到破坏位置，掉落的控制器快照会移除已释放的份额。正常使用「打包整机」会保留这些库存。释放量使用 Mek 的放射性数值，缺省的核废料使用 MCPL 的 0.001 Sv/h/mB。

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
