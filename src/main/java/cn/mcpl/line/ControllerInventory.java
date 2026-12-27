package cn.mcpl.line;

import cn.mcpl.line.processing.NodeState;
import static cn.mcpl.line.menu.LineMenu.DASHBOARD_MOVE;
import static cn.mcpl.line.menu.LineMenu.GRAPH_TARGET;
import static cn.mcpl.line.menu.LineMenu.NODE_MOVE;
import static cn.mcpl.line.menu.LineMenu.REMOVE_HALF;
import static cn.mcpl.line.menu.LineMenu.REMOVE_TO_BACKPACK;
import static cn.mcpl.line.menu.LineMenu.SLOT_RIGHT;
import static cn.mcpl.line.menu.LineMenu.TANK_MOVE;
import static cn.mcpl.line.menu.LineMenu.TO_BACKPACK;
import static cn.mcpl.line.menu.LineMenu.isPlayerSlot;

import cn.mcpl.core.DeviceSlot;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.line.menu.LineMenu.Feedback;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.line.tower.TowerRuntime;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.network.LinePackets;
import cn.mcpl.storage.ItemPlan;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import mekanism.api.Upgrade;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** 执行控制器的设备、升级和物料存取，在服务端结算后更新菜单槽位。 */
final class ControllerInventory {
    private static final Feedback INVALID_SLOT = Feedback.message("mcpl.error.selection");

    private final LineBlockEntity line;
    private final AbstractContainerMenu menu;

    ControllerInventory(LineBlockEntity line, AbstractContainerMenu menu) {
        this.line = line;
        this.menu = menu;
    }

    /** 执行已通过菜单校验的控制器存取；背包内的回退移动由菜单决定。 */
    Feedback quickMove(Player player, LinePackets.Command packet, Slot source) {
        return switch (packet.action()) {
            case DASHBOARD_MOVE -> {
                quickMoveDashboard(source);
                yield Feedback.EMPTY;
            }
            case NODE_MOVE -> quickMoveNode(player, source, packet.target(), packet.amount());
            case TANK_MOVE -> {
                LineRecovery.graphContainer(line, packet.target(), packet.amount(), source.getItem(), source::setByPlayer);
                yield Feedback.EMPTY;
            }
            default -> throw new IllegalArgumentException("Not a line inventory move");
        };
    }

    /** 根据已验证的菜单请求修改控制器状态，并返回关联节点的操作结果。 */
    Feedback command(Player player, LinePackets.Command packet, int settings) {
        int target = packet.target();
        int count = packet.amount();
        return switch (packet.action()) {
            case LineMenu.PAUSE -> { line.togglePause(); yield Feedback.EMPTY; }
            case LineMenu.REDSTONE -> { line.toggleRedstone(); yield Feedback.EMPTY; }
            case LineMenu.TOGGLE_EJECT -> Feedback.message(line.toggleEjector(settings));
            case LineMenu.LOAD_TARGET -> EquipmentLoader.load(line, player);
            case LineMenu.NODE_INSTALL -> installMachine(target, count, settings);
            case LineMenu.STACK_REMOVE -> removeMachine(player, target, count, settings);
            case LineMenu.POOL_DEPOSIT, LineMenu.POOL_WITHDRAW ->
                  movePoolItem(player, packet.action() == LineMenu.POOL_DEPOSIT, target, count, settings);
            case LineMenu.FACTORY_DEPOSIT, LineMenu.FACTORY_WITHDRAW ->
                  moveInstaller(player, packet.action() == LineMenu.FACTORY_DEPOSIT, target, settings);
            case LineMenu.POOL_RETURN -> returnUpgrades(target, settings);
            case LineMenu.HEAT_ALL, LineMenu.HEAT_FILL, LineMenu.HEAT_RETURN, LineMenu.ASSEMBLE_HEATED -> {
                var towers = towerBay(target);
                if (towers == null) yield INVALID_SLOT;
                String result = switch (packet.action()) {
                    case LineMenu.HEAT_ALL -> towers.powerAll(settings, count == 1);
                    case LineMenu.HEAT_FILL -> fillHeaters(towers, -1, count);
                    case LineMenu.HEAT_RETURN -> settings == SLOT_RIGHT
                          ? (menu.getCarried().isEmpty() ? towers.returnHalf(ItemPlan.backpack(player.getInventory())) : "mcpl.error.selection")
                          : towers.returnAll(ItemPlan.backpack(player.getInventory()));
                    // 功率上限 250000，低五位留给塔高，服务端仍独立检查数量与材料。
                    default -> towers.assembleHeated(settings & 31, count, ItemPlan.backpack(player.getInventory()), settings >>> 5);
                };
                yield Feedback.atNode(result, target - GRAPH_TARGET);
            }
            case LineMenu.ASSEMBLE -> assembleTower(player, target, count, settings);
            case LineMenu.DISMANTLE, LineMenu.FORCE_DISMANTLE ->
                  dismantleTower(player, target, count, packet.action() == LineMenu.FORCE_DISMANTLE);
            case LineMenu.HEATER -> attachHeater(target, count, settings);
            case LineMenu.DETACH -> detachHeater(player, target, count, settings);
            case LineMenu.POWER -> {
                var tower = towerBay(target);
                yield tower == null ? INVALID_SLOT : Feedback.atNode(tower.power(count, settings), target - GRAPH_TARGET);
            }
            case LineMenu.GRAPH_ITEM -> moveGraphItem(player, target, settings);
            case LineMenu.GRAPH_CONTAINER -> moveContainer(player, target, count, settings);
            case LineMenu.GRAPH_DRAIN -> drain(target, count);
            case LineMenu.GRAPH_DUMP -> Feedback.atNode(LineRecovery.graphDump(line, target, count, packet.options()), target >>> 4);
            case LineMenu.ROTARY_MODE -> Feedback.atNode(line.setRotaryMode(target - GRAPH_TARGET, settings), target - GRAPH_TARGET);
            case LineMenu.PACK -> Feedback.message(line.pack(player));
            default -> INVALID_SLOT;
        };
    }

