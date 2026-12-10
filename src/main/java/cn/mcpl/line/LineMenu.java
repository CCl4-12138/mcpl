package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.config.McplConfig;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.graph.LinePort;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.storage.ItemPlan;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Set;
import mekanism.api.Upgrade;
import mekanism.common.util.text.EnergyDisplay;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

public final class LineMenu extends AbstractContainerMenu {
    public static final int PAUSE = 0;
    public static final int REDSTONE = 1;
    public static final int ASSEMBLE = 5;
    public static final int DISMANTLE = 6;
    public static final int HEATER = 7;
    public static final int DETACH = 8;
    public static final int POWER = 9;
    public static final int PACK = 13;
    public static final int MOVE_PLAYER_ITEM = 14;
    public static final int NODE_INSTALL = 15;
    public static final int FORCE_DISMANTLE = 19;
    public static final int POOL_DEPOSIT = 20;
    public static final int POOL_WITHDRAW = 21;
    public static final int POOL_RETURN = 23;
    public static final int FACTORY_DEPOSIT = 26;
    public static final int FACTORY_WITHDRAW = 27;
    public static final int STACK_REMOVE = 31;
    public static final int REMOVE_HALF = 16;
    public static final int REMOVE_TO_BACKPACK = 32;
    public static final int TO_BACKPACK = 1;
    public static final int GRAPH_ITEM = 34;
    public static final int GRAPH_DRAIN = 35;
    public static final int GRAPH_DUMP = 36;
    public static final int ROTARY_MODE = 37;
    public static final int GRAPH_CONTAINER = 38;
    public static final int DASHBOARD_MOVE = 39;
    public static final int TOGGLE_EJECT = 40;
    public static final int NODE_MOVE = 41;
    public static final int TANK_MOVE = 42;
    public static final int GRAPH_TARGET = 65_536;
    private static final int PLAYER_END = Inventory.INVENTORY_SIZE;
    @Nullable final LineBlockEntity line;
    private CompoundTag view = new CompoundTag();
    private GraphDefinition graphDefinition = GraphDefinition.EMPTY;
    private String result = "";
    private String resultNode = "";
    private @Nullable Component resultDetail;
    private String editError = "";
    private CompoundTag debugReply = new CompoundTag();
    private int lastSequence;
    private int nextSequence;
    private int updateDelay;
    private boolean playerSlotsVisible = true;
    private final Player owner;
    private final long session;

    public static LineMenu openClient(int id, Inventory inventory) {
        return new LineMenu(id, inventory, null);
    }

