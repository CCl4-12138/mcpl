package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import mekanism.api.Upgrade;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.SlotItemHandler;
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
    public static final int DRAIN = 10;
    public static final int CANCEL_BATCH = 11;
    public static final int CANCEL_MAINTENANCE = 12;
    public static final int PACK = 13;
    public static final int MOVE_PLAYER_ITEM = 14;
    public static final int NODE_INSTALL = 15;
    public static final int FORCE_DISMANTLE = 19;
    public static final int POOL_DEPOSIT = 20;
    public static final int POOL_WITHDRAW = 21;
    public static final int POOL_CANCEL = 23;
    public static final int WORKSHOP_INPUT = 24;
    public static final int WORKSHOP_OUTPUT = 25;
    public static final int FACTORY_DEPOSIT = 26;
    public static final int FACTORY_WITHDRAW = 27;
    public static final int FACTORY_APPLY = 28;
    public static final int FACTORY_CANCEL = 29;
    public static final int STACK_REMOVE = 31;
    public static final int STACK_ALLOCATE = 32;
    public static final int DUMP = 33;
    public static final int GRAPH_ITEM = 34;
    public static final int GRAPH_DRAIN = 35;
    public static final int GRAPH_DUMP = 36;
    public static final int GRAPH_TARGET = 65_536;
    private static final int PLAYER_END = DeviceBay.SLOTS + Inventory.INVENTORY_SIZE;
    @Nullable final LineBlockEntity line;
    private final LineDefinition definition;
    private CompoundTag view = new CompoundTag();
    private GraphDefinition graphDefinition = GraphDefinition.EMPTY;
    private FusionLayout fusionLayout;
    private String result = "";
    private String resultNode = "";
    private String editError = "";
    private int lastSequence;
    private int nextSequence;
    private int updateDelay;
    private boolean stagingVisible = true;
    private boolean playerSlotsVisible = true;
    private final Player owner;
    private final long session;

    public static LineMenu openClient(int id, Inventory inventory, FriendlyByteBuf data) {
        return new LineMenu(id, inventory, null, LineDefinition.byId(data.readUtf(64)));
    }

    public LineMenu(int id, Inventory inventory, LineBlockEntity line) {
        this(id, inventory, line, line.definition());
    }

    private LineMenu(int id, Inventory inventory, @Nullable LineBlockEntity line, LineDefinition definition) {
        super(McplMod.LINE_MENU.get(), id);
        this.definition = definition;
        fusionLayout = definition == LineDefinition.FUSION ? FusionLayout.builtin() : null;
        this.line = line;
        owner = inventory.player;
        session = line == null ? 0 : java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        ItemStackHandler items = line == null ? new ItemStackHandler(DeviceBay.SLOTS) : line.devices.items;
        for (int i = 0; i < DeviceBay.SLOTS; i++) {
            int index = i;
            addSlot(new SlotItemHandler(items, i, 9 + i % 9 * 18, 64 + i / 9 * 18 + (i >= DeviceBay.INPUTS ? 14 : 0)) {
                @Override public boolean mayPlace(ItemStack stack) {
                    return (line == null || !line.frozen()) && index < DeviceBay.INPUTS && super.mayPlace(stack);
                }
                @Override public boolean mayPickup(Player player) { return line == null || !line.frozen(); }
                @Override public boolean isActive() { return stagingVisible; }
            });
        }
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

    public void setSlotsVisible(boolean staging, boolean playerSlots) {
        stagingVisible = staging;
        playerSlotsVisible = playerSlots;
    }

    public static boolean isPlayerSlot(int index) { return index >= DeviceBay.SLOTS && index < PLAYER_END; }

    public CompoundTag view() { return view; }
    public LineDefinition definition() { return definition; }
    public boolean enrichment() { return definition == LineDefinition.ENRICHMENT; }
    public GraphDefinition graphDefinition() { return graphDefinition; }
    public @Nullable FusionLayout fusionLayout() { return fusionLayout; }
    public java.util.List<FusionLayout.Card> cards() { return fusionLayout == null ? definition.cards() : fusionLayout.cards(); }
    public java.util.List<FusionLayout.Link> links() { return fusionLayout == null ? definition.links() : fusionLayout.links(); }
    public java.util.List<LinePort> ports() {
        if (fusionLayout != null) return fusionLayout.ports();
        if (!view.contains("graph")) return definition == LineDefinition.EMPTY ? graphDefinition.energyPorts() : definition.ports();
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
        if (state.contains("fusion_layout") && !state.getCompound("fusion_layout").equals(view.getCompound("fusion_layout"))) {
            fusionLayout = FusionLayout.CODEC.parse(NbtOps.INSTANCE, state.get("fusion_layout")).result().orElse(FusionLayout.builtin());
        }
        view = state;
    }
    public LinePackets.Command request(int action, int target, int amount, int options) {
        return new LinePackets.Command(containerId, view.getLong("session"), ++nextSequence, action, target, amount, options, view.getLong("graph_revision"));
    }

    public void requestGraph(GraphDefinition graph, long revision) {
        if (view.getLong("session") == 0) return;
        String json = GraphDefinition.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, graph).getOrThrow().toString();
        PacketDistributor.sendToServer(new LinePackets.Edit(containerId, view.getLong("session"), revision, 0, json));
    }

    public void requestBlueprint(String text, long revision) {
        if (view.getLong("session") == 0 || text.length() > LineBlueprint.MAX_TEXT) return;
        PacketDistributor.sendToServer(new LinePackets.Edit(containerId, view.getLong("session"), revision, 1, text));
    }

    void applyGraph(Player player, LinePackets.Edit request) {
        if (line == null || !stillValid(player) || request.session() != session || line.frozen()) return;
        resultNode = "";
        editError = "";
        if (request.revision() != line.graphRevision()) result = "mcpl.graph.stale";
        else {
            try {
                switch (request.kind()) {
                    case 0 -> {
                        var json = com.google.gson.JsonParser.parseString(request.graph());
                        var graph = GraphDefinition.CODEC.parse(com.mojang.serialization.JsonOps.INSTANCE, json).getOrThrow(IllegalArgumentException::new);
                        line.replaceGraph(graph);
                    }
                    case 1 -> line.importBlueprint(LineBlueprint.decode(request.graph()));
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
              && line.ownsMenu(this) && line.definition() == definition && line.contains(player);
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (line != null && player == owner) line.closeMenu(this);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return moveStack(player, index, false);
    }

    private ItemStack moveStack(Player player, int index, boolean playerOnly) {
        int hotbar = PLAYER_END - Inventory.getSelectionSize();
        if (index < 0 || index >= slots.size() || (playerOnly && !isPlayerSlot(index))
              || (!playerOnly && line != null && line.frozen())) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack previous = stack.copy();
        if (playerOnly) {
            if (index < hotbar ? !moveItemStackTo(stack, hotbar, PLAYER_END, false)
                  : !moveItemStackTo(stack, DeviceBay.SLOTS, hotbar, false)) return ItemStack.EMPTY;
        } else if (!isPlayerSlot(index)) {
            if (!moveItemStackTo(stack, DeviceBay.SLOTS, PLAYER_END, true)) return ItemStack.EMPTY;
        } else if (!moveItemStackTo(stack, 0, DeviceBay.INPUTS, false)) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        slot.onTake(player, stack);
        if (line != null && !playerOnly) line.setChanged();
        return previous;
    }

    void command(Player player, LinePackets.Command packet) {
        if (line == null || !stillValid(player) || packet.session() != session || packet.sequence() <= lastSequence) return;
        if (line.frozen() && packet.action() != PACK && packet.action() != MOVE_PLAYER_ITEM) return;
        if ((packet.target() >= GRAPH_TARGET || packet.action() == GRAPH_ITEM || packet.action() == GRAPH_DRAIN || packet.action() == GRAPH_DUMP)
              && packet.revision() != line.graphRevision()) return;
        lastSequence = packet.sequence();
        int target = packet.target();
        int count = packet.amount();
        int settings = packet.options();
        if (packet.action() == MOVE_PLAYER_ITEM) {
            moveStack(player, target, true);
            broadcastChanges();
            return;
        }
        resultNode = "";
        result = switch (packet.action()) {
            case PAUSE -> { line.togglePause(); yield ""; }
            case REDSTONE -> { line.toggleRedstone(); yield ""; }
            case NODE_INSTALL -> installFromPlayer(target, count, settings);
            case STACK_REMOVE -> {
                Type type = nodeType(target);
                if (type == null || settings < 0 || settings > 4 || !getCarried().isEmpty()) {
                    yield "mcpl.error.selection";
                }
                resultNode = nodeKey(target, type);
                yield nodeBay(target).forceStack(type, settings, count, this::setCarried);
            }
            case STACK_ALLOCATE -> {
                Type type = nodeType(target);
                int kind = settings >> 4 & 15;
                if (type == null || settings < 0 || settings > 255 || kind >= Upgrade.values().length) yield "mcpl.error.selection";
                resultNode = nodeKey(target, type);
                yield nodeBay(target).planNodeAllocation(type, count, Upgrade.values()[kind], settings & 15);
            }
            case POOL_DEPOSIT, POOL_WITHDRAW -> movePoolItem(player, packet.action() == POOL_DEPOSIT, target, count, settings);
            case WORKSHOP_INPUT, WORKSHOP_OUTPUT -> moveWorkshopItem(player, packet.action() == WORKSHOP_INPUT, settings);
            case FACTORY_DEPOSIT, FACTORY_WITHDRAW -> moveInstaller(player, packet.action() == FACTORY_DEPOSIT, target, settings);
            case FACTORY_APPLY -> {
                var installers = installerBay(target);
                if (installers == null) yield "mcpl.error.selection";
                resultNode = nodeKey(target, installers.type);
                yield installers.request(count, settings);
            }
            case FACTORY_CANCEL -> {
                var installers = installerBay(target);
                if (installers == null) yield "mcpl.error.selection";
                resultNode = nodeKey(target, installers.type);
                yield installers.cancel() ? "mcpl.ok.cancelled" : "mcpl.error.selection";
            }
            case POOL_CANCEL -> {
                Type type = nodeType(target);
                if (type == null) yield "mcpl.error.selection";
                resultNode = nodeKey(target, type);
                yield nodeBay(target).cancelAllocation(type) ? "mcpl.ok.cancelled" : "mcpl.error.selection";
            }
            case ASSEMBLE -> {
                TowerBay bay = towerBay(target);
                if (bay == null) yield "mcpl.error.selection";
                int stage = target >= GRAPH_TARGET ? 0 : target;
                if (target >= GRAPH_TARGET) resultNode = Integer.toString(target - GRAPH_TARGET);
                else if (target == 0 || target == 1) resultNode = target == 0 ? Node.BRINE.key() : Node.DISTILL.key();
                yield bay.assemble(stage, settings, count, ItemPlan.backpack(player.getInventory()));
            }
            case DISMANTLE, FORCE_DISMANTLE, HEATER, DETACH, POWER -> {
                TowerBay bay = towerBay(target);
                if (bay == null) yield "mcpl.error.selection";
                int id = target >= GRAPH_TARGET ? count : target;
                if (target >= GRAPH_TARGET) resultNode = Integer.toString(target - GRAPH_TARGET);
                else setTowerResult(id);
                yield switch (packet.action()) {
                    case DISMANTLE, FORCE_DISMANTLE -> bay.dismantle(id, ItemPlan.backpack(player.getInventory()), packet.action() == FORCE_DISMANTLE);
                    case HEATER -> attachHeater(bay, id, settings);
                    case DETACH -> getCarried().isEmpty() ? bay.detach(id, this::setCarried) : "mcpl.error.selection";
                    default -> bay.power(id, settings);
                };
            }
            case DRAIN -> LineRecovery.drain(line, count, target, getCarried(), this::setCarried);
            case DUMP -> LineRecovery.dump(line, count, target, settings);
            case GRAPH_ITEM -> moveGraphItem(target, settings == 0);
            case GRAPH_DRAIN -> LineRecovery.graphDrain(line, target, count, getCarried(), this::setCarried);
            case GRAPH_DUMP -> LineRecovery.graphDump(line, target, count, settings);
            case CANCEL_BATCH -> LineRecovery.cancelBatch(line, target, settings != 0);
            case CANCEL_MAINTENANCE -> line.devices.cancelMaintenance();
            case PACK -> line.pack(player);
            default -> "mcpl.error.selection";
        };
        updateDelay = 0;
        broadcastChanges();
    }

    private @Nullable TowerBay towerBay(int target) {
        if (target < GRAPH_TARGET) return line.runtime == null ? null : line.towers;
        var node = graphNode(target);
        return node == null ? null : node.towers();
    }

    private void setTowerResult(int id) {
        var tower = line.towers.towers.get(id);
        if (tower != null) resultNode = tower.stage == 0 ? Node.BRINE.key() : Node.DISTILL.key();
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
        resultNode = nodeKey(node, type);
        Slot slot = source == -1 ? null : slots.get(source);
        ItemStack stack = slot == null ? getCarried() : slot.getItem();
        int installed = count == 0 ? stack.getCount() : count;
        String status = nodeBay(node).installShared(stack, installed, type);
        if (status.equals("mcpl.ok.installed")) {
            ItemStack remainder = stack.copyWithCount(stack.getCount() - installed);
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
        }
        return status;
    }

    private @Nullable Type nodeType(int node) {
        if (node >= GRAPH_TARGET) {
            var state = graphNode(node);
            return state == null || state.devices() == null ? null : state.definition().machine().device();
        }
        var nodes = Node.values();
        if (node < 0 || node >= nodes.length) return null;
        Type type = nodes[node].device();
        return type == null || !line.accepts(type) ? null : type;
    }

    private String nodeKey(int target, Type type) { return target >= GRAPH_TARGET ? Integer.toString(target - GRAPH_TARGET) : type.key(); }
    private @Nullable GraphRuntime.NodeState graphNode(int target) {
        return line.graph == null || target < GRAPH_TARGET ? null : line.graph.nodes.get(target - GRAPH_TARGET);
    }
    private DeviceBay nodeBay(int target) { return target >= GRAPH_TARGET ? graphNode(target).devices() : line.devices; }
    private @Nullable FactoryInstallers installerBay(int target) {
        if (target < GRAPH_TARGET) return line.workshop == null ? null : line.workshop.installers;
        var node = graphNode(target);
        return node == null ? null : node.installers();
    }

    private String moveGraphItem(int id, boolean first) {
        if (line.graph == null) return "mcpl.error.selection";
        var node = line.graph.nodes.get(id);
        if (node == null) return "mcpl.error.selection";
        resultNode = Integer.toString(id);
        var tank = first ? node.input() : node.output();
        var prototype = first ? node.definition().inputItem() : node.definition().outputItem();
        if (tank == null || prototype.isEmpty()) return "mcpl.error.selection";
        var carried = getCarried();
        if (carried.isEmpty()) {
            int count = (int) tank.extract(prototype.getMaxStackSize(), false);
            if (count == 0) return "mcpl.error.empty";
            setCarried(prototype.copyWithCount(count));
        } else {
            if (!first && line.isAutoOreInput(id) && !ItemStack.isSameItemSameComponents(prototype, carried)) {
                int count = line.insertOre(id, carried, false);
                if (count == 0) return "mcpl.error.ore_change";
                setCarried(carried.copyWithCount(carried.getCount() - count));
                return "";
            }
            if (node.definition().kind() == GraphDefinition.Kind.OUTPUT || !first && node.definition().kind() == GraphDefinition.Kind.MACHINE
                  || !ItemStack.isSameItemSameComponents(prototype, carried)) return "mcpl.error.container";
            int count = (int) tank.insert(carried.getCount(), false);
            if (count == 0) return "mcpl.error.limit";
            setCarried(carried.copyWithCount(carried.getCount() - count));
        }
        line.setChanged();
        return "";
    }

    private String moveWorkshopItem(Player player, boolean input, int options) {
        if (!enrichment()) return "mcpl.error.selection";
        resultNode = Type.ENRICHER.key();
        var binding = definition.ports().stream().filter(port -> port.medium() == TransmissionType.ITEM && port.input() == input).findFirst();
        if (binding.isEmpty()) return "mcpl.error.selection";
        var port = line.itemPort(binding.get().face().getDirection(line.facing()));
        if (input) {
            if (options != -1 && !isPlayerSlot(options)) return "mcpl.error.selection";
            Slot slot = options == -1 ? null : slots.get(options);
            ItemStack stack = slot == null ? getCarried() : slot.getItem();
            ItemStack remainder = port.insertItem(0, stack, false);
            if (stack.getCount() == remainder.getCount()) return "mcpl.error.pilot_input";
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
        } else {
            if (!getCarried().isEmpty() || options < 0 || options > 1) return "mcpl.error.selection";
            ItemStack stack = port.extractItem(0, 64, true);
            if (stack.isEmpty()) return "mcpl.error.empty";
            if (options == 1) {
                ItemPlan plan = ItemPlan.backpack(player.getInventory());
                if (!plan.give(stack, stack.getCount())) return "mcpl.error.backpack";
                plan.commit();
            } else setCarried(stack);
            port.extractItem(0, stack.getCount(), false);
        }
        return "";
    }

    private String moveInstaller(Player player, boolean deposit, int target, int options) {
        var bay = installerBay(target);
        if (bay == null) return "mcpl.error.selection";
        resultNode = nodeKey(target, bay.type);
        if (deposit) {
            if (options != -1 && !isPlayerSlot(options)) return "mcpl.error.selection";
            Slot slot = options == -1 ? null : slots.get(options);
            ItemStack stack = slot == null ? getCarried() : slot.getItem();
            int inserted = bay.deposit(stack);
            if (inserted == 0) return "mcpl.error.pilot_installer";
            ItemStack remainder = stack.copyWithCount(stack.getCount() - inserted);
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
        } else {
            if (!getCarried().isEmpty() || options < 0 || options > 1) return "mcpl.error.selection";
            var stack = bay.freeStack();
            if (stack.isEmpty()) return "mcpl.error.pool_empty";
            if (options == 1) {
                ItemPlan plan = ItemPlan.backpack(player.getInventory());
                if (!plan.give(stack, stack.getCount())) return "mcpl.error.backpack";
                plan.commit();
            } else setCarried(stack);
            bay.withdraw(stack.getCount());
        }
        return "";
    }

    private String movePoolItem(Player player, boolean deposit, int node, int kind, int options) {
        Type type = nodeType(node);
        if (type == null || kind < 0 || kind >= Upgrade.values().length) return "mcpl.error.selection";
        resultNode = nodeKey(node, type);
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
            if (!getCarried().isEmpty() || options < 0 || options > 1) return "mcpl.error.selection";
            int count = Math.min(item.getMaxStackSize(), bay.withdrawable(type, upgrade));
            if (count == 0) return "mcpl.error.pool_empty";
            if (options == 1) {
                ItemPlan plan = ItemPlan.backpack(player.getInventory());
                if (!plan.give(item, count)) return "mcpl.error.backpack";
                plan.commit();
            } else {
                setCarried(item.copyWithCount(count));
            }
            bay.withdraw(type, upgrade, count);
        }
        return "";
    }

    @Override public void broadcastChanges() {
        super.broadcastChanges();
        if (line == null || --updateDelay > 0) return;
        if (!(owner instanceof ServerPlayer player)) return;
        updateDelay = 5;
        CompoundTag data = new CompoundTag();
        data.putLong("session", session);
        data.putBoolean("frozen", line.frozen());
        line.writePortView(data);
        data.putLong("position", line.getBlockPos().asLong());
        data.putString("facing", line.facing().getSerializedName());
        data.putBoolean("paused", line.paused());
        data.putBoolean("redstone", line.redstoneControl());
        data.putBoolean("enabled", line.canRun());
        data.putString("result", result);
        data.putString("result_node", resultNode);
        data.putLong("graph_revision", line.graphRevision());
        data.putString("graph_error", editError);
        if (line.fusionLayout() != null) {
            data.put("fusion_layout", FusionLayout.CODEC.encodeStart(NbtOps.INSTANCE, line.fusionLayout()).getOrThrow());
        }
        data.putString("maintenance", line.devices.maintenanceStatus());
        data.putBoolean("maintenance_pending", line.devices.hasMaintenance());
        putGroups(data, line.devices);
        if (!line.frozen()) putUpgradePools(data, line.devices);
        if (enrichment() && !line.frozen()) {
            data.putString("workshop_status", line.workshop.reason(line.getLevel()));
            putFactoryPreview(data, line.workshop.installers);
        }
        data.put("towers", towerView(line.towers));
        if (line.runtime != null && !line.frozen()) {
            long now = line.getLevel().getGameTime();
            data.putBoolean("processing", line.runtime.processedRecently(now));
            data.putBoolean("output_active", line.runtime.outputRecently(now));
            data.put("stages", line.runtime.telemetry.view());
            data.put("flows", line.runtime.flow.view());
            CompoundTag tanks = new CompoundTag();
            for (String key : LineRecovery.STORES) tanks.putLong(key, LineRecovery.store(line, key).amount());
            data.put("tanks", tanks);
        }
        if (line.graph != null && !line.frozen()) putGraph(data);
        if (!data.equals(view)) {
            view = data;
            PacketDistributor.sendToPlayer(player, new LinePackets.View(containerId, data));
        }
    }

    private static ListTag towerView(TowerBay bay) {
        ListTag towers = new ListTag();
        for (var tower : bay.towers.values()) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("id", tower.id);
            entry.putInt("height", tower.height);
            entry.putInt("stage", tower.stage);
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
            towers.add(entry);
        }
        return towers;
    }

    private void putGraph(CompoundTag view) {
        var graph = line.graph;
        view.put("graph", GraphDefinition.CODEC.encodeStart(NbtOps.INSTANCE, graph.definition).getOrThrow());
        view.putBoolean("auto_items_idle", graph.oreLine != null && graph.oreLine.idle(graph));
        var states = new CompoundTag();
        graph.nodes.forEach((id, node) -> {
            var state = new CompoundTag();
            node.tanks().forEach((key, tank) -> {
                state.putLong(key, tank.amount());
                state.putLong(key + "_capacity", tank.capacity());
            });
            if (node.devices() != null) {
                putGroups(state, node.devices());
                putUpgradePools(state, node.devices());
            }
            if (node.machine() != null) {
                state.putString("reason", node.machine().reason(line.getLevel()));
            }
            if (node.installers() != null) putFactoryPreview(state, node.installers());
            if (node.processor() != null) state.putString("reason", node.processor().reason());
            if (node.towers() != null) state.put("towers", towerView(node.towers()));
            states.put(Integer.toString(id), state);
        });
        view.put("graph_nodes", states);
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
            for (Upgrade upgrade : Upgrade.values()) {
                if (!type.supports(upgrade)) continue;
                CompoundTag counts = new CompoundTag();
                counts.putInt("held", bay.held(type, upgrade));
                counts.putInt("free", bay.withdrawable(type, upgrade));
                counts.putInt("active", bay.allocated(type, upgrade));
                counts.putInt("reserved", bay.prepaid(type, upgrade) + bay.reserved(type, upgrade));
                pool.put(upgrade.getSerializedName(), counts);
            }
            var target = bay.allocation(type);
            if (target != null) {
                CompoundTag request = new CompoundTag();
                request.putInt("group", target.group());
                request.putBoolean("whole_node", target.wholeNode());
                request.putInt("count", target.count());
                request.putInt("upgrade", target.upgrade().ordinal());
                request.putInt("level", target.level());
                request.putInt("missing", bay.missing(type));
                request.putString("status", bay.allocationStatus(type));
                pool.put("target", request);
            }
            pools.put(type.key(), pool);
        }
        view.put("upgrade_pools", pools);
    }

    private static void putFactoryPreview(CompoundTag view, FactoryInstallers bay) {
        var summary = new CompoundTag();
        summary.putInt("from", bay.from());
        summary.putInt("stock", bay.stock());
        summary.putInt("reserved", bay.plannedCount());
        summary.putInt("token", bay.previewToken());
        summary.putString("status", bay.status());
        ListTag eligible = new ListTag();
        for (var group : bay.candidates()) {
            var row = new CompoundTag();
            row.putInt("group", group.group());
            row.putInt("count", group.count());
            eligible.add(row);
        }
        summary.put("eligible", eligible);
        view.put("installers", summary);
    }
}
