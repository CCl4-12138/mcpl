# MCPL 开发者导览

这份文档对应仓库当前实现，按目录说明职责，并给出修改配方、菜单、存档和附属适配时的代码入口。玩家操作、蓝图列表和配置说明见 [项目 README](../README.md)。

## 联机兼容

所有必需消息通过 `LineMenu` 共用 `LinePackets.PROTOCOL_VERSION`。NeoForge 连接时按协议号协商，MCPL 不额外比较模组版本。1.2.1 使用协议 34，新增产量查询和结果回执，无法与 1.2.0 的协议 33 混用。编辑请求沿用协议 32 引入的序号。客户端只处理与当前提交序号匹配的编辑回执。服务端按菜单会话丢弃重复或过期请求，强删确认仍需校验图版本、预览令牌及实际损失。

产量规划通过 [ProductionPackets](../src/main/java/cn/mcpl/network/ProductionPackets.java) 单独往返。请求中保留原始数值和单位，由服务端按分数换算并校验每道工序的型号及升级。[ProductionReport](../src/main/java/cn/mcpl/line/processing/ProductionReport.java) 按实际设备和剩余额度计算一次。报告不随每刻快照刷新，重新计算才读取新的装机状态。每个菜单每世界刻最多接受一次规划查询。目标可达时，服务端把已装设备与建议增量合成配平蓝图。确认时客户端只回传查询序号，服务端重新计算并比对蓝图，一致才替换装机目标并推进修订号。此操作保留运行图，后续分批补齐仍由 EquipmentLoader 执行。

修改编码、操作编号、字段默认值或整图回写语义时，检查新旧两端能否双向无损读取和执行。只要有一个方向不兼容就递增协议号，复测双向拒绝和同协议菜单同步。纯显示或内部修复可沿用协议。控制器存档与蓝图格式独立维护。

## 工程入口

MCPL 是一个 NeoForge Gradle 项目，使用 Java 21，发布时构建一个模组 JAR。Minecraft、NeoForge、Mekanism 和 JEI 的开发依赖版本由 [gradle.properties](../gradle.properties) 和 [build.gradle](../build.gradle) 固定。模组入口负责注册控制器方块、方块实体、物品、菜单、数据组件和对外能力。 [McplMod.java](../src/main/java/cn/mcpl/McplMod.java)

| 目录 | 职责 |
| --- | --- |
| `src/main/java/cn/mcpl/` | 正式 Java 源码，包含客户端、服务端和公共逻辑。 |
| `src/main/resources/assets/mcpl/` | 方块状态、模型、贴图和中英文语言文件。 |
| `src/main/resources/data/mcpl/` | 内置蓝图、控制器合成配方及其配方解锁数据。 |
| `src/main/templates/` | 模组元数据模板。Gradle 展开版本和依赖字段后，将生成的 `neoforge.mods.toml` 放入资源。 |
| `src/test/` | 直接在 JVM 上运行的核心检查，例如批次、库存预留与供电调度。 |
| `src/gameTest/` | 需要 Minecraft 世界、注册表和模组的集成测试，包含测试结构。 |
| `examples/` | 整合包示例脚本，例如通过 KubeJS 替换控制器的合成配方。 |
| `docs/` | 开发文档与 README 使用的截图。 |
| `reference/`、`run/`、`build/` | 分别供本地上游源码参考、开发实例和构建或测试输出使用，由 Git 忽略。 |

## Java 包地图

以下路径以 `src/main/java/cn/mcpl/` 为起点。

