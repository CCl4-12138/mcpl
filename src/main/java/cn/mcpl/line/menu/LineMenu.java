package cn.mcpl.line.menu;

import cn.mcpl.network.DebugLoadout;
import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.graph.LinePort;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.network.LinePackets;
import cn.mcpl.network.ProductionPackets;
import cn.mcpl.line.processing.ProductionSettings;
import cn.mcpl.line.processing.ProductionReport;
import cn.mcpl.line.recovery.ForcedNodeRemoval;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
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
    // 背包来源使用非负槽号，-1 已表示整组光标物品。右键单独编码，数量由服务端计算。
    public static final int SLOT_RIGHT = -2;
    public static final int GRAPH_ITEM = 34;
    public static final int GRAPH_DRAIN = 35;
    public static final int GRAPH_DUMP = 36;
    public static final int ROTARY_MODE = 37;
    public static final int GRAPH_CONTAINER = 38;
    public static final int DASHBOARD_MOVE = 39;
    public static final int TOGGLE_EJECT = 40;
    public static final int NODE_MOVE = 41;
    public static final int TANK_MOVE = 42;
    public static final int HEAT_ALL = 43;
    public static final int HEAT_FILL = 44;
    public static final int HEAT_RETURN = 45;
    public static final int ASSEMBLE_HEATED = 46;
    public static final int LOAD_TARGET = 47;
    public static final int GRAPH_TARGET = 65_536;
    private static final int PLAYER_END = Inventory.INVENTORY_SIZE;
    private final @Nullable ServerAccess server;
    private CompoundTag view = new CompoundTag();
    private GraphDefinition graphDefinition = GraphDefinition.EMPTY;
    private Feedback feedback = Feedback.EMPTY;
    private String editError = "";
    // 编辑回执独立保留，避免后续槽位操作的通用提示覆盖编辑结果。
    private int editSequence;
    private Feedback editFeedback = Feedback.EMPTY;
    private long previewSequence;
    private RemovalRequest pendingRemoval;
    public static final int REVIEW_TARGET = 5, APPLY_TARGET = 6, CLEAR_TARGET = 7, COPY_TARGET = 8;
    public static final int APPLY_PRODUCTION = 9;
    private String blueprintReply = "";
    private TargetPreview pendingTarget;

    /** 确认只接受本菜单最近一次预览的序号，客户端不能在确认时替换蓝图内容。 */
    private record TargetPreview(int sequence, long revision, String text) {}

    /** 预览绑定当前菜单和原始编辑内容。确认包只携带一次性编号，不能替换待删除节点。 */
    private record RemovalRequest(long token, long expires, long revision, GraphDefinition graph, Set<Integer> ids,
                                  ForcedNodeRemoval impact, CompoundTag view) {}
    private CompoundTag debugReply = new CompoundTag();
    private int lastSequence;
    private int nextSequence;
    private int productionSequence;
    private ProductionPackets.Reply productionReply;
    private ProductionPreview pendingProduction;

    /** 只接受本次菜单最近一次成功计算的蓝图，客户端确认时仅回传计算序号。 */
    private record ProductionPreview(ProductionPackets.Request request, String text) {}
    private long lastPlanTick = Long.MIN_VALUE;
    private int updateDelay;
    private boolean playerSlotsVisible = true;
    private final Player owner;
    private final long session;

    /** 携带操作结果的翻译键、关联节点和可选的详细说明。 */
    public record Feedback(String key, String node, @Nullable Component detail) {
        public static final Feedback EMPTY = new Feedback("", "", null);

        public static Feedback message(String key) {
            return key.isEmpty() ? EMPTY : new Feedback(key, "", null);
        }

        public static Feedback atNode(String key, int node) {
            return atNode(key, node, null);
        }

        public static Feedback atNode(String key, int node, @Nullable Component detail) {
            return new Feedback(key, Integer.toString(node), detail);
        }
    }

    /**
     * 菜单所需的控制器操作和同步数据。实现由控制器提供，菜单在调用前验证会话、权限和图版本。
     * 快照可以交给网络层处理，存取操作只由服务端实现直接访问设备和库存。
     */
    public interface ServerAccess {
        boolean owns(LineMenu menu, Player player);
        void close(LineMenu menu);
        boolean frozen();
        long revision();
        CompoundTag production(ProductionPackets.Request request);
        void applyProduction(String target);
        ForcedNodeRemoval replaceGraph(GraphDefinition graph, Set<Integer> forcedRemovals, Player player, ForcedNodeRemoval approved);
        void importBlueprint(LineBlueprint blueprint);
        String copyTarget();
        void target(BalancedBlueprint plan, boolean apply);
        void clearTarget();
        Feedback command(LineMenu menu, Player player, LinePackets.Command packet, int options);
        Feedback quickMove(LineMenu menu, Player player, LinePackets.Command packet, Slot source);
        Feedback applyUpgrades(LineMenu menu, LinePackets.UpgradePlan request);
        java.util.List<Component> debugFill(Player player, LinePackets.DebugFill packet);
        CompoundTag snapshot(Player owner);
    }

    public static void registerPackets(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(LinePackets.PROTOCOL_VERSION);
        registrar.playToServer(ProductionPackets.Request.TYPE, ProductionPackets.Request.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()
                  && context.player() instanceof ServerPlayer player) {
                var reply = menu.calculate(player, data);
                if (reply != null) PacketDistributor.sendToPlayer(player, reply);
            }
        });
        registrar.playToClient(ProductionPackets.Reply.TYPE, ProductionPackets.Reply.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()
                  && data.session() == menu.view.getLong("session") && data.sequence() == menu.productionSequence) {
                menu.productionReply = data;
            }
        });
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

    public LineMenu(int id, Inventory inventory, @Nullable ServerAccess server) {
        super(McplMod.LINE_MENU.get(), id);
        this.server = server;
        owner = inventory.player;
        session = server == null ? 0 : java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        LineMenuSlots.addPlayerSlots(inventory, this::addSlot, () -> playerSlotsVisible);
    }

    /** 仅调整客户端背包布局，服务端仍使用原槽序处理快捷移动。 */
    public void positionPlayerSlots(int firstX) {
        if (server == null) LineMenuSlots.positionPlayerSlots(this, firstX, () -> playerSlotsVisible);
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

    /** 只发送规划候选，服务端用自己的运行图、设备和额度重新计算。 */
    public int requestProduction(ProductionSettings settings) {
        var choices = graphDefinition().nodes().stream().filter(n -> !n.external() && n.machine().device() != null)
              .map(n -> ProductionPackets.Choice.of(n.id(), settings.candidate(n))).toList();
        productionReply = null;
        productionSequence = ++nextSequence;
        PacketDistributor.sendToServer(new ProductionPackets.Request(containerId, view.getLong("session"), productionSequence,
              view.getLong("graph_revision"), settings.outlet(), settings.amount(), settings.unit().name(), choices));
        return productionSequence;
    }

    public @Nullable CompoundTag productionResult(int sequence) {
        if (productionReply == null || productionReply.sequence() != sequence) return null;
        return productionReply.revision() == view.getLong("graph_revision") ? productionReply.data()
              : ProductionReport.error("stale", 0);
    }

    /** 只读操作也须验证会话，限制为每个菜单每世界刻最多执行一次整图反推。 */
    @Nullable ProductionPackets.Reply calculate(Player player, ProductionPackets.Request packet) {
        if (server == null || !stillValid(player) || packet.menu() != containerId || packet.session() != session
              || packet.sequence() <= lastSequence) return null;
        lastSequence = packet.sequence();
        pendingProduction = null;
        long tick = player.level().getGameTime();
        CompoundTag result;
        if (server.frozen() || server.revision() != packet.revision()) result = ProductionReport.error("stale", 0);
        else if (lastPlanTick == tick) result = ProductionReport.error("busy", 0);
        else {
            lastPlanTick = tick;
            result = server.production(packet);
            if (result.contains("blueprint")) pendingProduction = new ProductionPreview(packet, result.getString("blueprint"));
        }
        return new ProductionPackets.Reply(containerId, session, packet.sequence(), packet.revision(), result);
    }

    public LinePackets.DebugFill debugFillRequest(DebugLoadout loadout) {
        return new LinePackets.DebugFill(containerId, view.getLong("session"), ++nextSequence, view.getLong("graph_revision"), loadout);
    }

    LinePackets.UpgradePlan upgradeRequest(int node, java.util.List<UpgradeTarget> targets) {
        return new LinePackets.UpgradePlan(containerId, view.getLong("session"), ++nextSequence, node, view.getLong("graph_revision"), targets);
    }

    public void requestUpgrades(int node, java.util.List<UpgradeTarget> targets) {
        if (view.getLong("session") != 0 && !targets.isEmpty()) PacketDistributor.sendToServer(upgradeRequest(node, targets));
    }

    void applyUpgrades(Player player, LinePackets.UpgradePlan request) {
        if (server == null || server.frozen() || !stillValid(player) || request.session() != session
              || request.sequence() <= lastSequence || request.revision() != server.revision()) return;
        lastSequence = request.sequence();
        feedback = server.applyUpgrades(this, request);
        updateDelay = 0;
        broadcastChanges();
    }

    /** 同一份草稿可以反复提交，图版本无法区分上次失败与本次回执。 */
    public boolean hasEditReply(int sequence) {
        return sequence > 0 && view.getInt("edit_sequence") == sequence;
    }

    /** 返回本次编辑序号，尚未取得会话时返回零。 */
    public int requestGraph(GraphDefinition graph, long revision, Set<Integer> forcedRemovals) {
        if (view.getLong("session") == 0) return 0;
        String json = GraphDefinition.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, graph).getOrThrow().toString();
        PacketDistributor.sendToServer(new LinePackets.Edit(containerId, view.getLong("session"), ++nextSequence, revision, forcedRemovals.isEmpty() ? 0 : 2, json, forcedRemovals));
        return nextSequence;
    }

    public int confirmRemoval(long revision, long token, boolean confirm) {
        PacketDistributor.sendToServer(new LinePackets.Edit(containerId, view.getLong("session"), ++nextSequence, revision,
              confirm ? 3 : 4, Long.toString(token), Set.of()));
        return nextSequence;
    }

    public int requestBlueprint(String text, long revision) {
        return requestBlueprint(text, revision, 1);
    }

    public int requestBlueprint(String text, long revision, int kind) {
        if (view.getLong("session") == 0 || text.length() > LineBlueprint.MAX_TEXT) return 0;
        PacketDistributor.sendToServer(new LinePackets.Edit(containerId, view.getLong("session"), ++nextSequence, revision, kind, text, Set.of()));
        return nextSequence;
    }

    /** 按客户端打开草稿时的图版本提交编辑，并立即同步结果供界面更新。 */
    void applyGraph(Player player, LinePackets.Edit request) {
        if (server == null || !stillValid(player) || request.session() != session) return;
        // 迟到或重复的请求不能取消正在等待确认的预览。
        if (request.sequence() <= editSequence) return;
        editSequence = request.sequence();
        editError = "";
        var target = pendingTarget;
        var production = pendingProduction;
        pendingProduction = null;
        pendingTarget = null;
        blueprintReply = "";
        var previous = pendingRemoval;
        pendingRemoval = null;
        if (server.frozen()) feedback = Feedback.message("mcpl.graph.frozen");
        else if (request.revision() != server.revision()) feedback = Feedback.message("mcpl.graph.stale");
        else {
            try {
                if (request.kind() >= REVIEW_TARGET && !request.forcedRemovals().isEmpty()) {
                    throw new IllegalArgumentException("Blueprint actions cannot force removal");
                }
                switch (request.kind()) {
                    case APPLY_PRODUCTION -> {
                        // 安装设备、升级或改变加热功率不一定改变布局版本，确认前重新求解并逐字核对。
                        if (production == null || production.request.revision() != request.revision()
                              || !Integer.toString(production.request.sequence()).equals(request.graph())
                              || !production.text.equals(server.production(production.request).getString("blueprint"))) {
                            throw new IllegalArgumentException("Expired production preview");
                        }
                        server.applyProduction(production.text);
                    }
                    case REVIEW_TARGET -> {
                        var plan = BalancedBlueprint.decode(request.graph());
                        server.target(plan, false);
                        blueprintReply = plan.encode();
                        pendingTarget = new TargetPreview(request.sequence(), request.revision(), blueprintReply);
                    }
                    case APPLY_TARGET -> {
                        if (target == null || target.revision != request.revision() || !Integer.toString(target.sequence).equals(request.graph())) {
                            throw new IllegalArgumentException("Invalid blueprint preview");
                        }
                        server.target(BalancedBlueprint.decode(target.text), true);
                    }
                    case CLEAR_TARGET -> server.clearTarget();
                    case COPY_TARGET -> blueprintReply = server.copyTarget();
                    case 0, 2 -> {
                        if ((request.kind() == 0) != request.forcedRemovals().isEmpty()) throw new IllegalArgumentException("Invalid preview request");
                        var json = com.google.gson.JsonParser.parseString(request.graph());
                        var graph = GraphDefinition.CODEC.parse(com.mojang.serialization.JsonOps.INSTANCE, json).getOrThrow(IllegalArgumentException::new);
                        var impact = server.replaceGraph(graph, request.forcedRemovals(), player, null);
                        if (impact != null) stageRemoval(graph, request.forcedRemovals(), impact, false);
                    }
                    case 3, 4 -> {
                        if (previous == null || previous.revision != request.revision() || !request.forcedRemovals().isEmpty()
                              || !Long.toString(previous.token).equals(request.graph())) throw new IllegalArgumentException("Invalid preview");
                        if (request.kind() == 3) {
                            boolean expired = net.minecraft.Util.getMillis() >= previous.expires;
                            var impact = server.replaceGraph(previous.graph, previous.ids, player, expired ? null : previous.impact);
                            if (impact != null) stageRemoval(previous.graph, previous.ids, impact, true);
                        }
                    }
                    case 1 -> {
                        if (!request.forcedRemovals().isEmpty()) throw new IllegalArgumentException("Blueprint imports cannot remove equipment");
                        server.importBlueprint(LineBlueprint.decode(request.graph()));
                    }
                    default -> throw new IllegalArgumentException("Unknown graph edit");
                }
                feedback = Feedback.message(pendingRemoval != null ? "mcpl.loss.review"
                      : request.kind() == APPLY_PRODUCTION ? "mcpl.production.applied"
                      : request.kind() == REVIEW_TARGET ? "mcpl.plan.preview"
                      : request.kind() == COPY_TARGET ? "mcpl.plan.copied"
                      : request.kind() == CLEAR_TARGET ? "mcpl.plan.cleared"
                      : request.kind() == 4 ? "mcpl.loss.cancelled" : "mcpl.graph.applied");
            } catch (GraphDraft.Problem problem) {
                feedback = Feedback.atNode(problem.key(), problem.node());
            } catch (IllegalArgumentException | IllegalStateException | com.google.gson.JsonParseException error) {
                String detail = error.getMessage();
                editError = detail == null ? "" : detail.substring(0, Math.min(160, detail.length()));
                feedback = Feedback.message(request.kind() == APPLY_PRODUCTION ? "mcpl.production.error.stale" : "mcpl.graph.rejected");
            }
        }
        editFeedback = feedback;
        updateDelay = 0;
        broadcastChanges();
    }

    private void stageRemoval(GraphDefinition graph, Set<Integer> ids, ForcedNodeRemoval impact, boolean changed) {
        long token = ++previewSequence;
        pendingRemoval = new RemovalRequest(token, net.minecraft.Util.getMillis() + 60_000, server.revision(), graph, ids,
              impact, impact.preview(token, ids.size(), changed));
    }

    public boolean isOpen() { return stillValid(owner); }

    @Override
    public boolean stillValid(Player player) {
        return server == null || player == owner && player.containerMenu == this && player.isAlive()
              && !(player instanceof ServerPlayer server && server.hasDisconnected())
              && server.owns(this, player);
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (server != null && player == owner) server.close(this);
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
        if (server == null || !stillValid(player) || packet.session() != session || packet.sequence() <= lastSequence) return;
        if (server.frozen() && packet.action() != PACK && packet.action() != MOVE_PLAYER_ITEM && packet.action() != DASHBOARD_MOVE
              && packet.action() != NODE_MOVE && packet.action() != TANK_MOVE) return;
        // 节点和端口编号依赖图版本；旧界面的请求可能指向换图后的其他库存。
        if ((packet.target() >= GRAPH_TARGET || packet.action() == GRAPH_ITEM || packet.action() == GRAPH_DRAIN || packet.action() == GRAPH_DUMP
              || packet.action() == GRAPH_CONTAINER || packet.action() == TANK_MOVE || packet.action() == LOAD_TARGET)
              && packet.revision() != server.revision()) return;
        int target = packet.target();
        int settings = (int) packet.options();
        if (packet.action() != GRAPH_DUMP && settings != packet.options()) return;
        // 通过校验后立即消费序号。即使随后存取失败，同一请求也不能再执行一次。
        lastSequence = packet.sequence();
        if (packet.action() == MOVE_PLAYER_ITEM || packet.action() == DASHBOARD_MOVE || packet.action() == NODE_MOVE || packet.action() == TANK_MOVE) {
            if (packet.action() == MOVE_PLAYER_ITEM) quickMoveStack(player, target);
            else {
                var reply = LineMenuSlots.quickMove(this, server, player, packet, settings);
                if (reply != null) {
                    feedback = reply;
                    updateDelay = 0;
                }
            }
            broadcastChanges();
            return;
        }
        feedback = server.command(this, player, packet, settings);
        updateDelay = 0;
        broadcastChanges();
    }

    void applyDebugFill(Player player, LinePackets.DebugFill packet) {
        if (server == null || !stillValid(player) || packet.session() != session || packet.sequence() <= lastSequence) return;
        lastSequence = packet.sequence();
        debugReply = LineMenuView.debugReply(packet.sequence(), server.debugFill(player, packet));
        updateDelay = 0;
        broadcastChanges();
    }

    @Override public void broadcastChanges() {
        super.broadcastChanges();
        if (server == null || --updateDelay > 0) return;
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
        var data = LineMenuView.build(server.snapshot(owner), session, feedback, editError, debugReply);
        data.putInt("edit_sequence", editSequence);
        data.putString("edit_result", editFeedback.key());
        data.putString("edit_node", editFeedback.node());
        if (pendingRemoval != null) data.put("removal_preview", pendingRemoval.view);
        if (!blueprintReply.isEmpty()) data.putString("blueprint_reply", blueprintReply);
        return data;
    }
}
