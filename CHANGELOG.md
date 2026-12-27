# Changelog

## Unreleased

## 1.2.1

### English

**Update the server and every client together.** MCPL 1.2.1 uses protocol 34 and cannot connect to 1.2.0 or earlier. Existing saves, packed controllers and blueprints remain compatible.

- Plan an outlet rate from the flow chart. The server estimates capacity, energy use, equipment additions, inputs and surplus without installing devices. Settings last for the current menu session.
- Override equipment models, factory tiers and upgrade counts per stage. Custom stages keep their settings when global preferences change.
- Copy a reachable production plan as a balanced blueprint or preview missing parts and set it as the current line's equipment target. Load parts from your inventory in batches without rebuilding the line.
- Rebalanced all eight advanced presets around Ultimate Factories and eight Speed and Energy Upgrades per supported device. The fusion preset uses five brine towers and one lithium tower. Basic equipment lists and previously installed devices are unchanged.
- Material links now fill higher priorities first. Machines and outlets share equally at the same priority. New HDPE blueprints use priority 0 for oxygen and ethene exports. Saved priorities are preserved, so lower-priority exports may wait for internal buffers to fill.
- Right-click an item, device, pending upgrade or installer slot to take half (rounded up, at most one stack) or place one held item. The tower overview returns half the heaters to your inventory if they all fit.
- Show compact machine diagnostics with full details on hover, distinguish missing pumps from missing upgrades, and improve spacing around the editor's power priority field.
- Darkened status messages, headings and item counts on the equipment checklist for better contrast on the light background.
- Pickaxes now mine production line controllers faster. Breaking one by hand still drops the packed controller.
- Breaking or packing a controller in its factory-default state returns a stackable controller. Configured controllers retain their data and remain unstackable.
- Controllers now preserve their original data and freeze if a stored supply or output container cannot be loaded. Restore the missing mod and reload the world to recover the controller.

### 中文

**联机时，服务端和所有客户端必须同时更新。** MCPL 1.2.1 使用网络协议 34，无法与 1.2.0 及更早版本混用。原有存档、打包控制器和蓝图仍可使用。

- 从流程图指定出口和目标产量，服务端反推产能、耗电、各工序追加设备、原料与余料。设置仅在本次打开控制器期间保留，不会实际装机。
- 产量规划可为每道工序单独指定设备型号、工厂等级和升级数量，修改全局设置时保留独立配置，可逐项或全部恢复跟随全局。
- 产量目标可达时，可复制配平蓝图，或预览缺件后设为当前产线的装机目标。支持从背包分批补齐，保留原产线的库存和加工进度。
- 重新配平八套高级方案，支持工厂的工序使用终极工厂，可升级的设备每台装 8 件速度和 8 件能量升级。聚变燃料采用五座盐水塔和一座锂塔。基础装机清单和已安装的设备不变。
- 物料先送往能接收的高优先级目标，同级机器和出口轮转均分。新 HDPE 蓝图的氧气和乙烯出口改为 0。已有连线保留原值，低优先级出口可能要等内部缓存填满才开始出料。
- 物料、设备、待生效升级和安装器槽支持空手右键取半（向上取整，最多一组），手持右键放一个。蒸馏塔总览右键可退回一半加热器，背包空间不足时保留原位。
- 机器状态栏空间不足时显示短提示，悬停查看完整诊断。区分未安装泵与缺少升级，改善编辑器供电优先级输入框间距。
- 加深装机清单的状态提示、标题和物资数量文字，提高浅灰背景下的可读性。
- 使用镐可以更快地挖掘产线控制器，空手破坏仍会掉落打包后的控制器。
- 挖回或主动打包已恢复出厂状态的控制器时，可以与新制控制器堆叠。有配置或库存的控制器仍单独保存完整快照。
- 供料槽或输出容器槽内的物品无法读取时，控制器会冻结并保留原始数据。装回缺失的模组并重新加载世界后即可恢复。

## 1.2.0

### English

**Multiplayer requires updating the server and every client together.** MCPL 1.2.0 uses network protocol 33. Existing saves, packed controllers and layout-only blueprints remain supported.

- **Balanced blueprints.** Choose Layout (default), Basic or Advanced from the preset list. Compare stage and port counts, then preview machines, upgrades, tower heights and heater settings before importing.
- **Share a setup.** Use **Copy setup** to copy the applied layout and installed equipment configuration. Paste it into an empty controller to preview the build. You still supply the parts.
- **Build in batches.** Open the dashboard checklist and click **Load items**. Bring more parts and repeat as needed. Each fully supplied node applies its upgrade combinations when idle. Towers are assembled individually with their heaters and power settings.
- **Resume safely.** Installed upgrades count toward the target, including mixed configurations. Matching heaters are preferred. Fully charged machines can use the final capacity if the target upgrades can take effect immediately. The checklist flags excess equipment and power differences. Clearing the target keeps the line and its contents.
- **HDPE preset.** Two low-priority front outlets export surplus oxygen and ethylene after internal demand is met. Keep both drained to avoid a backup. Existing lines retain their layout.
- Filled container slots show the original item tooltip. Removed redundant Shift-click hints from standard slots.

