package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import mekanism.api.Upgrade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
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
    public static final int INSTALL = 2;
    public static final int REMOVE = 3;
    public static final int MAINTAIN = 4;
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
    public static final int NODE_REMOVE = 16;
    public static final int NODE_UPGRADE = 17;
    private static final int PLAYER_END = DeviceBay.SLOTS + Inventory.INVENTORY_SIZE;
    @Nullable final LineBlockEntity line;
    private CompoundTag view = new CompoundTag();
    private String result = "";
    private String resultNode = "";
    private int lastSequence;
    private int nextSequence;
    private int updateDelay;
    private boolean stagingVisible = true;
    private boolean playerSlotsVisible = true;
    private @Nullable Type visibleReturns;
    private final Player owner;
    private final long session;

    public LineMenu(int id, Inventory inventory) { this(id, inventory, null); }

    public LineMenu(int id, Inventory inventory, @Nullable LineBlockEntity line) {
        super(McplMod.LINE_MENU.get(), id);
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
        for (Type type : DeviceBay.NODE_TYPES) {
            ItemStackHandler returns = line == null ? new ItemStackHandler(DeviceBay.NODE_RETURNS) : line.devices.returns(type);
            for (int i = 0; i < DeviceBay.NODE_RETURNS; i++) {
                addSlot(new SlotItemHandler(returns, i, 9 + i * 18, 113) {
                    @Override public boolean mayPlace(ItemStack stack) { return false; }
                    @Override public boolean mayPickup(Player player) { return line == null || !line.frozen(); }
                    @Override public boolean isActive() { return visibleReturns == type; }
                });
            }
        }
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

    public void showNodeReturns(@Nullable Type type) { visibleReturns = type; }
    public static boolean isPlayerSlot(int index) { return index >= DeviceBay.SLOTS && index < PLAYER_END; }

    public CompoundTag view() { return view; }
    void acceptView(CompoundTag state) { if (state != null) view = state; }
    public LinePackets.Command request(int action, int target, int amount, int options) {
        return new LinePackets.Command(containerId, view.getLong("session"), ++nextSequence, action, target, amount, options);
    }

    @Override public boolean stillValid(Player player) { return line == null || line.contains(player); }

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
            case INSTALL -> {
                var nodes = Node.values();
                if (target < 0 || target / DeviceBay.INPUTS >= nodes.length) yield "mcpl.error.selection";
                var device = nodes[target / DeviceBay.INPUTS].device();
                if (device == null) yield "mcpl.error.selection";
                yield line.devices.install(target % DeviceBay.INPUTS, count, settings, device);
            }
            case REMOVE -> line.devices.remove(target, count);
            case NODE_INSTALL -> installFromPlayer(target, count, settings);
            case NODE_REMOVE -> removeFromNode(target, count, settings == 1);
            case NODE_UPGRADE -> upgradeFromPlayer(target, count, settings);
            case MAINTAIN -> {
                var group = line.devices.groups.get(target);
                if (group == null || settings < 0 || settings >= 1024 || (settings & 15) > 8 || ((settings >> 4) & 15) > 8) {
                    yield "mcpl.error.selection";
                }
                yield line.devices.maintain(target, count, MekDevices.type(group.spec().type())
                      .spec(settings & 15, (settings >> 4) & 15, (settings & 256) != 0, (settings & 512) != 0));
            }
            case ASSEMBLE -> {
                if (target == 0 || target == 1) resultNode = target == 0 ? Node.BRINE.key() : Node.DISTILL.key();
                yield line.towers.assemble(target, settings, count, ItemPlan.backpack(player.getInventory()));
            }
            case DISMANTLE -> {
                setTowerResult(target);
                yield line.towers.dismantle(target, ItemPlan.backpack(player.getInventory()));
            }
            case HEATER -> {
                setTowerResult(target);
                yield attachHeater(target, settings);
            }
            case DETACH -> {
                setTowerResult(target);
                yield getCarried().isEmpty() ? line.towers.detach(target, this::setCarried) : "mcpl.error.selection";
            }
            case POWER -> {
                setTowerResult(target);
                yield line.towers.power(target, settings);
            }
            case DRAIN -> LineRecovery.drain(line, count, target, settings);
            case CANCEL_BATCH -> LineRecovery.cancelBatch(line, target, settings != 0);
            case CANCEL_MAINTENANCE -> line.devices.cancelMaintenance();
            case PACK -> line.pack(player);
            default -> "mcpl.error.selection";
        };
        updateDelay = 0;
        broadcastChanges();
    }

    private void setTowerResult(int id) {
        var tower = line.towers.towers.get(id);
        if (tower != null) resultNode = tower.stage == 0 ? Node.BRINE.key() : Node.DISTILL.key();
    }

    private String attachHeater(int id, int source) {
        if (source != -1 && !isPlayerSlot(source)) return "mcpl.error.selection";
        Slot slot = source == -1 ? null : slots.get(source);
        ItemStack stack = slot == null ? getCarried() : slot.getItem();
        String status = line.towers.attach(id, stack);
        if (status.equals("mcpl.ok.heater")) {
            ItemStack remainder = stack.copyWithCount(stack.getCount() - 1);
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
        }
        return status;
    }

    private String installFromPlayer(int node, int count, int source) {
        var nodes = Node.values();
        if (node < 0 || node >= nodes.length || nodes[node].device() == null || (source != -1 && !isPlayerSlot(source)) || count < 0) {
            return "mcpl.error.selection";
        }
        resultNode = nodes[node].device().key();
        Slot slot = source == -1 ? null : slots.get(source);
        ItemStack stack = slot == null ? getCarried() : slot.getItem();
        int installed = count == 0 ? stack.getCount() : count;
        String status = line.devices.installDirect(stack, installed, nodes[node].device());
        if (status.equals("mcpl.ok.installed")) {
            ItemStack remainder = stack.copyWithCount(stack.getCount() - installed);
            if (slot == null) setCarried(remainder);
            else slot.setByPlayer(remainder);
        }
        return status;
    }

    private String removeFromNode(int id, int count, boolean toCursor) {
        var group = line.devices.groups.get(id);
        if (group == null || (toCursor && (count != 1 || !getCarried().isEmpty()))) return "mcpl.error.selection";
        var spec = group.spec();
        resultNode = spec.type();
        String status = line.devices.remove(id, count, true);
        if (toCursor && status.equals("mcpl.ok.removed")) {
            var returns = line.devices.returns(MekDevices.type(spec.type()));
            ItemStack prototype = MekDevices.make(spec, 1);
            for (int i = 0; i < returns.getSlots(); i++) {
                if (ItemStack.isSameItemSameComponents(prototype, returns.getStackInSlot(i))) {
                    setCarried(returns.extractItem(i, 1, false));
                    break;
                }
            }
        }
        return status;
    }

    private String upgradeFromPlayer(int id, int count, int settings) {
        var group = line.devices.groups.get(id);
        if (group == null || count <= 0 || count > group.count() || settings < 0 || settings >= 64) return "mcpl.error.selection";
        int upgradeId = settings & 15;
        if (upgradeId >= Upgrade.values().length) return "mcpl.error.upgrades";
        Upgrade upgrade = Upgrade.values()[upgradeId];
        var spec = group.spec();
        resultNode = spec.type();
        if (!MekDevices.type(spec.type()).supports(upgrade)) return "mcpl.error.upgrades";
        boolean remove = (settings & 16) != 0;
        boolean fromInventory = (settings & 32) != 0;
        int level = MekDevices.counts(spec).getOrDefault(upgrade, 0) + (remove ? -1 : 1);
        if (level < 0 || level > MekDevices.upgradeLimit(upgrade)) return "mcpl.error.upgrades";
        ItemStack item = new ItemStack(MekDevices.upgradeItems().get(upgrade));
        ItemStack cursor = getCarried();
        if (!remove) {
            if (fromInventory) {
                if (!cursor.isEmpty() || inventoryPayment(item, count, false) != 0) return "mcpl.error.upgrades";
            } else if (!ItemStack.isSameItemSameComponents(item, cursor) || cursor.getCount() < count) return "mcpl.error.upgrades";
        }
        String status = line.devices.maintain(id, count, MekDevices.withUpgrade(spec, upgrade, level), true);
        if (!remove && (status.equals("mcpl.ok.maintained") || status.equals("mcpl.ok.queued"))) {
            if (fromInventory) inventoryPayment(item, count, true);
            else setCarried(cursor.copyWithCount(cursor.getCount() - count));
        }
        return status;
    }

    private int inventoryPayment(ItemStack item, int remaining, boolean consume) {
        for (int i = DeviceBay.SLOTS; i < PLAYER_END && remaining > 0; i++) {
            var slot = slots.get(i);
            ItemStack stack = slot.getItem();
            if (!ItemStack.isSameItemSameComponents(item, stack)) continue;
            int used = Math.min(stack.getCount(), remaining);
            if (consume) slot.setByPlayer(stack.copyWithCount(stack.getCount() - used));
            remaining -= used;
        }
        return remaining;
    }

    @Override public void broadcastChanges() {
        super.broadcastChanges();
        if (line == null || --updateDelay > 0) return;
        if (!(owner instanceof ServerPlayer player)) return;
        updateDelay = 5;
        CompoundTag data = new CompoundTag();
        data.putLong("session", session);
        data.putBoolean("frozen", line.frozen());
        for (FusionPort port : FusionPort.ALL) port.writeView(line, data);
        data.putLong("position", line.getBlockPos().asLong());
        data.putString("facing", line.facing().getSerializedName());
        data.putBoolean("paused", line.paused());
        data.putBoolean("redstone", line.redstoneControl());
        data.putBoolean("enabled", line.canRun());
        data.putString("result", result);
        data.putString("result_node", resultNode);
        data.putString("maintenance", line.devices.maintenanceStatus());
        data.putString("maintenance_node", line.devices.maintenanceNode());
        data.putBoolean("maintenance_pending", line.devices.hasMaintenance());
        ListTag groups = new ListTag();
        for (var group : line.devices.groups()) {
            CompoundTag entry = DeviceBay.writeSpec(group.spec());
            entry.putInt("id", group.id());
            entry.putInt("count", group.count());
            entry.putInt("idle", group.idle());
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
        data.put("groups", groups);
        ListTag towers = new ListTag();
        for (var tower : line.towers.towers.values()) {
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
        data.put("towers", towers);
        if (!line.frozen()) {
            long now = line.getLevel().getGameTime();
            data.putBoolean("processing", line.runtime.processedRecently(now));
            data.putBoolean("output_active", line.runtime.outputRecently(now));
            data.put("stages", line.runtime.telemetry.view());
            data.put("flows", line.runtime.flow.view());
            CompoundTag tanks = new CompoundTag();
            for (String key : LineRecovery.STORES) tanks.putLong(key, LineRecovery.store(line, key).amount());
            data.put("tanks", tanks);
        }
        if (!data.equals(view)) {
            view = data;
            PacketDistributor.sendToPlayer(player, new LinePackets.View(containerId, data));
        }
    }
}