    private void quickMoveDashboard(Slot source) {
        var ordered = line.graph.nodes.values().stream().map(NodeState::definition).filter(GraphDefinition.Node::external)
              .sorted(Comparator.comparing((GraphDefinition.Node node) -> node.kind() == Kind.OUTPUT)
                    .thenComparing(node -> line.isAutomaticInput(node.id()))
                    .thenComparingInt(GraphDefinition.Node::id)).toList();
        for (var entry : ordered) {
            if (!source.hasItem()) break;
            // 自动入口进料后可能换用一份运行时；处理下一口前按 ID 重新读取节点。
            var node = line.graph.nodes.get(entry.id());
            quickMovePort(source, node, node.definition().externalPort());
        }
    }

    private Feedback quickMoveNode(Player player, Slot source, int target, int tower) {
        var node = nodeAt(target);
        if (node == null || node.definition().kind() != Kind.MACHINE) return Feedback.EMPTY;
        if (node.towers() != null) {
            if (tower == 0 && source.getItem().is(Type.HEATER.item())) {
                return Feedback.atNode(fillHeaters(node.towers(), source.index, Integer.MAX_VALUE), node.definition().id());
            }
            if (tower > 0 && source.getItem().is(Type.HEATER.item())) {
                return Feedback.atNode(attachHeater(node.towers(), tower, source.index), node.definition().id());
            }
        } else {
            var equipment = quickMoveEquipment(player, source, target, node.definition().machine().device());
            if (equipment != null) return equipment;
        }
        for (var port : node.definition().ports().stream().sorted(Comparator.comparing(GraphDefinition.Port::input).reversed()).toList()) {
            if (!source.hasItem()) break;
            quickMovePort(source, node, port);
        }
        return Feedback.EMPTY;
    }

    private @Nullable Feedback quickMoveEquipment(Player player, Slot source, int target, @Nullable Type type) {
        if (type == null) return null;
        var stack = source.getItem();
        var upgrades = MekDevices.upgradeItems();
        for (var upgrade : Upgrade.values()) {
            var item = upgrades.get(upgrade);
            if (item != null && stack.is(item) && type.supports(upgrade)) {
                return movePoolItem(player, true, target, upgrade.ordinal(), source.index);
            }
        }
        if (type.installerSource(stack) >= 0) return moveInstaller(player, true, target, source.index);
        return type.identityOf(stack) == null ? null : installMachine(target, 0, source.index);
    }

    private void quickMovePort(Slot source, NodeState state, GraphDefinition.Port port) {
        var node = state.definition();
        if (!node.portEnabled(port.id())) return;
        if (port.material().medium() != Medium.ITEM) {
            LineRecovery.graphContainer(line, node.portSelection(port), 0, source.getItem(), source::setByPlayer);
        } else if (TankContainerSlots.input(node, port)) {
            var stack = source.getItem();
            int inserted = insertGraphItem(state, port, stack, false);
            if (inserted > 0) consume(source, stack, inserted);
        }
    }