| 包 | 职责与入口 |
| --- | --- |
| `core` | 独立于 Minecraft 的库存、批次和结算规则。读 [Process](../src/main/java/cn/mcpl/core/Process.java)、[Batch](../src/main/java/cn/mcpl/core/Batch.java)、[Tank](../src/main/java/cn/mcpl/core/Tank.java) 和 [EnergyScheduler](../src/main/java/cn/mcpl/core/EnergyScheduler.java)。 |
| `graph` | 产线的节点、端口、连线、配方、自动推断和蓝图格式。读 [GraphDefinition](../src/main/java/cn/mcpl/graph/GraphDefinition.java)、[GraphDraft](../src/main/java/cn/mcpl/graph/GraphDraft.java)、[GraphRecipes](../src/main/java/cn/mcpl/graph/GraphRecipes.java) 和 [AutomaticMaterialLine](../src/main/java/cn/mcpl/graph/AutomaticMaterialLine.java)。 |
| `line` | [LineBlockEntity](../src/main/java/cn/mcpl/line/LineBlockEntity.java) 负责控制器生命周期、外部能力与库存事务。[GraphRuntime](../src/main/java/cn/mcpl/line/GraphRuntime.java) 持有运行图，协调各阶段。 |
| `line.processing` | 节点库存、加工批次、机器运行和产能估算。转运和诊断共用 [GraphCapacity](../src/main/java/cn/mcpl/line/processing/GraphCapacity.java) 的估算，实际扣料与扣电由加工逻辑决定。 |
| `line.transport` | [GraphTransport](../src/main/java/cn/mcpl/line/transport/GraphTransport.java) 负责图内物料转运、优先级和同级分配。 |
| `line.diagnostics` | [GraphDiagnostics](../src/main/java/cn/mcpl/line/diagnostics/GraphDiagnostics.java) 从运行图读取状态，结合按世界 tick 汇总的流量解释瓶颈。 |
| `line.recovery` | [ForcedNodeRemoval](../src/main/java/cn/mcpl/line/recovery/ForcedNodeRemoval.java) 处理强制删除节点的物品返还和储罐清理。 |
| `line.menu` | 服务端菜单会话、玩家槽位、请求校验和快照组装。菜单通过 `ServerAccess` 请求控制器操作，实际存取走 `line.ControllerInventory`。读 [LineMenu](../src/main/java/cn/mcpl/line/menu/LineMenu.java)。 |
| `line.device` | 在节点中管理设备组、升级池、取回预检和工厂转级。控制器向设备仓提供装机额度、能源及缩容校验。读 [DeviceBay](../src/main/java/cn/mcpl/line/device/DeviceBay.java) 和 [FactoryInstallers](../src/main/java/cn/mcpl/line/device/FactoryInstallers.java)。 |
| `line.tower` | 蒸馏塔的装拆、单塔状态、分料、汇总端口、热交换和存档。图层通过 `TowerRuntime` 使用这些功能。读 [TowerRuntime](../src/main/java/cn/mcpl/line/tower/TowerRuntime.java)。 |
| `machine` | 通用机器维护数据，包括升级池、升级目标和蒸馏塔部件清单。读 [UpgradePool](../src/main/java/cn/mcpl/machine/UpgradePool.java) 和 [TowerAssembly](../src/main/java/cn/mcpl/machine/TowerAssembly.java)。 |
| `storage` | 对外端口与实际库存的映射、化学品库存和销毁检查，以及背包存取的预演。读 [GraphPortStorage](../src/main/java/cn/mcpl/storage/GraphPortStorage.java)、[ChemicalDisposal](../src/main/java/cn/mcpl/storage/ChemicalDisposal.java) 和 [ItemPlan](../src/main/java/cn/mcpl/storage/ItemPlan.java)。 |
| `network` | 定义菜单操作、图编辑、升级、调试装机和菜单快照的数据包及编解码。读 [LinePackets](../src/main/java/cn/mcpl/network/LinePackets.java)。 |
| `persistence` | 编解码控制器 NBT、打包物品、设备配置和加工批次。读 [ControllerSaves](../src/main/java/cn/mcpl/persistence/ControllerSaves.java)、[PackedControllerItem](../src/main/java/cn/mcpl/persistence/PackedControllerItem.java) 和 [BatchSaves](../src/main/java/cn/mcpl/persistence/BatchSaves.java)。 |
| `integration.mekanism` | Mekanism 及附属的设备识别、工厂等级、升级倍率、容量、原机耗电和物品标准化。读 [MekDevices](../src/main/java/cn/mcpl/integration/mekanism/MekDevices.java)、[MekMachineItems](../src/main/java/cn/mcpl/integration/mekanism/MekMachineItems.java) 和 [MekUpgradeMath](../src/main/java/cn/mcpl/integration/mekanism/MekUpgradeMath.java)。 |
| `client.screen` | 主界面、机器节点、储罐、蒸馏塔、侧面配置和升级页。读 [LineScreen](../src/main/java/cn/mcpl/client/screen/LineScreen.java)。 |
| `client.graph` | [GraphEditor](../src/main/java/cn/mcpl/client/graph/GraphEditor.java) 管编辑交互，[GraphWirePriority](../src/main/java/cn/mcpl/client/graph/GraphWirePriority.java) 管优先级输入。[GraphPanel](../src/main/java/cn/mcpl/client/graph/GraphPanel.java) 绘制流程图，点击、悬停和绘制共用 [GraphLayout](../src/main/java/cn/mcpl/client/graph/GraphLayout.java) 的坐标与连线路径。 |
| `client.integration` | JEI 配方和物料联动，以及 Just Enough Characters 拼音搜索适配。读 [McplJeiPlugin](../src/main/java/cn/mcpl/client/integration/McplJeiPlugin.java) 和 [JechSearch](../src/main/java/cn/mcpl/client/integration/JechSearch.java)。 |
| `config` | 服务端配置定义、默认值和数值范围。读 [McplConfig](../src/main/java/cn/mcpl/config/McplConfig.java)。 |

