package cn.mcpl.game;

import cn.mcpl.McplMod;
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
    @Nullable final LineBlockEntity line;
    private CompoundTag view = new CompoundTag();
    private String result = "";
    private int lastSequence;
    private int nextSequence;
    private int updateDelay;
    private final Player owner;

    public LineMenu(int id, Inventory inventory) { this(id, inventory, null); }

    public LineMenu(int id, Inventory inventory, @Nullable LineBlockEntity line) {
        super(McplMod.LINE_MENU.get(), id);
        this.line = line;
        owner = inventory.player;
        ItemStackHandler items = line == null ? new ItemStackHandler(DeviceBay.SLOTS) : line.devices.items;
        for (int i = 0; i < DeviceBay.SLOTS; i++) {
            int index = i;
            addSlot(new SlotItemHandler(items, i, 9 + i % 9 * 18, 64 + i / 9 * 18 + (i >= DeviceBay.INPUTS ? 14 : 0)) {
                @Override public boolean mayPlace(ItemStack stack) { return index < DeviceBay.INPUTS && super.mayPlace(stack); }
            });
        }
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 9; column++) {
                addSlot(new Slot(inventory, 9 + row * 9 + column, 9 + column * 18, 149 + row * 18));
            }
        }
        for (int column = 0; column < 9; column++) addSlot(new Slot(inventory, column, 9 + column * 18, 207));
    }

    public CompoundTag view() { return view; }
    void acceptView(CompoundTag state) { if (state != null) view = state; }
    public LinePackets.Command request(int action, int target, int amount, int options) {
        return new LinePackets.Command(containerId, ++nextSequence, action, target, amount, options);
    }

    @Override public boolean stillValid(Player player) { return line == null || line.contains(player); }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        if (index < 0 || index >= slots.size()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack previous = stack.copy();
        if (index < DeviceBay.SLOTS) {
            if (!moveItemStackTo(stack, DeviceBay.SLOTS, slots.size(), true)) return ItemStack.EMPTY;
        } else if (!moveItemStackTo(stack, 0, DeviceBay.INPUTS, false)) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        slot.onTake(player, stack);
        if (line != null) line.setChanged();
        return previous;
    }

    void command(Player player, LinePackets.Command packet) {
        if (line == null || !stillValid(player) || packet.sequence() <= lastSequence) return;
        lastSequence = packet.sequence();
        int target = packet.target();
        int count = packet.amount();
        int settings = packet.options();
        result = switch (packet.action()) {
            case PAUSE -> { line.togglePause(); yield ""; }
            case REDSTONE -> { line.toggleRedstone(); yield ""; }
            case INSTALL -> line.devices.install(target, count, settings);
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
        data.putLong("water", line.water.amount());
        data.putLong("energy", line.battery.stored());
        data.putLong("capacity", line.battery.capacity());
        data.putLong("fuel", line.fuel.amount());
        data.putLong("oxygen", line.oxygen.amount());
        data.putBoolean("paused", line.paused());
        data.putBoolean("redstone", line.redstoneControl());
        data.putBoolean("enabled", line.canRun());
        data.putString("result", result);
        ListTag groups = new ListTag();
        for (var group : line.devices.groups()) {
            CompoundTag entry = DeviceBay.writeSpec(group.spec());
            entry.putInt("id", group.id());
            entry.putInt("count", group.count());
            entry.putInt("idle", group.idle());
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
        if (!data.equals(view)) {
            view = data;
            PacketDistributor.sendToPlayer(player, new LinePackets.View(containerId, data));
        }
    }
}