    Feedback installMachine(int target, int count, int source) {
        var node = nodeAt(target);
        Type type = machineType(node);
        if (type == null || (source != -1 && !isPlayerSlot(source)) || count < 0) return INVALID_SLOT;
        Slot slot = inventorySlot(source);
        ItemStack stack = sourceStack(slot);
        var bay = node.devices();
        var identity = type.identityOf(stack);
        if (identity == null) return INVALID_SLOT;
        int installed = count == 0 ? Math.min(stack.getCount(), bay.deviceSlotsRemaining(identity)) : count;
        if (count == 0 && !stack.isEmpty() && installed == 0) {
            return Feedback.atNode(bay.installLimit(identity, 1), node.definition().id());
        }
        String status = bay.installShared(stack, installed, type);
        if (status.equals("mcpl.ok.installed")) consume(slot, stack, installed);
        return Feedback.atNode(status, node.definition().id());
    }

    Feedback removeMachine(Player player, int target, int count, int settings) {
        var node = nodeAt(target);
        Type type = machineType(node);
        var identity = DeviceSlot.decode(settings & ~(REMOVE_HALF | REMOVE_TO_BACKPACK));
        if (identity == null) return INVALID_SLOT;
        boolean half = (settings & REMOVE_HALF) != 0;
        boolean toBackpack = (settings & REMOVE_TO_BACKPACK) != 0;
        if (type == null || !type.available(identity) || !menu.getCarried().isEmpty() || half && toBackpack) return INVALID_SLOT;
        var detail = new AtomicReference<Component>();
        String status = node.devices().forceStack(type, identity, count, half, menu::setCarried, detail::set,
              toBackpack ? ItemPlan.backpack(player.getInventory()) : null);
        return Feedback.atNode(status, node.definition().id(), detail.get());
    }

    Feedback planUpgrades(int target, List<UpgradeTarget> upgrades) {
        var node = nodeAt(target);
        Type type = machineType(node);
        if (type == null) return Feedback.atNode("mcpl.error.selection", target - GRAPH_TARGET);
        var bay = node.devices();
        return Feedback.atNode(bay.planNodeAllocations(type, upgrades), node.definition().id());
    }

    Feedback returnUpgrades(int target, int settings) {
        var node = nodeAt(target);
        if (machineType(node) == null || settings < 0 || settings > 1) return INVALID_SLOT;
        return Feedback.atNode(node.devices().returnUpgrades(settings == 1), node.definition().id());
    }

    Feedback assembleTower(Player player, int target, int count, int height) {
        var tower = towerBay(target);
        if (tower == null) return INVALID_SLOT;
        return Feedback.atNode(tower.assemble(height, count, ItemPlan.backpack(player.getInventory())), target - GRAPH_TARGET);
    }

    Feedback dismantleTower(Player player, int target, int id, boolean force) {
        var tower = towerBay(target);
        if (tower == null) return INVALID_SLOT;
        return Feedback.atNode(tower.dismantle(id, ItemPlan.backpack(player.getInventory()), force), target - GRAPH_TARGET);
    }

    Feedback attachHeater(int target, int id, int source) {
        var tower = towerBay(target);
        if (tower == null) return INVALID_SLOT;
        return Feedback.atNode(attachHeater(tower, id, source), target - GRAPH_TARGET);
    }

    /** 按塔编号补齐空位，逐件复用单塔的标准化与电量转移，成功几台只扣几件。 */
    private String fillHeaters(TowerRuntime bay, int source, int maximum) {
        String result = "mcpl.error.limit";
        for (int id : bay.ids()) {
            if (maximum <= 0 || sourceStack(inventorySlot(source)).isEmpty()) break;
            if (bay.hasHeater(id)) continue;
            result = attachHeater(bay, id, source);
            if (!result.equals("mcpl.ok.heater")) break;
            maximum--;
        }
        return result;
    }

    private String attachHeater(TowerRuntime bay, int id, int source) {
        if (source != -1 && !isPlayerSlot(source)) return "mcpl.error.selection";
        Slot slot = inventorySlot(source);
        ItemStack stack = sourceStack(slot);
        String status = bay.attach(id, stack);
        if (status.equals("mcpl.ok.heater")) consume(slot, stack, 1);
        return status;
    }

