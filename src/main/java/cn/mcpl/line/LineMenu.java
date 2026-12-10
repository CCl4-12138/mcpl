package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.graph.LinePort;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.network.LinePackets;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.jetbrains.annotations.Nullable;

/** 管理控制器菜单会话，校验客户端操作并同步服务端状态。 */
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
    private final @Nullable LineBlockEntity line;
    private final @Nullable LineMenuSlots slotActions;
    private CompoundTag view = new CompoundTag();
    private GraphDefinition graphDefinition = GraphDefinition.EMPTY;
    private Feedback feedback = Feedback.EMPTY;
    private String editError = "";
    private CompoundTag debugReply = new CompoundTag();
    private int lastSequence;
    private int nextSequence;
    private int updateDelay;
    private boolean playerSlotsVisible = true;
    private final Player owner;
    private final long session;

    /** 携带操作结果的翻译键、关联节点和可选的详细说明。 */
    record Feedback(String key, String node, @Nullable Component detail) {
        static final Feedback EMPTY = new Feedback("", "", null);

        static Feedback message(String key) {
            return key.isEmpty() ? EMPTY : new Feedback(key, "", null);
        }

        static Feedback atNode(String key, int node) {
            return atNode(key, node, null);
        }

        static Feedback atNode(String key, int node, @Nullable Component detail) {
            return new Feedback(key, Integer.toString(node), detail);
        }
    }

    public static void registerPackets(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("30");
        registrar.playToServer(LinePackets.Command.TYPE, LinePackets.Command.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.command(context.player(), data);
            }
        });
        registrar.playToClient(LinePackets.View.TYPE, LinePackets.View.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.acceptView(data.resolve(menu.view()));
            }
        });
        registrar.playToServer(LinePackets.UpgradePlan.TYPE, LinePackets.UpgradePlan.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.applyUpgrades(context.player(), data);
            }
        });
        registrar.playToServer(LinePackets.DebugFill.TYPE, LinePackets.DebugFill.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.applyDebugFill(context.player(), data);
            }
        });
        registrar.playToServer(LinePackets.Edit.TYPE, LinePackets.Edit.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.applyGraph(context.player(), data);
            }
        });
    }

    public static LineMenu openClient(int id, Inventory inventory) {
        return new LineMenu(id, inventory, null);
    }

    public LineMenu(int id, Inventory inventory, @Nullable LineBlockEntity line) {
        super(McplMod.LINE_MENU.get(), id);
        this.line = line;
        slotActions = line == null ? null : new LineMenuSlots(line, this);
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
        feedback = slotActions.planUpgrades(request.node(), request.targets());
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

    /** 按客户端打开草稿时的图版本提交编辑，并立即同步结果供界面更新。 */
    void applyGraph(Player player, LinePackets.Edit request) {
        if (line == null || !stillValid(player) || request.session() != session) return;
        editError = "";
        if (line.frozen()) feedback = Feedback.message("mcpl.graph.frozen");
        else if (request.revision() != line.graphRevision()) feedback = Feedback.message("mcpl.graph.stale");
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
                feedback = Feedback.message("mcpl.graph.applied");
            } catch (GraphDraft.Problem problem) {
                feedback = Feedback.atNode(problem.key(), problem.node());
            } catch (IllegalArgumentException | com.google.gson.JsonParseException error) {
                String detail = error.getMessage();
                editError = detail == null ? "" : detail.substring(0, Math.min(160, detail.length()));
                feedback = Feedback.message("mcpl.graph.rejected");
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

    /** 处理本菜单会话里尚未消费的槽位和控制请求。 */
    void command(Player player, LinePackets.Command packet) {
        if (line == null || !stillValid(player) || packet.session() != session || packet.sequence() <= lastSequence) return;
        if (line.frozen() && packet.action() != PACK && packet.action() != MOVE_PLAYER_ITEM && packet.action() != DASHBOARD_MOVE
              && packet.action() != NODE_MOVE && packet.action() != TANK_MOVE) return;
        // 节点和端口编号依赖图版本；旧界面的请求可能指向换图后的其他库存。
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
            else {
                var reply = slotActions.quickMove(player, packet, settings);
                if (reply != null) {
                    feedback = reply;
                    updateDelay = 0;
                }
            }
            broadcastChanges();
            return;
        }
        feedback = switch (packet.action()) {
            case PAUSE -> { line.togglePause(); yield Feedback.EMPTY; }
            case REDSTONE -> { line.toggleRedstone(); yield Feedback.EMPTY; }
            case TOGGLE_EJECT -> Feedback.message(line.toggleEjector(settings));
            case NODE_INSTALL -> slotActions.installMachine(target, count, settings);
            case STACK_REMOVE -> slotActions.removeMachine(player, target, count, settings);
            case POOL_DEPOSIT, POOL_WITHDRAW -> slotActions.movePoolItem(player, packet.action() == POOL_DEPOSIT, target, count, settings);
            case FACTORY_DEPOSIT, FACTORY_WITHDRAW -> slotActions.moveInstaller(player, packet.action() == FACTORY_DEPOSIT, target, settings);
            case POOL_RETURN -> slotActions.returnUpgrades(target, settings);
            case ASSEMBLE -> slotActions.assembleTower(player, target, count, settings);
            case DISMANTLE, FORCE_DISMANTLE -> slotActions.dismantleTower(player, target, count, packet.action() == FORCE_DISMANTLE);
            case HEATER -> slotActions.attachHeater(target, count, settings);
            case DETACH -> slotActions.detachHeater(player, target, count, settings);
            case POWER -> {
                var tower = slotActions.towerBay(target);
                yield tower == null ? Feedback.message("mcpl.error.selection") : Feedback.atNode(tower.power(count, settings), target - GRAPH_TARGET);
            }
            case GRAPH_ITEM -> slotActions.moveGraphItem(player, target, settings);
            case GRAPH_CONTAINER -> slotActions.moveContainer(player, target, count, settings);
            case GRAPH_DRAIN -> slotActions.drain(target, count);
            case GRAPH_DUMP -> Feedback.atNode(LineRecovery.graphDump(line, target, count, packet.options()), target >>> 4);
            case ROTARY_MODE -> Feedback.atNode(line.setRotaryMode(target - GRAPH_TARGET, settings), target - GRAPH_TARGET);
            case PACK -> Feedback.message(line.pack(player));
            default -> Feedback.message("mcpl.error.selection");
        };
        updateDelay = 0;
        broadcastChanges();
    }

    void applyDebugFill(Player player, LinePackets.DebugFill packet) {
        if (line == null || !stillValid(player) || packet.session() != session || packet.sequence() <= lastSequence) return;
        lastSequence = packet.sequence();
        var messages = new ArrayList<Component>();
        if (!LineDebugCommands.enabled(player)) {
            messages.add(Component.translatable("mcpl.debug.required"));
        } else if (packet.revision() != line.graphRevision()) {
            messages.add(Component.translatable("mcpl.graph.stale"));
        } else {
            try {
                var result = LineDebugCommands.fillController(line, packet.loadout(), messages::add);
                messages.addFirst(result.summary());
            } catch (CommandSyntaxException error) {
                messages.add(ComponentUtils.fromMessage(error.getRawMessage()));
            }
        }
        debugReply = LineMenuView.debugReply(packet.sequence(), messages);
        updateDelay = 0;
        broadcastChanges();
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
        return LineMenuView.build(line, owner, session, feedback, editError, debugReply);
    }
}