### 中文

**联机时，服务端和所有客户端必须一起更新。** MCPL 1.2.0 使用网络协议 33。原有存档、打包控制器和普通布局蓝图仍可使用。

- **配平蓝图。** 内置蓝图可选普通布局（默认）、基础配平和高级配平。列表显示工序数和出入口数量，导入前可预览机器、升级、蒸馏塔高度和加热功率。
- **分享装机配置。** 使用「复制配平蓝图」复制已应用的布局和实际装机配置。粘贴到空控制器后可预览，复建所需物资由玩家提供。
- **分批装入。** 打开主界面的装机清单，点击「分批装入」从背包补件。背包装不下时可分多次补齐。各节点备齐且设备空闲时按目标组合应用升级。蒸馏塔逐座组装，安装加热器并恢复默认及独立功率。
- **续装与核对。** 已有升级计入目标，支持同一节点混合升级配置，优先匹配自带目标升级的加热器。若本批能立即应用目标升级，满电机器可使用升级后的容量。清单会提示多装的设备和功率差异。清除目标会保留产线及库存。
- **高密度聚乙烯丸预设。** 正面新增两个低优先级出口，优先供给内部工序，再排出多余的氧气和乙烯。请持续抽走两者以免堵塞。已有产线保留原布局。
- 容器槽放入物品后显示物品原有提示，移除常规槽位重复的 Shift 点击说明。

## 1.1.1

### English

- **Update both the server and all clients.** Network protocol 32 rejects protocol 31 (MCPL 1.1.0) in either direction. Existing saves and blueprints remain compatible.
- **Before updating from 1.1.0**, check for pending upgrade changes. Pending upgrade returns or reductions may finish automatically after loading, even while paused. Any energy above the new capacity is discarded. To cancel a queued return in 1.1.0, open the machine node’s **Boosts** tab and click **Undo** where **Return** was. If you reduced the upgrade count with **Apply**, there is no separate Undo button. Let that change finish before updating to avoid losing energy.
- Improved English labels on the dashboard, flow graph and editor. Hover over abbreviated machine names to see their full names.
- Outlet tracing now shows both missing inputs and blocked byproduct outlets when they occur together. The editor locks the draft while awaiting the server reply. Forced removal previews include estimated heat loss from evaporation towers and heaters.
- Fixed a stale error message that could hide the next server response and prevent the forced deletion preview from opening on the first try.
- Equipment and evaporation tower controls now preview energy or heat loss. Applying a forced node deletion requires confirmation and lists inventory returns, drops, discarded contents and radiation.
- Energy upgrades can now be removed while fully charged. Apply and Return show estimated energy loss. Only energy above the new capacity is discarded when the change takes effect.
- Hover over a machine in Diagnostics for troubleshooting tips and counts of ticks with missing inputs, full outputs or insufficient power over the last 100 world ticks. Paused ticks are excluded.
- Click an outlet in Diagnostics to trace missing inputs and blocked byproduct outlets. Shift-click for storage.
- Reduced temporary allocations during processing and combined heat updates into one save notification per evaporation node per run.
- Heater settings are per run. Tower views show energy paid and requested per world tick. Capacity, demand and utilization now use unrounded rates. The energy tooltip distinguishes current and average acceleration.
- Under time acceleration, graph capacity and downstream demand now use the same average multiplier as machine reports. Evaporation towers count all production within each world tick.

### 中文