    Feedback detachHeater(Player player, int target, int id, int settings) {
        var tower = towerBay(target);
        if (tower == null) return INVALID_SLOT;
        String status = !validWithdrawal(settings) ? "mcpl.error.selection"
              : tower.detach(id, menu::setCarried, settings == TO_BACKPACK ? ItemPlan.backpack(player.getInventory()) : null);
        return Feedback.atNode(status, target - GRAPH_TARGET);
    }

    Feedback moveGraphItem(Player player, int selection, int options) {
        if (options != 0 && options != TO_BACKPACK && options != SLOT_RIGHT) return INVALID_SLOT;
        int id = selection >>> 4;
        int index = selection & 15;
        var node = line.graph.nodes.get(id);
        if (node == null || index >= node.definition().ports().size()) return INVALID_SLOT;
        var port = node.definition().ports().get(index);
        if (!node.definition().portEnabled(port.id()) || port.material().medium() != Medium.ITEM) return INVALID_SLOT;
        return Feedback.atNode(transferGraphItem(player, node, port, options), id);
    }

    private String transferGraphItem(Player player, NodeState node, GraphDefinition.Port port, int options) {
        int id = node.definition().id();
        var tank = line.graph.visibleTank(node, port.id());
        var prototype = port.material().item();
        var carried = menu.getCarried();
        if (options == TO_BACKPACK && !carried.isEmpty()) return "mcpl.error.selection";
        if (carried.isEmpty()) {
            long count = tank.amount();
            if (count == 0 || prototype.isEmpty()) return "mcpl.error.empty";
            if (options == TO_BACKPACK) {
                // 按背包能接收的数量扣减缓存，放不下的物品留在原储罐。
                var plan = ItemPlan.backpack(player.getInventory());
                count -= plan.giveAvailable(prototype, count);
                if (count == 0) return "mcpl.error.backpack";
                tank.extract(count, false);
                plan.commit();
            } else {
                count = tank.extract(cursorAmount(prototype, count, options), false);
                menu.setCarried(prototype.copyWithCount((int) count));
            }
            if (node.definition().kind() == Kind.OUTPUT) line.graph.recordPortMovement(line, id, tank, count);
            if (node.definition().kind() == Kind.INPUT) line.graph.checkPortStorage(line);
            line.graph.recordExtraction(id, count);
        } else {
            if (!TankContainerSlots.input(node.definition(), port)) return "mcpl.error.container";
            boolean matches = ItemStack.isSameItemSameComponents(prototype, carried);
            boolean automatic = line.isAutomaticInput(id);
            if (!matches && !automatic) return "mcpl.error.container";
            int count = insertGraphItem(node, port, offered(carried, options), true);
            if (count == 0 && !matches) return "mcpl.error.automatic_item_change";
            if (count == 0) return "mcpl.error.limit";
            consume(null, carried, count);
        }
        line.setChanged();
        return "";
    }

    private int insertGraphItem(NodeState state, GraphDefinition.Port port, ItemStack source, boolean reportMismatch) {
        var node = state.definition();
        if (!ItemStack.isSameItemSameComponents(port.material().item(), source)) {
            return node.kind() == Kind.INPUT ? line.insertAutomaticItem(node.id(), source, reportMismatch) : 0;
        }
        return (int) line.insertTankFeed(node, port, line.graph.visibleTank(state, port.id()), port.material(), source.getCount(), false);
    }

    Feedback moveContainer(Player player, int selection, int tower, int settings) {
        String status;
        if (settings == 0) {
            status = LineRecovery.graphContainer(line, selection, tower, menu.getCarried(), menu::setCarried);
        } else if (validWithdrawal(settings)) {
            status = LineRecovery.graphContainer(line, selection, tower, ItemStack.EMPTY, menu::setCarried, ItemPlan.backpack(player.getInventory()));
        } else {
            status = "mcpl.error.selection";
        }
        return Feedback.atNode(status, selection >>> 4);
    }

    Feedback drain(int selection, int tower) {
        return Feedback.atNode(LineRecovery.graphDrain(line, selection, tower, menu.getCarried(), menu::setCarried), selection >>> 4);
    }

    Feedback moveInstaller(Player player, boolean deposit, int target, int options) {
        var node = nodeAt(target);
        if (node == null || node.installers() == null) return INVALID_SLOT;
        return Feedback.atNode(transferInstaller(player, deposit, node.installers(), options), node.definition().id());
    }