## 从三个入口追代码

### 点击「应用产线」

客户端的 `GraphEditorDraft` 保存草稿。点击应用时，`LineMenu` 提交 `LinePackets.Edit`，服务端校验菜单会话和图版本，再调用 `LineBlockEntity.replaceGraph` 准备并安装新运行图。符合复用条件的节点保留库存和批次。编辑时的配方校验与推断从 `GraphDraft` 查起，运行中自动入口收到新物料时，经 `AutomaticMaterialLine` 调用同一套下游推断规则。 [GraphEditorDraft](../src/main/java/cn/mcpl/client/graph/GraphEditorDraft.java) · [LineMenu](../src/main/java/cn/mcpl/line/menu/LineMenu.java) · [LineBlockEntity](../src/main/java/cn/mcpl/line/LineBlockEntity.java)

### 一条产线运行一个 tick

1. `LineBlockEntity` 先处理供料和装填容器，再运行 `GraphRuntime.tick`，最后执行对外主动弹出。暂停或红石条件会影响加工、物流和对外弹出。 [LineBlockEntity](../src/main/java/cn/mcpl/line/LineBlockEntity.java)
2. 运行图处理节点间转运和配置为溢出处理的产物，再汇总机器和蒸馏塔的供电请求。供电由 `LinePower` 与 `EnergyScheduler` 统一分配，随后蒸馏塔完成热交换。 [GraphRuntime](../src/main/java/cn/mcpl/line/GraphRuntime.java) · [LinePower](../src/main/java/cn/mcpl/core/LinePower.java)
3. `MachineWork` 给出周期、单通道次数和试剂耗量，供实际加工、产能诊断和可选扩容共用。确定性配方按设备能力、物料、产物空间和可用电量限制加工份数，再批量结算。跨 tick 的工作由 `Batch` 保存进度和库存预留。 [MachineWork](../src/main/java/cn/mcpl/line/processing/MachineWork.java) · [ItemMachineRuntime](../src/main/java/cn/mcpl/line/processing/ItemMachineRuntime.java) · [GraphMachine](../src/main/java/cn/mcpl/line/processing/GraphMachine.java)

### 菜单或管道访问库存

菜单的存取请求经 `LineMenu` 校验后交给 `ControllerInventory` 或 `LineRecovery`。服务端通过 `ControllerMenuSnapshot` 采集库存，再由 `LineMenuView` 附上会话信息和操作结果。管道从 `LineCapabilities` 进入，按侧面和介质访问已绑定端口。主界面显示的对外库存可能映射到机器节点，排查数量差异时可沿 `GraphPortStorage` 找到实际读写的罐或物品库存。 [ControllerInventory](../src/main/java/cn/mcpl/line/ControllerInventory.java) · [ControllerMenuSnapshot](../src/main/java/cn/mcpl/line/ControllerMenuSnapshot.java) · [LineCapabilities](../src/main/java/cn/mcpl/line/LineCapabilities.java)

### 怎样核算一组设备的产量和耗电

同一节点按设备身份和升级配置分组。对每组分别求出每批可并行的配方份数，再汇总各组实际交付量。以下按一次控制器推进计算，假设没有外部时间加速。