- **服务端和所有客户端必须同时更新。** 网络协议升级至 32，与 1.1.0 的协议 31 双向不兼容。原有存档和蓝图仍可使用。
- **从 1.1.0 更新时请注意**，已排队的升级退回或降级可能在加载后自动完成，即使产线暂停也会丢弃超出新容量的电量。在 1.1.0 中，若点击「取出」后仍在排队，请打开机器节点的「升级」页，点击原「取出」位置的「撤回」。若通过「应用」调低了升级数量，该操作没有单独的撤回按钮，请等调整完成后再更新，以免损失电量。
- 优化英文主界面、流程图和编辑器的文字显示。机器名称缩写时可悬停查看全名。
- 出口追踪可同时标出缺料和副产物满仓。等待服务端回执时暂时锁定草稿。强删蒸馏节点前会显示塔体和加热器预计散失的余热。
- 修复上次编辑失败后旧错误覆盖新结果、首次强删预览可能不弹出的问题。
- 取回设备、加热器及拆塔前可预览电量或热量损失。应用强删操作时需确认背包返还、落地物品、销毁内容和辐射影响。
- 满电时也可拆除能量升级。「应用」和「取出」分别提示预计损失，实际生效时仅丢弃超出新容量的电量。
- 诊断视图悬停机器可查看排查建议，以及近 100 个世界刻内缺料、满仓和缺电的刻数。暂停刻不计入有效样本。
- 在诊断视图点击出口追踪缺料路径和堵塞的副产物出口，Shift 点击查看库存。
- 减少加工时的临时对象分配，蒸馏塔每次运行按节点合并传热产生的存档变更通知。
- 蒸馏塔按每次运行设置加热器，单塔和总览分别显示本刻实付与请求。理论产能、下游需求和利用率按未舍入的速率计算，能源提示区分当前和平均加速倍率。
- 时间加速下，流程图理论产能和下游需求与机器运行页使用相同的平均倍率。蒸馏塔本刻产出计入同一世界刻内的所有加工。

## 1.1.0

### English

**When upgrading from 1.0.x to 1.1.0, you must update both the server and every player’s client.** MCPL 1.1.0 uses network protocol 31. Clients and servers running 1.0.x and 1.1.0 cannot connect to each other.

- Fixed partial-power warnings on batch start, first-tick rates under time acceleration and unsaved priorities when adding nodes.
- Shortened English machine controls and fitted tier and upgrade names to their slots.
- Graph and machine status tooltips show simultaneous shortages, full outputs and insufficient power separately from ongoing work.
- Rearranged all eight built-in blueprints to separate processing stages and leave room for branches. Saved layouts stay unchanged.
- Material and processing rates use compact SI prefixes. Hold Shift over graphs, tanks or runtime tables to see full rates.
- Grouped graph tooltips by input and output, with one row per material and red shortage or space warnings.
- Added blueprint port summaries, built-in recipe previews, priority hints, selected face outlines and session history for materials and debug loadouts.
- Cycle between transfer, capacity, diagnostics and simple views. Hover a node to highlight neighbors.
- Manage tower heaters together, set inherited power and optionally assemble towers with heaters.
- Added per-port work rates, group details, and full-load and upgrade estimates.
- Centered machine inventories, added channel totals and a shared status row, and show five upgrades per page with shortages and refunds.
- The dashboard now scales with the number of material ports and keeps the inventory centered. The box tab packs the controller, green arrows indicate auto-eject, and hovering shows exact stock and side assignments.
- Added per-machine power priority in the line editor. Equal ranks rotate between nodes. Within a node, unfinished batches and energy-efficient production take precedence. Shared inputs no longer strand unused grants for later jobs. Existing blueprints default to zero.
- Controllers and packed controllers from 1.0.0 and 1.0.1 load automatically. Saving upgrades the controller to format 13, with separate device variants and factory tiers. Back up your world before upgrading if you may roll back. Blueprints stay at format 5.
- Item auto-ejection now follows accelerated controller ticks. Power usage and transfer rates use world ticks, and the energy tab shows the observed time multiplier. Energy intake limits are unchanged.
- Prevented neighboring devices from extracting the same stock during automatic ejection.
- Link and outlet rates now average the last 100 ticks, including infrequent transfers.
- Machine and graph views distinguish active processing from missing inputs or output space for the next batch.
- Changing the next-batch hint alone no longer resends the full menu.

### 中文

**从 1.0.x 升级至 1.1.0 时，必须同时更新服务端和所有玩家的客户端。** MCPL 1.1.0 使用网络协议 31，1.0.x 与 1.1.0 无法混用联机。