    public LineMenu(int id, Inventory inventory, @Nullable LineBlockEntity line) {
        super(McplMod.LINE_MENU.get(), id);
        this.line = line;
        owner = inventory.player;
        session = line == null ? 0 : java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 9; column++) {
                addPlayerSlot(inventory, 9 + row * 9 + column, 9 + column * 18, 149 + row * 18);
            }
        }
        for (int column = 0; column < 9; column++) addPlayerSlot(inventory, column, 9 + column * 18, 207);
    }

    private void addPlayerSlot(Inventory inventory, int index, int x, int y) {
        addSlot(new Slot(inventory, index, x, y) {
            @Override public boolean isActive() { return playerSlotsVisible; }
        });
    }

    public void setPlayerSlotsVisible(boolean playerSlots) {
        playerSlotsVisible = playerSlots;
    }

    public static boolean isPlayerSlot(int index) { return index >= 0 && index < PLAYER_END; }

    public CompoundTag view() { return view; }
    public GraphDefinition graphDefinition() { return graphDefinition; }
    public java.util.List<LinePort> ports() {
        var ports = new java.util.ArrayList<>(graphDefinition.materialPorts());
        ports.addAll(graphDefinition.energyPorts());
        return ports;
    }
    void acceptView(CompoundTag state) {
        if (state == null) return;
        if (!state.getCompound("graph").equals(view.getCompound("graph"))) {
            graphDefinition = state.contains("graph") ? GraphDefinition.CODEC.parse(NbtOps.INSTANCE, state.get("graph"))
                  .result().orElse(GraphDefinition.EMPTY) : GraphDefinition.EMPTY;
        }
        view = state;
    }
    public LinePackets.Command request(int action, int target, int amount, long options) {
        return new LinePackets.Command(containerId, view.getLong("session"), ++nextSequence, action, target, amount, options, view.getLong("graph_revision"));
    }

    public LinePackets.DebugFill debugFillRequest(LineDebugCommands.Loadout loadout) {
        return new LinePackets.DebugFill(containerId, view.getLong("session"), ++nextSequence, view.getLong("graph_revision"), loadout);
    }

    LinePackets.UpgradePlan upgradeRequest(int node, java.util.List<UpgradeTarget> targets) {
        return new LinePackets.UpgradePlan(containerId, view.getLong("session"), ++nextSequence, node, view.getLong("graph_revision"), targets);
    }

    public void requestUpgrades(int node, java.util.List<UpgradeTarget> targets) {
        if (view.getLong("session") != 0 && !targets.isEmpty()) PacketDistributor.sendToServer(upgradeRequest(node, targets));
    }

    void applyUpgrades(Player player, LinePackets.UpgradePlan request) {
        if (line == null || line.frozen() || !stillValid(player) || request.session() != session
              || request.sequence() <= lastSequence || request.revision() != line.graphRevision()) return;
        lastSequence = request.sequence();
        int node = request.node();
        Type type = nodeType(node);
        resultNode = nodeKey(node);
        resultDetail = null;
        result = type == null ? "mcpl.error.selection" : nodeBay(node).planNodeAllocations(type, request.targets());
        if (result.equals("mcpl.error.energy")) explainUpgradeEnergy(nodeBay(node));
        updateDelay = 0;
        broadcastChanges();
    }

    public void requestGraph(GraphDefinition graph, long revision, Set<Integer> forcedRemovals) {
        if (view.getLong("session") == 0) return;
        String json = GraphDefinition.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, graph).getOrThrow().toString();
        PacketDistributor.sendToServer(new LinePackets.Edit(containerId, view.getLong("session"), revision, 0, json, forcedRemovals));
    }

    public void requestBlueprint(String text, long revision) {
        if (view.getLong("session") == 0 || text.length() > LineBlueprint.MAX_TEXT) return;
        PacketDistributor.sendToServer(new LinePackets.Edit(containerId, view.getLong("session"), revision, 1, text, Set.of()));
    }

    void applyGraph(Player player, LinePackets.Edit request) {
        if (line == null || !stillValid(player) || request.session() != session) return;
        resultNode = "";
        resultDetail = null;
        editError = "";
        if (line.frozen()) result = "mcpl.graph.frozen";
        else if (request.revision() != line.graphRevision()) result = "mcpl.graph.stale";
        else {
            try {
                switch (request.kind()) {
                    case 0 -> {
                        var json = com.google.gson.JsonParser.parseString(request.graph());
                        var graph = GraphDefinition.CODEC.parse(com.mojang.serialization.JsonOps.INSTANCE, json).getOrThrow(IllegalArgumentException::new);
                        line.replaceGraph(graph, request.forcedRemovals(), player);
                    }
                    case 1 -> {
                        if (!request.forcedRemovals().isEmpty()) throw new IllegalArgumentException("Blueprint imports cannot remove equipment");
                        line.importBlueprint(LineBlueprint.decode(request.graph()));
                    }
                    default -> throw new IllegalArgumentException("Unknown graph edit");
                }
                result = "mcpl.graph.applied";
            } catch (GraphDraft.Problem problem) {
                result = problem.key();
                resultNode = Integer.toString(problem.node());
            } catch (IllegalArgumentException | com.google.gson.JsonParseException error) {
                String detail = error.getMessage();
                editError = detail == null ? "" : detail.substring(0, Math.min(160, detail.length()));
                result = "mcpl.graph.rejected";
            }
        }
        updateDelay = 0;
        broadcastChanges();
    }

    boolean isOpen() { return stillValid(owner); }

    @Override
    public boolean stillValid(Player player) {
        return line == null || player == owner && player.containerMenu == this && player.isAlive()
              && !(player instanceof ServerPlayer server && server.hasDisconnected())
              && line.ownsMenu(this) && line.contains(player);
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (line != null && player == owner) line.closeMenu(this);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        int hotbar = PLAYER_END - Inventory.getSelectionSize();
        if (!isPlayerSlot(index)) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack previous = stack.copy();
        if (index < hotbar ? !moveItemStackTo(stack, hotbar, PLAYER_END, false)
              : !moveItemStackTo(stack, 0, hotbar, false)) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        slot.onTake(player, stack);
        return previous;
    }

    private void quickMoveFromInventory(Player player, LinePackets.Command packet, int options) {
        int index = packet.action() == DASHBOARD_MOVE ? packet.target() : options;
        if (!isPlayerSlot(index)) return;
        Slot source = slots.get(index);
        if (!source.hasItem()) return;
        if (line.frozen() || packet.revision() != line.graphRevision()) {
            quickMoveStack(player, index);
            return;
        }
        int before = source.getItem().getCount();
        result = "";
        resultNode = "";
        resultDetail = null;
        switch (packet.action()) {
            case DASHBOARD_MOVE -> quickMoveDashboard(source);
            case NODE_MOVE -> quickMoveNode(source, packet.target(), packet.amount());
            case TANK_MOVE -> LineRecovery.graphContainer(line, packet.target(), packet.amount(), source.getItem(), source::setByPlayer);
            default -> throw new IllegalArgumentException("Not a line inventory move");
        }
        if (before == source.getItem().getCount() && result.isEmpty()) quickMoveStack(player, index);
        updateDelay = 0;
    }

    private void quickMoveDashboard(Slot source) {
        var ordered = line.graph.nodes.values().stream().map(GraphRuntime.NodeState::definition).filter(GraphDefinition.Node::external)
              .sorted(Comparator.comparing((GraphDefinition.Node node) -> node.kind() == Kind.OUTPUT)
                    .thenComparing(node -> line.isAutomaticInput(node.id()))
                    .thenComparingInt(GraphDefinition.Node::id)).toList();
        for (var entry : ordered) {
            if (!source.hasItem()) break;
            // An automatic inlet can update the runtime and the material bound to other ports.
            var node = line.graph.nodes.get(entry.id());
            quickMovePort(source, node, node.definition().externalPort());
        }
    }

    private void quickMoveNode(Slot source, int target, int tower) {
        var node = graphNode(target);
        if (node == null || node.definition().kind() != Kind.MACHINE) return;
        if (node.towers() != null) {
            if (tower > 0 && source.getItem().is(Type.HEATER.item())) {
                resultNode = nodeKey(target);
                result = attachHeater(node.towers(), tower, source.index);
                return;
            }
        } else if (quickMoveEquipment(source, target, node.definition().machine().device())) {
            return;
        }
        for (var port : node.definition().ports().stream().sorted(Comparator.comparing(GraphDefinition.Port::input).reversed()).toList()) {
            if (!source.hasItem()) break;
            quickMovePort(source, node, port);
        }
    }

    private boolean quickMoveEquipment(Slot source, int target, @Nullable Type type) {
        if (type == null) return false;
        var stack = source.getItem();
        var upgrades = MekDevices.upgradeItems();
        for (var upgrade : Upgrade.values()) {
            var item = upgrades.get(upgrade);
            if (item != null && stack.is(item) && type.supports(upgrade)) {
                result = movePoolItem(owner, true, target, upgrade.ordinal(), source.index);
                return true;
            }
        }
        if (type.installerSource(stack) >= 0) {
            result = moveInstaller(owner, true, target, source.index);
            return true;
        }
        if (type.tierOf(stack) < 0) return false;
        result = installFromPlayer(target, 0, source.index);
        return true;
    }

    private void quickMovePort(Slot source, GraphRuntime.NodeState state, GraphDefinition.Port port) {
        var node = state.definition();
        if (!node.portEnabled(port.id())) return;
        if (port.material().medium() != Medium.ITEM) {
            LineRecovery.graphContainer(line, node.portSelection(port), 0, source.getItem(), source::setByPlayer);
        } else if (TankContainerSlots.input(node, port)) {
            var stack = source.getItem();
            int inserted = insertGraphItem(state, port, stack, false);
            if (inserted > 0) source.setByPlayer(stack.copyWithCount(stack.getCount() - inserted));
        }
    }

    void command(Player player, LinePackets.Command packet) {
        if (line == null || !stillValid(player) || packet.session() != session || packet.sequence() <= lastSequence) return;
        if (line.frozen() && packet.action() != PACK && packet.action() != MOVE_PLAYER_ITEM && packet.action() != DASHBOARD_MOVE
              && packet.action() != NODE_MOVE && packet.action() != TANK_MOVE) return;
        if ((packet.target() >= GRAPH_TARGET || packet.action() == GRAPH_ITEM || packet.action() == GRAPH_DRAIN || packet.action() == GRAPH_DUMP
              || packet.action() == GRAPH_CONTAINER || packet.action() == TANK_MOVE)
              && packet.revision() != line.graphRevision()) return;
        int target = packet.target();
        int count = packet.amount();
        int settings = (int) packet.options();
        if (packet.action() != GRAPH_DUMP && settings != packet.options()) return;
        lastSequence = packet.sequence();
        if (packet.action() == MOVE_PLAYER_ITEM || packet.action() == DASHBOARD_MOVE || packet.action() == NODE_MOVE || packet.action() == TANK_MOVE) {
            if (packet.action() == MOVE_PLAYER_ITEM) quickMoveStack(player, target);
            else quickMoveFromInventory(player, packet, settings);
            broadcastChanges();
            return;
        }
        resultNode = "";
        resultDetail = null;
        result = switch (packet.action()) {
            case PAUSE -> { line.togglePause(); yield ""; }
            case REDSTONE -> { line.toggleRedstone(); yield ""; }
            case TOGGLE_EJECT -> line.toggleEjector(settings);
            case NODE_INSTALL -> installFromPlayer(target, count, settings);
            case STACK_REMOVE -> {
                Type type = nodeType(target);
                int tier = settings & ~(REMOVE_HALF | REMOVE_TO_BACKPACK);
                boolean half = (settings & REMOVE_HALF) != 0;
                boolean toBackpack = (settings & REMOVE_TO_BACKPACK) != 0;
                if (type == null || !type.available(tier) || !getCarried().isEmpty() || half && toBackpack) {
                    yield "mcpl.error.selection";
                }
                resultNode = nodeKey(target);
                yield nodeBay(target).forceStack(type, tier, count, half, this::setCarried, detail -> resultDetail = detail,
                      toBackpack ? ItemPlan.backpack(player.getInventory()) : null);
            }
            case POOL_DEPOSIT, POOL_WITHDRAW -> movePoolItem(player, packet.action() == POOL_DEPOSIT, target, count, settings);
            case FACTORY_DEPOSIT, FACTORY_WITHDRAW -> moveInstaller(player, packet.action() == FACTORY_DEPOSIT, target, settings);
            case POOL_RETURN -> {
                if (nodeType(target) == null || settings < 0 || settings > 1) yield "mcpl.error.selection";
                resultNode = nodeKey(target);
                var bay = nodeBay(target);
                String status = bay.returnUpgrades(settings == 1);
                if (status.equals("mcpl.error.energy")) explainUpgradeEnergy(bay);
                yield status;
            }
            case ASSEMBLE -> {
                TowerBay bay = towerBay(target);
                if (bay == null) yield "mcpl.error.selection";
                resultNode = nodeKey(target);
                yield bay.assemble(settings, count, ItemPlan.backpack(player.getInventory()));
            }
            case DISMANTLE, FORCE_DISMANTLE, HEATER, DETACH, POWER -> {
                TowerBay bay = towerBay(target);
                if (bay == null) yield "mcpl.error.selection";
                int id = count;
                resultNode = nodeKey(target);
                yield switch (packet.action()) {
                    case DISMANTLE, FORCE_DISMANTLE -> bay.dismantle(id, ItemPlan.backpack(player.getInventory()), packet.action() == FORCE_DISMANTLE);
                    case HEATER -> attachHeater(bay, id, settings);
                    case DETACH -> !validWithdrawal(settings) ? "mcpl.error.selection"
                          : bay.detach(id, this::setCarried, settings == TO_BACKPACK ? ItemPlan.backpack(player.getInventory()) : null);
                    default -> bay.power(id, settings);
                };
            }
            case GRAPH_ITEM -> moveGraphItem(player, target, settings);
            case GRAPH_CONTAINER -> {
                resultNode = Integer.toString(target >>> 4);
                if (settings == 0) yield LineRecovery.graphContainer(line, target, count, getCarried(), this::setCarried);
                if (!validWithdrawal(settings)) yield "mcpl.error.selection";
                yield LineRecovery.graphContainer(line, target, count, ItemStack.EMPTY, this::setCarried, ItemPlan.backpack(player.getInventory()));
            }
            case ROTARY_MODE -> {
                resultNode = nodeKey(target);
                yield line.setRotaryMode(target - GRAPH_TARGET, settings);
            }
            case GRAPH_DRAIN, GRAPH_DUMP -> {
                resultNode = Integer.toString(target >>> 4);
                yield packet.action() == GRAPH_DUMP ? LineRecovery.graphDump(line, target, count, packet.options())
                      : LineRecovery.graphDrain(line, target, count, getCarried(), this::setCarried);
            }
            case PACK -> line.pack(player);
            default -> "mcpl.error.selection";
        };
        updateDelay = 0;
        broadcastChanges();
    }

    private void explainUpgradeEnergy(DeviceBay bay) {
        resultDetail = Component.translatable("mcpl.error.upgrade_energy_excess",
              EnergyDisplay.of(bay.upgradeEnergyShortfall()).getTextComponent());
    }

    void applyDebugFill(Player player, LinePackets.DebugFill packet) {
        if (line == null || !stillValid(player) || packet.session() != session || packet.sequence() <= lastSequence) return;
        lastSequence = packet.sequence();
        var feedback = new ArrayList<Component>();
        if (!LineDebugCommands.enabled(player)) {
            feedback.add(Component.translatable("mcpl.debug.required"));
        } else if (packet.revision() != line.graphRevision()) {
            feedback.add(Component.translatable("mcpl.graph.stale"));
        } else {
            try {
                var result = LineDebugCommands.fillController(line, packet.loadout(), feedback::add);
                feedback.addFirst(result.summary());
            } catch (CommandSyntaxException error) {
                feedback.add(ComponentUtils.fromMessage(error.getRawMessage()));
            }
        }
        debugReply = new CompoundTag();
        debugReply.putInt("sequence", packet.sequence());
        debugReply.put("messages", ComponentSerialization.CODEC.listOf().encodeStart(NbtOps.INSTANCE, feedback).getOrThrow());
        updateDelay = 0;
        broadcastChanges();
    }

    private @Nullable TowerBay towerBay(int target) {
        var node = graphNode(target);
        return node == null ? null : node.towers();
    }

    private String attachHeater(TowerBay bay, int id, int source) {
        if (source != -1 && !isPlayerSlot(source)) return "mcpl.error.selection";
        Slot slot = source == -1 ? null : slots.get(source);
        ItemStack stack = slot == null ? getCarried() : slot.getItem();
        String status = bay.attach(id, stack);
        if (status.equals("mcpl.ok.heater")) {
            ItemStack remainder = stack.copyWithCount(stack.getCount() - 1);
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
        }
        return status;
    }

    private String installFromPlayer(int node, int count, int source) {
        Type type = nodeType(node);
        if (type == null || (source != -1 && !isPlayerSlot(source)) || count < 0) {
            return "mcpl.error.selection";
        }
        resultNode = nodeKey(node);
        Slot slot = source == -1 ? null : slots.get(source);
        ItemStack stack = slot == null ? getCarried() : slot.getItem();
        var bay = nodeBay(node);
        int tier = type.tierOf(stack);
        int installed = count == 0 ? Math.min(stack.getCount(), bay.deviceSlotsRemaining(tier)) : count;
        if (count == 0 && !stack.isEmpty() && installed == 0) return bay.installLimit(tier, 1);
        String status = bay.installShared(stack, installed, type);
        if (status.equals("mcpl.ok.installed")) {
            ItemStack remainder = stack.copyWithCount(stack.getCount() - installed);
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
        }
        return status;
    }

    private @Nullable Type nodeType(int target) {
        var node = graphNode(target);
        return node == null || node.devices() == null ? null : node.definition().machine().device();
    }

    private String nodeKey(int target) { return Integer.toString(target - GRAPH_TARGET); }
    private @Nullable GraphRuntime.NodeState graphNode(int target) {
        return target < GRAPH_TARGET ? null : line.graph.nodes.get(target - GRAPH_TARGET);
    }
    private DeviceBay nodeBay(int target) { return graphNode(target).devices(); }
    private @Nullable FactoryInstallers installerBay(int target) {
        var node = graphNode(target);
        return node == null ? null : node.installers();
    }

    private String moveGraphItem(Player player, int selection, int options) {
        if (options != 0 && options != TO_BACKPACK) return "mcpl.error.selection";
        int id = selection >>> 4;
        int index = selection & 15;
        var node = line.graph.nodes.get(id);
        if (node == null || index >= node.definition().ports().size()) return "mcpl.error.selection";
        var port = node.definition().ports().get(index);
        if (!node.definition().portEnabled(port.id()) || port.material().medium() != GraphMaterial.Medium.ITEM) return "mcpl.error.selection";
        resultNode = Integer.toString(id);
        var tank = line.graph.visibleTank(node, port.id());
        var prototype = port.material().item();
        var carried = getCarried();
        if (options == TO_BACKPACK && !carried.isEmpty()) return "mcpl.error.selection";
        if (carried.isEmpty()) {
            long count = tank.amount();
            if (count == 0 || prototype.isEmpty()) return "mcpl.error.empty";
            if (options == TO_BACKPACK) {
                var plan = ItemPlan.backpack(player.getInventory());
                count -= plan.giveAvailable(prototype, count);
                if (count == 0) return "mcpl.error.backpack";
                tank.extract(count, false);
                plan.commit();
            } else {
                count = tank.extract(prototype.getMaxStackSize(), false);
                setCarried(prototype.copyWithCount((int) count));
            }
            if (node.definition().kind() == GraphDefinition.Kind.OUTPUT) line.graph.recordPortMovement(line, id, tank, count);
            if (node.definition().kind() == GraphDefinition.Kind.INPUT) line.graph.checkPortStorage(line);
            line.graph.recordExtraction(id, count);
        } else {
            if (!TankContainerSlots.input(node.definition(), port)) return "mcpl.error.container";
            boolean matches = ItemStack.isSameItemSameComponents(prototype, carried);
            boolean automatic = line.isAutomaticInput(id);
            if (!matches && !automatic) return "mcpl.error.container";
            int count = insertGraphItem(node, port, carried, true);
            if (count == 0 && !matches) return "mcpl.error.automatic_item_change";
            if (count == 0) return "mcpl.error.limit";
            setCarried(carried.copyWithCount(carried.getCount() - count));
        }
        line.setChanged();
        return "";
    }

    private int insertGraphItem(GraphRuntime.NodeState state, GraphDefinition.Port port, ItemStack source, boolean reportMismatch) {
        var node = state.definition();
        if (!ItemStack.isSameItemSameComponents(port.material().item(), source)) {
            return node.kind() == Kind.INPUT ? line.insertAutomaticItem(node.id(), source, reportMismatch) : 0;
        }
        return (int) line.insertTankFeed(node, port, line.graph.visibleTank(state, port.id()), port.material(), source.getCount(), false);
    }

    private String moveInstaller(Player player, boolean deposit, int target, int options) {
        var bay = installerBay(target);
        if (bay == null) return "mcpl.error.selection";
        resultNode = nodeKey(target);
        if (deposit) {
            if (options != -1 && !isPlayerSlot(options)) return "mcpl.error.selection";
            Slot slot = options == -1 ? null : slots.get(options);
            ItemStack stack = slot == null ? getCarried() : slot.getItem();
            int inserted = bay.deposit(stack);
            if (inserted == 0) return "mcpl.error.factory_installer";
            ItemStack remainder = stack.copyWithCount(stack.getCount() - inserted);
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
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
                bay.withdraw(count);
                setCarried(stack);
            }
        }
        return "";
    }

    private String movePoolItem(Player player, boolean deposit, int node, int kind, int options) {
        Type type = nodeType(node);
        if (type == null || kind < 0 || kind >= Upgrade.values().length) return "mcpl.error.selection";
        resultNode = nodeKey(node);
        var bay = nodeBay(node);
        Upgrade upgrade = Upgrade.values()[kind];
        if (!type.supports(upgrade)) return "mcpl.error.upgrades";
        var item = new ItemStack(MekDevices.upgradeItems().get(upgrade));
        if (deposit) {
            if (options != -1 && !isPlayerSlot(options)) return "mcpl.error.selection";
            Slot slot = options == -1 ? null : slots.get(options);
            ItemStack stack = slot == null ? getCarried() : slot.getItem();
            if (!ItemStack.isSameItemSameComponents(item, stack)) return "mcpl.error.upgrades";
            int inserted = bay.deposit(type, upgrade, stack);
            if (inserted == 0) return "mcpl.error.pool_full";
            ItemStack remainder = stack.copyWithCount(stack.getCount() - inserted);
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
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
                count = Math.min(item.getMaxStackSize(), count);
                bay.withdraw(type, upgrade, count);
                setCarried(item.copyWithCount(count));
            }
        }
        return "";
    }

    private boolean validWithdrawal(int options) {
        return getCarried().isEmpty() && (options == 0 || options == TO_BACKPACK);
    }

    @Override public void broadcastChanges() {
        super.broadcastChanges();
        if (line == null || --updateDelay > 0) return;
        if (!(owner instanceof ServerPlayer player)) return;
        updateDelay = 5;
        var data = buildView();
        if (!data.equals(view)) {
            var update = LinePackets.View.update(containerId, view, data);
            view = data;
            PacketDistributor.sendToPlayer(player, update);
        }
    }

    CompoundTag buildView() {
        CompoundTag data = new CompoundTag();
        data.putLong("session", session);
        data.putBoolean("frozen", line.frozen());
        line.writePortView(data);
        data.putLong("position", line.getBlockPos().asLong());
        data.putString("facing", line.facing().getSerializedName());
        data.putBoolean("paused", line.paused());
        data.putBoolean("redstone", line.redstoneControl());
        data.put("auto_eject", line.ejector.save());
        data.putBoolean("enabled", line.canRun());
        data.putString("result", result);
        data.putString("result_node", resultNode);
        if (resultDetail != null) data.put("result_detail", ComponentSerialization.CODEC.encodeStart(NbtOps.INSTANCE, resultDetail).getOrThrow());
        data.putLong("graph_revision", line.graphRevision());
        data.putString("graph_error", editError);
        if (LineDebugCommands.enabled(owner) && !line.frozen()) {
            var options = LineDebugCommands.options(line);
            data.putBoolean("debug_enabled", true);
            data.putInt("debug_speed_limit", MekDevices.upgradeLimit(Upgrade.SPEED));
            data.putInt("debug_energy_limit", MekDevices.upgradeLimit(Upgrade.ENERGY));
            data.putInt("debug_factory_limit", options.maxFactoryTier());
            data.putBoolean("debug_large", options.large());
            data.putInt("debug_empowered_speed_limit", options.empoweredSpeedLimit());
            data.putInt("debug_empowered_energy_limit", options.empoweredEnergyLimit());
        }
        if (!debugReply.isEmpty()) data.put("debug_reply", debugReply);
        if (!line.frozen()) putGraph(data);
        return data;
    }

    private ListTag towerView(GraphDefinition.Node node, TowerBay bay) {
        ListTag towers = new ListTag();
        for (var tower : bay.towers.values()) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("id", tower.id);
            entry.putInt("height", tower.height);
            entry.putLong("input", tower.input.amount());
            entry.putLong("output", tower.output.amount());
            entry.putLong("input_capacity", tower.input.capacity());
            entry.putLong("output_capacity", tower.output.capacity());
            entry.putBoolean("busy", tower.batch != null);
            entry.putDouble("temperature", tower.temperature());
            entry.putLong("power", tower.power);
            entry.putLong("supplied", tower.supplied);
            entry.putBoolean("heater", tower.heater != null);
            entry.putDouble("transfer", tower.transfer);
            entry.putDouble("loss", tower.loss);
            entry.putDouble("rate", tower.rate);
            entry.putLong("produced", tower.produced);
            for (var port : node.ports()) putContainerSlot(entry, node, port, tower.id);
            towers.add(entry);
        }
        return towers;
    }

    private void putContainerSlot(CompoundTag view, GraphDefinition.Node node, GraphDefinition.Port port, int tower) {
        if (line.containerSlots.isEmpty()) return;
        var source = line.containerSlots.stack(new TankContainerSlots.Slot(node.portSelection(port), tower));
        if (source.isEmpty()) return;
        view.put("source_" + port.id(), source.save(line.getLevel().registryAccess()));
        view.putBoolean("infinite_" + port.id(), TankContainerSlots.isSink(source));
    }

    private void putGraph(CompoundTag view) {
        var graph = line.graph;
        boolean enabled = view.getBoolean("enabled");
        view.putLong("energy_used", enabled ? graph.totalEnergyUsed() : 0);
        view.putInt("device_count", line.deviceCount());
        view.putInt("device_slots_used", line.deviceSlotsUsed());
        view.putInt("device_limit", McplConfig.controllerDeviceLimit());
        view.putInt("node_device_limit", McplConfig.nodeDeviceLimit());
        view.put("graph", graph.definitionTag());
        var knownMaterials = graph.knownMaterials();
        var states = new CompoundTag();
        graph.nodes.forEach((id, node) -> {
            var state = new CompoundTag();
            int pending = 0;
            var ports = node.definition().ports();
            for (int index = 0; index < ports.size(); index++) {
                if (!knownMaterials.get(id).containsKey(ports.get(index).id())) pending |= 1 << index;
            }
            state.putInt("pending_materials", pending);
            node.tanks().forEach((key, owned) -> {
                var tank = graph.visibleTank(node, key);
                state.putLong(key, tank.amount());
                state.putLong(key + "_capacity", tank.capacity());
            });
            var direct = graph.directPort(id);
            if (direct != null) state.putInt("direct_machine", direct.machine());
            for (var port : ports) putContainerSlot(state, node.definition(), port, 0);
            if (node.devices() != null) {
                putGroups(state, node.devices());
                putUpgradePools(state, node.devices());
            }
            if (node.machine() != null) {
                state.putString("reason", node.machine().reason(line.getLevel()));
            }
            if (node.installers() != null) putFactoryInstallers(state, node.installers());
            if (node.processor() != null) state.putString("reason", node.processor().reason());
            if (node.towers() != null) state.put("towers", towerView(node.definition(), node.towers()));
            if (node.definition().kind() == GraphDefinition.Kind.MACHINE) state.putLong("energy_used", enabled ? graph.energyUsed(id) : 0);
            states.put(Integer.toString(id), state);
        });
        view.put("graph_nodes", states);
        view.put("graph_diagnostics", GraphDiagnostics.snapshot(line));
        var lines = new long[graph.definition.links().size()];
        for (int i = 0; i < lines.length; i++) lines[i] = graph.average(i);
        view.putLongArray("graph_flows", lines);
        view.putBoolean("processing", graph.hadWork());
        view.putBoolean("output_active", graph.hadOutput());
    }

    private static void putGroups(CompoundTag view, DeviceBay bay) {
        ListTag groups = new ListTag();
        for (var group : bay.groups()) {
            CompoundTag entry = DeviceBay.writeSpec(group.spec());
            entry.putInt("id", group.id());
            entry.putInt("count", group.count());
            entry.putInt("idle", group.idle());
            var upgrades = new CompoundTag();
            MekDevices.counts(group.spec()).forEach((upgrade, level) -> upgrades.putInt(upgrade.getSerializedName(), level));
            entry.put("effective_upgrades", upgrades);
            if (group.batch != null) {
                entry.putInt("participants", group.batch.participants());
                entry.putInt("remaining", group.batch.remaining());
                var progress = group.batch.state().buckets().keySet();
                entry.putInt("progress_min", progress.stream().mapToInt(Integer::intValue).min().orElse(0));
                entry.putInt("progress_max", progress.stream().mapToInt(Integer::intValue).max().orElse(0));
                entry.putInt("period", group.batch.period());
            }
            groups.add(entry);
        }
        view.put("groups", groups);
    }

    private static void putUpgradePools(CompoundTag view, DeviceBay bay) {
        CompoundTag pools = new CompoundTag();
        for (Type type : DeviceBay.NODE_TYPES) {
            if (!bay.accepts(type)) continue;
            CompoundTag pool = new CompoundTag();
            boolean hasPlan = false;
            for (Upgrade upgrade : Upgrade.values()) {
                if (!type.supports(upgrade)) continue;
                CompoundTag counts = new CompoundTag();
                counts.putInt("held", bay.held(type, upgrade));
                counts.putInt("free", bay.withdrawable(type, upgrade));
                counts.putInt("active", bay.allocated(type, upgrade));
                counts.putInt("eligible", bay.eligible(upgrade));
                if (MekDevices.empoweredPrerequisite(upgrade) != null) counts.putInt("qualified", bay.qualified(upgrade));
                var target = bay.allocation(upgrade);
                if (target != null) {
                    hasPlan = true;
                    var request = new CompoundTag();
                    request.putInt("count", target.count());
                    request.putInt("level", target.level());
                    request.putLong("missing", bay.missing(target));
                    counts.put("target", request);
                }
                pool.put(upgrade.getSerializedName(), counts);
            }
            if (bay.returningUpgrades()) {
                pool.putBoolean("returning", true);
                pool.putLong("return_energy_shortfall", bay.upgradeEnergyShortfall());
            }
            if (hasPlan) pool.putString("plan_status", bay.allocationStatus());
            pools.put(type.key(), pool);
        }
        view.put("upgrade_pools", pools);
    }

    private static void putFactoryInstallers(CompoundTag view, FactoryInstallers bay) {
        var summary = new CompoundTag();
        summary.putInt("from", bay.from());
        summary.putInt("stock", bay.stock());
        summary.putInt("reserved", bay.plannedCount());
        summary.putInt("progress", bay.progress());
        summary.putInt("duration", FactoryInstallers.INSTALL_TICKS);
        summary.putString("status", bay.status());
        view.put("installers", summary);
    }
}