- 每批理论份数为 `设备数 × 每台通道数 × 单通道份数`。普通机器为 1 通道，工厂等级 L 对应 `1 + 2L` 个通道。大型设备占用的控制器额度与通道数无关。
- 即时配方先用每种原料和每个保留产物的剩余空间限制份数，再请求供电。执行时按获批份数复查库存，防止不同设备组同时使用同一份库存。每个产物的交付量为 `实际份数 × 配方该产物数量`。
- 多刻配方在首次获电时按库存允许的参与份数预扣原料、预留产物空间。每刻只推进获电的份数，每份累计推进满周期才交付。缺电时部分在制品会等待。满载稳态平均产量为 `每批份数 × 每份产量 ÷ 周期`。
- 每刻实际扣电为各组 `实际推进份数 × 每份每步费用` 之和。一般机器从对应设备读取基础费用，加压反应另加配方费用，再套用升级曲线。电解按 `2 × 氢气能量密度 × 配方倍率` 单独定价。费用以内部能源单位计算，界面再做单位换算。

例如两台基础粉碎工厂，每台 3 通道，无堆叠升级且每通道每批 1 份，满载一批完成 6 份。若周期 200 刻，每份产出 2 件，则每批交付 12 件，平均 0.06 件/刻。每份每步耗电 C，满载每刻耗电 6C，每批合计 1200C。

MekMM 大型即时设备在未装 Empowered Unleashed 时，每台每刻最多处理 `4 × max(1, 速度件数) × 2^速度件数` 份。8 件速度下为 8192 份。大型太阳能中子活化器还要看光照，大型反质子核合成器按 64 份和配方周期处理。强化升级环境另查并行倍率和大型设备费用修正。

核对代码可从 [设备通道](../src/main/java/cn/mcpl/core/DeviceIdentity.java)、[机型规则](../src/main/java/cn/mcpl/integration/mekanism/MekDevices.java)、[升级曲线](../src/main/java/cn/mcpl/integration/mekanism/MekUpgradeMath.java)、[供电分配](../src/main/java/cn/mcpl/core/LinePower.java) 和 [在制批次](../src/main/java/cn/mcpl/core/Batch.java) 入手。流程图连线统计最近 100 个世界刻的实际转运，库存积压或释放时会与同期产量不同。

### 缺电、缺料同时发生时

连线的 `priority` 决定物料路由，机器节点的 `power_priority` 决定供电顺序。二者独立。后者复用整数范围 -999 到 999，缺省为 0。它随图保存，未修改蓝图格式 5、控制器格式 13 和格式 12 的读取路径。只改优先级时应保留设备、在制批次和产物空间预留。

1. [LinePower](../src/main/java/cn/mcpl/core/LinePower.java) 收集各组单步成本、周期、申请步数和库存复查函数。零耗电任务直接执行。
2. [EnergyScheduler](../src/main/java/cn/mcpl/core/EnergyScheduler.java) 按优先级从高到低处理。每层先轮询节点，各预留最多一步，再顺序批量分余电。高耗电请求可等待蓄电，避免低成本请求持续耗尽电池。严格优先级允许低层饥饿。
3. 同节点先续作，新批次按单位产物耗电排序，成本相同再轮询。共用同一配方的设备比较单步耗电乘周期，重水泵还要除以各自出水量。排序值仅用于比较，实际扣电始终用整数。
4. 执行前重新检查原料和可用产物空间。只扣实际推进的耗电，余量可交给后续请求。每组最多执行一次，不回头重跑已推进的组。这样限制了调度开销，也避免重复推进在制批次。

回归用例见 [CoreChecks](../src/test/java/cn/mcpl/core/CoreChecks.java)。节点 A 两组共用 100 份原料，节点 B 独有 100 份，每份耗电 10，余额 2000。旧逻辑下 A 两组可能合计获批 199 份但仅做 100 份，B 只做 1 份，剩余 990。现应各完成 100 份。蓝图、打包和在制批次保留由 [GraphEditingGameTests](../src/gameTest/java/cn/mcpl/line/GraphEditingGameTests.java) 验证。

## 修改常见功能时从哪里开始