- 修复批次启动时部分供电提示缺失、时间加速下首刻速率异常，以及新增节点时未回车的优先级丢失。
- 缩短机器页英文按钮文字，较长的设备等级和升级名称会随槽宽缩放。
- 流程图与机器状态悬停提示同时列出缺料、产物空间不足和额外供电不足，区分运行中与下一批限制。
- 重新排列八张内置蓝图，按工序分行并为分支留出走线空间。已保存的产线布局保持不变。
- 物料与加工速率统一使用 K、M、G 等缩写。按住 Shift 悬停流程图、储罐或运行表格查看完整速率。
- 流程图悬停提示按输入和输出分组，每种物料一行，缺料和空间不足以红字标出。
- 增加蓝图端口说明、内置配方预览和连线优先级提示，突出已选侧面，本次游戏内记住最近物料与调试装机设置。
- 流程图可切换流量、理论产能、诊断和简洁视图，悬停节点突出相邻工序。
- 蒸馏节点可批量装卸加热器、统一功率并让后续加热器继承，组装时也可直接带加热器。
- 新增运行页与设备组明细，显示近百刻实际加工、耗电、满载估算和升级预览。
- 统一机器节点背包与运行状态，设备页显示并行通道，升级页每页显示五项及缺口和返还量。
- 控制器主界面按物料口数量自动调整宽度，背包居中。左侧纸箱用于打包整机，出口绿箭头表示开启主动弹出，悬停查看精确库存和绑定面。
- 产线编辑器新增节点供电优先级。同级节点轮询，节点内优先续作，再优先使用单位产物耗电较低的设备。共享库存未用完的电量可在同刻分给后续任务。旧蓝图默认优先级为 0。
- 已放置和已打包的 1.0.0、1.0.1 控制器可直接载入，重新保存时升级为格式 13，分别记录设备变体和工厂等级。若可能回退旧版，请在升级前备份世界。蓝图仍为格式 5。
- 物品主动弹出随控制器加速。整线和节点耗电、转运速率按世界 tick 统计，主界面能源标签悬停时显示实际加速倍率。进电上限保持不变。
- 修复主动弹出期间相邻设备可能重复抽取同一份库存的问题。
- 连线和出口按最近 100 tick 的实际转运量计算平均速率，修复低速物流读数偏低的问题。
- 机器页和流程图分开显示当前加工状态与下一批的缺料、空间不足等限制。
- 下一批提示单独变化时只同步差量，避免重复发送整份菜单。

## 1.0.1

### English

- Fixed an invisible wire priority field intercepting clicks on **Delete Node**. The editor now confirms draft deletion and explains when a pending apply operation delays it.
- Tank windows disable storage actions and explain how to reopen them when a line update makes the displayed tank stale.
- With an empty cursor, Shift-click any removable stack to move it to your inventory. This includes item buffers, equipment, tank supply and output containers, tier installers, pending upgrades, and tower heaters. Anything that does not fit stays in its original slot.
- Shift-click in your inventory to fill matching controller or node slots. The controller tries fixed inputs, automatic inputs, then output container slots in node ID order within each group. A tank popup targets only its selected container slot.
- Action buttons use left-click. Right-click still removes a wire in the editor or picks up half a machine stack in the equipment tab.
- Existing controllers, packed controllers, and exported blueprints from 1.0.0 remain compatible.

### 简体中文

- 修复隐藏的连线优先级输入框拦截「删除节点」点击的问题。编辑器现在会确认节点已从草稿移除，并在草稿正在应用时提示等待。
- 产线更新导致储罐弹窗过期时，禁用储罐操作并提示重新打开窗口。
- 可取回的槽位统一支持空光标时 Shift + 左键转入背包，包括物品缓存、设备、供料和输出容器、等级安装器、待生效升级以及蒸馏塔加热器。放不下的物品留在原槽。
- 从背包 Shift + 左键可放入主界面和节点的匹配槽位。主界面依次尝试固定入口、自动入口和输出容器槽，每组内按节点编号处理。储罐弹窗只接收当前储罐的容器。
- 操作按钮统一用左键触发。流程图右键删连线、设备页右键取半组机器仍可使用。
- 继续兼容 1.0.0 的控制器存档、打包控制器和已导出的蓝图。

## 1.0.0

### English

Initial public release on CurseForge for Minecraft 1.21.1 and NeoForge.

- Added a Production Line Controller and an in-game flow editor for building, copying, and importing Mekanism production blueprints.
- Added automatic recipe matching, item, fluid, and chemical ports, shared side bindings, and configurable transfer priorities.
- Added stacked machines and factories, batch tier upgrades, shared upgrades, and storage that scales with installed equipment.
- Added automatic container feeding and filling, output auto-ejection, live power usage, and transfer diagnostics.
- Included fissile fuel, ethylene, HDPE pellets, and 3×–5× ore-processing blueprints. Mekanism Generators unlocks the fusion fuel blueprint, and Mekanism: Extras unlocks the Naquadah Uranium Fuel blueprint.

### 简体中文

首次在 CurseForge 公开发布，适用于 Minecraft 1.21.1 和 NeoForge。

- 新增通用产线控制器和游戏内流程图编辑器，可以搭建 Mekanism 加工链，并复制、导入产线蓝图。
- 支持自动匹配配方、物品／流体／化学品端口、同面绑定多个出入口和连线优先级。
- 支持按等级堆叠机器和工厂、批量使用等级安装器及分配共享升级。缓存容量随装机量变化。
- 支持容器自动供料和装料、出口主动弹出，以及查看实时耗电、转运速率和堵点。
- 内置裂变燃料、乙烯、高密度聚乙烯丸和三倍至五倍矿蓝图。安装 Mekanism Generators 后可使用聚变燃料蓝图，安装 Mekanism: Extras 后可使用硅岩铀燃料蓝图。