    private String transferInstaller(Player player, boolean deposit, FactoryInstallers bay, int options) {
        if (deposit) {
            if (options != -1 && options != SLOT_RIGHT && !isPlayerSlot(options)) return "mcpl.error.selection";
            Slot slot = inventorySlot(options);
            ItemStack stack = sourceStack(slot);
            int inserted = bay.deposit(offered(stack, options));
            if (inserted == 0) return "mcpl.error.factory_installer";
            consume(slot, stack, inserted);
        } else {
            if (!validWithdrawal(options)) return "mcpl.error.selection";
            var stack = bay.withdrawalStack();
            if (stack.isEmpty()) return "mcpl.error.pool_empty";
            int count = stack.getCount();
            if (options == TO_BACKPACK) {
                ItemPlan plan = ItemPlan.backpack(player.getInventory());
                count = plan.giveUpTo(stack, count);
                if (count == 0) return "mcpl.error.backpack";
                bay.withdraw(count);
                plan.commit();
            } else {
                count = cursorAmount(stack, count, options);
                bay.withdraw(count);
                menu.setCarried(stack.copyWithCount(count));
            }
        }
        return "";
    }

    Feedback movePoolItem(Player player, boolean deposit, int target, int kind, int options) {
        var node = nodeAt(target);
        Type type = machineType(node);
        if (type == null || kind < 0 || kind >= Upgrade.values().length) return INVALID_SLOT;
        return Feedback.atNode(transferPoolItem(player, deposit, node.devices(), type, Upgrade.values()[kind], options), node.definition().id());
    }

    private String transferPoolItem(Player player, boolean deposit, DeviceBay bay, Type type, Upgrade upgrade, int options) {
        if (!type.supports(upgrade)) return "mcpl.error.upgrades";
        var item = new ItemStack(MekDevices.upgradeItems().get(upgrade));
        if (deposit) {
            if (options != -1 && options != SLOT_RIGHT && !isPlayerSlot(options)) return "mcpl.error.selection";
            Slot slot = inventorySlot(options);
            ItemStack stack = sourceStack(slot);
            if (!ItemStack.isSameItemSameComponents(item, stack)) return "mcpl.error.upgrades";
            int inserted = bay.deposit(type, upgrade, offered(stack, options));
            if (inserted == 0) return "mcpl.error.pool_full";
            consume(slot, stack, inserted);
        } else {
            if (!validWithdrawal(options)) return "mcpl.error.selection";
            int count = bay.withdrawable(type, upgrade);
            if (count == 0) return "mcpl.error.pool_empty";
            if (options == TO_BACKPACK) {
                ItemPlan plan = ItemPlan.backpack(player.getInventory());
                count = plan.giveUpTo(item, count);
                if (count == 0) return "mcpl.error.backpack";
                bay.withdraw(type, upgrade, count);
                plan.commit();
            } else {
                count = cursorAmount(item, count, options);
                bay.withdraw(type, upgrade, count);
                menu.setCarried(item.copyWithCount(count));
            }
        }
        return "";
    }

    private @Nullable NodeState nodeAt(int target) {
        return target < GRAPH_TARGET ? null : line.graph.nodes.get(target - GRAPH_TARGET);
    }

    private @Nullable TowerRuntime towerBay(int target) {
        var node = nodeAt(target);
        return node == null ? null : node.towers();
    }

    private static @Nullable Type machineType(@Nullable NodeState node) {
        return node == null || node.devices() == null ? null : node.definition().machine().device();
    }

    // 先按真实库存向上取半，再限制为光标能承载的一组。大缓存不能先截成一组再平分。
    private static int cursorAmount(ItemStack stack, long count, int options) {
        return (int) Math.min(stack.getMaxStackSize(), options == SLOT_RIGHT ? Math.ceilDiv(count, 2) : count);
    }

    // 仅限制本次提交给槽位的数量，实际扣减仍使用原始光标堆叠。
    private static ItemStack offered(ItemStack stack, int options) {
        return options == SLOT_RIGHT ? stack.copyWithCount(1) : stack;
    }

    private boolean validWithdrawal(int options) {
        return menu.getCarried().isEmpty() && (options == 0 || options == TO_BACKPACK || options == SLOT_RIGHT);
    }

    private @Nullable Slot inventorySlot(int source) {
        return source == -1 || source == SLOT_RIGHT ? null : menu.slots.get(source);
    }

    private ItemStack sourceStack(@Nullable Slot slot) {
        return slot == null ? menu.getCarried() : slot.getItem();
    }

    private void consume(@Nullable Slot slot, ItemStack stack, int count) {
        var remainder = stack.copyWithCount(stack.getCount() - count);
        if (slot == null) menu.setCarried(remainder);
        else slot.setByPlayer(remainder);
    }
}