| 任务 | 优先查看 |
| --- | --- |
| 改内置蓝图或增加示例 | [蓝图 JSON](../src/main/resources/data/mcpl/blueprints/) 和 [LineBlueprint](../src/main/java/cn/mcpl/graph/LineBlueprint.java) 的示例注册与附属加载条件。 |
| 增加机器或支持新的配方类型 | 从 [GraphRecipeCatalog](../src/main/java/cn/mcpl/graph/GraphRecipeCatalog.java) 的配方候选与端口定义、[GraphRecipeRules](../src/main/java/cn/mcpl/graph/GraphRecipeRules.java) 的配方过滤查起，再核对 [GraphRecipes](../src/main/java/cn/mcpl/graph/GraphRecipes.java) 的实际配方解析和对应运行类。整合包修改后的配方走同一条运行时解析路径。 |
| 改装机数量、升级件或工厂等级 | 原机和附属参数看 [Mekanism 适配](../src/main/java/cn/mcpl/integration/mekanism/)，装拆与升级事务看 [设备维护子包](../src/main/java/cn/mcpl/line/device/)。 |
| 查容量、连线限速或对外出入料 | [NodeStorage](../src/main/java/cn/mcpl/line/processing/NodeStorage.java) 算节点容量，[GraphCapacity](../src/main/java/cn/mcpl/line/processing/GraphCapacity.java) 估算产能和需求，[GraphTransport](../src/main/java/cn/mcpl/line/transport/GraphTransport.java) 执行连线转运，[LineEjector](../src/main/java/cn/mcpl/line/LineEjector.java) 处理主动弹出。 |
| 反推单节点装机 | [NodeProductionPlan.estimate](../src/main/java/cn/mcpl/line/processing/NodeProductionPlan.java) 接收已解析节点、输出端口、每刻目标和一种追加配置。按常速、原料与供电充足、产物能排出的条件估算。返回理论追加数、额度内追加数、缺少的升级件、前后各端口满载速率和功率（J/t）。仅按需调用，不接入每刻调度。塔温和光照工况暂不支持。 |
| 反推固定配方单链 | [ChainProductionPlan.estimate](../src/main/java/cn/mcpl/line/processing/ChainProductionPlan.java) 从同一运行图传入布局、节点状态、出口 ID、目标速率、按节点指定的追加配置和可用额度。只处理锁定配方的单入单出路径。需求按配方比例逆推，产能按上游供应与本机能力的较小值正推。返回入口需求、各工序建议、出口产能和全链满载功率上限。额度由出口向入口依次分配，未达标看 shortfall。遇到分支、汇流、动态配方或特殊工况会返回阻塞位置，其他独立路径不参与。 |
| 反推分支与联产 | [GraphProductionPlan.estimate](../src/main/java/cn/mcpl/line/processing/GraphProductionPlan.java) 沿一个目标出口逆拓扑汇总需求。同口分流求和，联产按最大所需批次数计算，多源只在最高优先级内均分。返回目标进出量、连线份额、余料、按该比例可达的理论产能与装机建议。假设按需供料并及时抽走余料，不能预测外部管网的实际吞吐。混装或额度不足时不承诺目标平均耗电，仍给出满载上限。 |
| 核对工厂、升级与批次 | 反推复用实际设备的通道数、升级倍率、周期、槽容量与单份耗电。按每台可容纳的完整份数保守估算，忽略混装时借用其他设备的剩余槽空间。联产余料经单路即时转换送往较慢的计时机时，[BatchReserve](../src/main/java/cn/mcpl/line/processing/BatchReserve.java) 检查同配置设备的整批备料，必要时补足末端台数并重算额度。该检查不模拟任意多级分流的时序。用 [VariantProductionPlanGameTests](../src/gameTest/java/cn/mcpl/line/VariantProductionPlanGameTests.java) 对照实际产量、余料和扣电。 |
| 改主界面或槽位手势 | 从 [LineScreen](../src/main/java/cn/mcpl/client/screen/LineScreen.java) 找控件，再检查 [LineMenu](../src/main/java/cn/mcpl/line/menu/LineMenu.java) 的请求及服务端存取。新增提示时同步中英文语言文件。 [语言资源](../src/main/resources/assets/mcpl/lang/) |
| 改打包或存档结构 | 从 [ControllerSaves](../src/main/java/cn/mcpl/persistence/ControllerSaves.java) 和 [PackedControllerItem](../src/main/java/cn/mcpl/persistence/PackedControllerItem.java) 追到 [GraphRuntime](../src/main/java/cn/mcpl/line/GraphRuntime.java) 的节点状态恢复。 |

## 验证与发布兼容

### 自动发布

发布工作流从指定 Git 标签检出源码，用 Java 21 构建正式 JAR，并从该版本的 `CHANGELOG.md` 提取中英文更新日志。GitHub Release 和 CurseForge 各自从同一个构建产物上传。 [发布工作流](../.github/workflows/publish.yml)

