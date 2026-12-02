package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.integration.MekDevices;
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
    @Nullable final LineBlockEntity line;
    private CompoundTag view = new CompoundTag();
    private String result = "";
    private int lastSequence;
    private int nextSequence;
    private int updateDelay;
    private boolean stagingVisible = true;
    private boolean playerSlotsVisible = true;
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

    public LinePackets.Command requestInstall(Node node, int slot, int amount, int group) {
        return request(INSTALL, node.ordinal() * DeviceBay.INPUTS + slot, amount, group);
    }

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
        int hotbar = slots.size() - Inventory.getSelectionSize();
        if (index < (playerOnly ? DeviceBay.SLOTS : 0) || index >= slots.size()
              || (!playerOnly && line != null && line.frozen())) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack previous = stack.copy();
        if (playerOnly) {
            if (index < hotbar ? !moveItemStackTo(stack, hotbar, slots.size(), false)
                  : !moveItemStackTo(stack, DeviceBay.SLOTS, hotbar, false)) return ItemStack.EMPTY;
        } else if (index < DeviceBay.SLOTS) {
            if (!moveItemStackTo(stack, DeviceBay.SLOTS, slots.size(), true)) return ItemStack.EMPTY;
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
            case MAINTAIN -> {
                var group = line.devices.groups.get(target);
                if (group == null || settings < 0 || settings >= 1024 || (settings & 15) > 8 || ((settings >> 4) & 15) > 8) {
                    yield "mcpl.error.selection";
                }
                yield line.devices.maintain(target, count, MekDevices.type(group.spec().type())
                      .spec(settings & 15, (settings >> 4) & 15, (settings & 256) != 0, (settings & 512) != 0));
            }
            case ASSEMBLE -> line.towers.assemble(target, settings, count);
            case DISMANTLE -> line.towers.dismantle(target);
            case HEATER -> line.towers.attach(target, settings);
            case DETACH -> line.towers.detach(target);
            case POWER -> line.towers.power(target, settings);
            case DRAIN -> LineRecovery.drain(line, count, target, settings);
            case CANCEL_BATCH -> LineRecovery.cancelBatch(line, target, settings != 0);
            case CANCEL_MAINTENANCE -> line.devices.cancelMaintenance();
            case PACK -> line.pack(player);
            default -> "mcpl.error.selection";
        };
        updateDelay = 0;
        broadcastChanges();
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
        data.putString("maintenance", line.devices.maintenanceStatus());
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