1. 把工作流随代码推送到默认分支。在 GitHub 的 **Actions → Publish MCPL → Run workflow** 中选择默认分支，输入一个已推送的标签，例如 `v1.0.1`，将 `destination` 保持为 `validate`。成功后可在本次运行的 Artifacts 中下载 JAR、更新日志和 SHA-256 校验值。
2. 在 CurseForge 作者后台创建上传令牌，并保存到仓库 **Settings → Secrets and variables → Actions** 下的 Secret `CURSEFORGE_TOKEN`。工作流使用项目 ID `1863146`。GitHub Release 使用 Actions 内置的令牌。 [CurseForge 上传 API](https://support.curseforge.com/support/solutions/articles/9000197321)
3. 在同一页面手动运行并选择 `both` 发布到两边，也可以选择 `github` 或 `curseforge` 单独发布。CurseForge 请求成功后会在任务摘要记录文件 ID，文件公开时间由审核决定。如果上传超时，先检查作者后台是否已收到文件，再重试失败的任务。
4. 两边验证完成后，可以添加 Actions 仓库变量 `MCPL_AUTO_PUBLISH` 并设为 `true`。今后在已提交的版本上打 `vX.Y.Z` 标签并推送即可触发发布。标签版本需与 `gradle.properties` 一致，且 `CHANGELOG.md` 中需有对应版本的条目。

Windows PowerShell 在仓库根目录运行以下任务。Linux 或 macOS 使用 `./gradlew`。

```powershell
.\gradlew.bat verifyCore
.\gradlew.bat runGameTestServer
.\gradlew.bat runClient
.\gradlew.bat build
```

- `verifyArchitecture` 用 JDK 21 的 `jdeps` 检查正式字节码。核心只依赖 JDK 和核心自身，非客户端代码不能引用客户端类，图定义不能依赖库存实现，网络包不能依赖控制器业务层。`check` 和 `build` 自动执行此项。
- `verifyCore` 直接运行 [CoreChecks](../src/test/java/cn/mcpl/core/CoreChecks.java)。`build` 也会运行它并编译 GameTest 源码。执行世界内的测试要运行 `runGameTestServer`。 [Gradle 任务定义](../build.gradle)
- 按改动挑集成测试入口。编辑和换料看 `GraphEditingGameTests`、`RecipeInferenceGameTests`。槽位和传输看 `LineMenuGameTests`、`TankContainerGameTests`、`LineTransportGameTests`。设备和存档看 `EquipmentMaintenanceGameTests`、`FactoryGameTests`、`ControllerLifecycleGameTests`。 [GameTest 源码](../src/gameTest/java/cn/mcpl/line/)
- 开发环境带上 Mekanism Generators 以运行聚变产线测试，发布时 Generators 仍是可选依赖。JEI 在开发构建中提供编译 API；要在客户端测联动，测试实例需加载 JEI。 [依赖声明](../build.gradle) · [发布元数据](../src/main/templates/META-INF/neoforge.mods.toml)

### 附属混装

默认 GameTest 实例在 `build/game-test-run/`。使用 `-PmcplGameTestProfile` 可为附属组合单独指定实例。先创建对应的 `mods/` 目录并放入表中的 JAR，再运行命令。MCPL、Mekanism 和 Generators 由 Gradle 提供。附属下载入口见 README。 [附属兼容与版本](../README.md#附属兼容)

| 测试组合 | 实例下的 `mods/` 目录 | 测试所用附属 |
| --- | --- | --- |
| `unleashed-both` | `build/game-test-profiles/unleashed-both/mods/` | Mekanism Extras 1.4.2、Mekanism More Machine 1.4.2、Mekanism Unleashed 0.3.4 |
| `empowered-both` | `build/game-test-profiles/empowered-both/mods/` | Mekanism Extras 1.4.2、Mekanism More Machine 1.4.2、Mekanism Empowered Unleashed 1.0.10、Kotlin for Forge 5.12.0 |

```powershell
.\gradlew.bat runGameTestServer "-PmcplGameTestProfile=unleashed-both"
.\gradlew.bat runGameTestServer "-PmcplGameTestProfile=empowered-both"
```

两个实例各用一种加速附属，配置与日志分别保存在实例的 `config/` 和 `logs/`。Unleashed 的 32 件用例使用默认的 `maxUpgrades = 32`，在实例中的 `config/mekanism_unleashed-startup.toml` 可以核对。GameTest 会检查所选组合的附属已加载，并检查高倍率或强化升级条件是否生效。 [环境校验用例](../src/gameTest/java/cn/mcpl/compatibility/CompatibilityGameTests.java)

### 配平蓝图复建对照

[复建测试](../src/gameTest/java/cn/mcpl/line/BlueprintRebuildGameTests.java) 在同一位置先运行实装原线，再导入其导出的配置，每次最多从背包交付一组物资，首次交付后重载控制器。基础环境覆盖高级乙烯、聚变燃料、五倍矿和混合等级富集工厂。附属环境额外混入 Extras 八级工厂，并用 MekMM 大型电解器替换乙烯线的普通电解器。

在三套 GameTest 日志中搜索 `MCPL rebuild`。两次冷启动均固定正午，每轮向入口补料、抽取出口并充满电池，全程逐刻比较各口实际转移量和电池扣款。日志按端口编号依次列出预热 4,000 刻后连续 2,000 刻的累计值，最后一列是焦耳。`menu_bytes` 是复建后带装机目标的首份菜单快照编码大小。测试直接驱动运行图，不测外部管网吞吐。不同环境的绝对数值允许变化，只比较同一环境下的原线和复建线。

### 负载与同步检查

运行上述三组 GameTest 后，在日志中查找 `MCPL full graph profile` 和 `MCPL mixed profile`。两项均预热 40 tick，再记录 200 tick，每 5 tick 采一份菜单。耗时只用于同机对照，避免用固定毫秒数判断测试成败。

- [满规模测试](../src/gameTest/java/cn/mcpl/line/LineDiagnosticsGameTests.java) 使用一台控制器、24 个节点、48 条连线和 1,024 台工厂。
- [混合负载测试](../src/gameTest/java/cn/mcpl/line/MixedLoadGameTests.java) 同时推进四台控制器，每台混装普通富集仓与基础工厂、两档速度升级和双塔加热器。每 10 tick 切换一次供电量，检查进度分组、菜单差量还原和存档重载后的产物预留。
- 混合场景的 `tick_p95_us` 为四张运行图的合计，`menus_p95_us` 为四份菜单快照、差量计算及编码的合计，`encode_p95_us` 单独统计其中的差量计算及编码。各项独立取 P95，不能直接相减。字节数取单份最大值。测试不含整服调度、网络传输或客户端渲染。

2026-12-12 本地复测，时间单位为毫秒，字节数为混合场景中的单份最大值。三组环境各通过 137 个必测用例。

| 环境 | 满规模单图 P95 | 四图合计 P95 | 四菜单合计 P95 | 其中差量与编码 P95 | 完整 / 增量 / 打包字节 |
| --- | ---: | ---: | ---: | ---: | ---: |
| base | 0.185 | 0.218 | 2.105 | 1.026 | 3790 / 1355 / 2974 |
| unleashed-both | 0.261 | 0.273 | 2.496 | 1.022 | 3849 / 1355 / 2974 |
| empowered-both | 0.318 | 0.278 | 3.690 | 2.095 | 4020 / 1355 / 2974 |

设置环境变量 `MCPL_PROFILE_ACCELERATION=true` 可额外压测满规模控制器。测试将真实 ticker 的连续调用分组计时，每次调用前补料、补电和抽走产物，计时不含这些准备操作。本体环境 ×32 和 ×256 的组耗时中位数分别为 2.048 和 10.963 毫秒。这些数据仅用于本机回归，不代表整服负载。

注意菜单节点的字段集合变化会让 [View.update](../src/main/java/cn/mcpl/network/LinePackets.java) 回退到完整快照。频繁出现和消失的短提示可用固定字段和空值表示，客户端收到空值要清除提示。修改时同时检查差量能否还原和完整包的大小。

两组混装环境均报告 Extras 的 absolute、supreme、cosmic、infinite 四种化学灌注工厂掉落表引用未注册物品。独立空白测试模组替换 MCPL 后，保持相同的 Mek 和附属组合，仍分别出现这四条报错。该对照没有区分 Extras 自身和其他附属的影响。

### 扩展机器时从哪里开始

1. 在 [GraphDefinition.Machine](../src/main/java/cn/mcpl/graph/GraphDefinition.java) 声明设备、配方来源、加工模型和固定周期。枚举名写入蓝图，已发布的名称要保持稳定。配方来源延迟访问注册表，具体配方仍从当前世界读取。泵使用自定义工况。新增配方结构时同步检查端口校验、候选配方和实际配方解析。
2. [MachineWork](../src/main/java/cn/mcpl/line/processing/MachineWork.java) 和 [GraphMachine](../src/main/java/cn/mcpl/line/processing/GraphMachine.java) 共用加工模型。普通物品和蒸馏塔保留各自的运行时。加压反应和反质子核合成读取配方周期，加压反应额外耗电在升级计算前计入。电解的单次耗电按氢气能量密度和配方倍率单独计算。
3. 在 [MekDevices.Type](../src/main/java/cn/mcpl/integration/mekanism/MekDevices.java) 核对设备物品、工厂类型和升级支持。通道数和设备额度由 [DeviceIdentity](../src/main/java/cn/mcpl/core/DeviceIdentity.java) 给出。单通道批量还要考虑堆叠升级、大型即时并行、大型核合成的 64 并行或日照条件。容量规则集中在 [MekStorage](../src/main/java/cn/mcpl/integration/mekanism/MekStorage.java)，按槽位区分工厂共享罐与独立通道。
4. 新增变体时检查设备识别、可用设备列表、槽位编号、安装器适用性及 [机器覆盖测试](../src/gameTest/java/cn/mcpl/line/MachineDefinitionGameTests.java)。普通设备的工厂等级为 0，工厂为 1～8。大型机器和先进泵的工厂等级均为 0，安装器必须同时检查变体。

### 公开版存档兼容

控制器写入格式 13，设备组与塔加热器都保存 `variant` 和 `factory_tier`。菜单及格式 12 通过 [DeviceSlot](../src/main/java/cn/mcpl/core/DeviceSlot.java) 映射旧编号，0～8 对应普通设备与工厂，9 为大型设备，10 为先进泵。新增工厂等级时不可复用已占用的槽位编号。

[ControllerSaves](../src/main/java/cn/mcpl/persistence/ControllerSaves.java) 在格式 12 图数据的副本上转换设备字段，由 [DeviceSpecSaves](../src/main/java/cn/mcpl/persistence/DeviceSpecSaves.java) 统一解码。无法恢复的控制器冻结并保留原始数据。成功加载后再次保存才写入格式 13。旧版无法读取格式 13。普通蓝图使用格式 5，配平蓝图使用格式 6。

`runGameTestServer` 读取 [v1.0.0](../src/gameTest/resources/fixtures/mcpl/v1.0.0/)（`50dc2ce`）的首发样本，以及 [v1.0.1](../src/gameTest/resources/fixtures/mcpl/v1.0.1/)（`ace02c1`）重存的方块及打包物品，复用首发蓝图。另有一份由 v1.0.1 在 Unleashed 附属环境生成的混装样本。[v1.1.0 样本](../src/gameTest/resources/fixtures/mcpl/v1.1.0/)由发布标签 `33fe56f` 载入 v1.0.1 的设备和双塔场景后重新保存方块、生成打包物品并导出蓝图，用于验证格式 13 的读写往返。

- `addons.nbt` 检查先进泵及其待分配升级、普通与大型电解器混装、库存和取回。无附属时验证冻结后原样保存。
- `devices.nbt` 检查普通设备和工厂混装、已装与待应用升级、加工库存与批次、工厂转级和电量。
- [v1.1.1 的 hdpe.nbt](../src/gameTest/resources/fixtures/mcpl/v1.1.1/hdpe.nbt) 来自发布标签 `36243ad`。顶层 `review_layout` 是额外附带的格式 5 蓝图，加载方块前将它分离。检查旧产线保留 3 个物料口、5 台设备、2 丸成品和 1,202,945 J，使用当前版本打包再放置、重存和重载均不会补出口或生成装机目标。
- `towers.nbt` 检查双塔的待分配原料、各塔存量、在制批次和产物预留，以及加热器状态。

兼容用例集中在测试源码集的 `cn.mcpl.compatibility` 包。测试分别读取方块、放置打包物品、将恢复的控制器重存再读，并通过控制器菜单验证蓝图导入。后续修改持久化时，从受影响的公开版追加样本，用同样的方式检查状态。 [兼容用例](../src/gameTest/java/cn/mcpl/compatibility/CompatibilityGameTests.java) · [仓库维护约定](../AGENTS.md)

新增和调整的逻辑沿用中文代码注释，说明类的职责，以及模拟与实际执行、失败时的状态变化和结算归属。有玩家可见的变化时，在 `Unreleased` 记录中英文条目。 [注释与发布约定](../AGENTS.md) · [CHANGELOG](../CHANGELOG.md)
