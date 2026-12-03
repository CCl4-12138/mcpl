package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.EnergyScheduler;
import cn.mcpl.core.Process;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.game.GraphDefinition.Machine;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.List;
import java.util.function.LongSupplier;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import mekanism.common.recipe.MekanismRecipeType;
import mekanism.common.tier.FactoryTier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

/** Shared timed processing for single-item recipes and their factories. */
final class ItemMachineRuntime {
    static final ResourceLocation RECIPE = ResourceLocation.fromNamespaceAndPath("mekanism", "processing/iron/dust/from_raw_ore");
    private static final ResourceLocation DUST = ResourceLocation.fromNamespaceAndPath("mekanism", "dust_iron");
    static final int BUFFER_CAPACITY = 4096;
    final Tank input;
    final Tank output;
    final FactoryInstallers installers;
    final DeviceBay devices;
    private final LineBlockEntity host;
    private final int node;
    private final Type type;
    private final ResourceLocation recipeId;
    private final ItemStack inputItem;
    private final ItemStack outputItem;
    private final EnergyScheduler energy = new EnergyScheduler();

    private record Job(DeviceBay.Group group, Process process, int period, long cost, int maximum, boolean immediate) {}

    ItemMachineRuntime(LineBlockEntity host) {
        this(host, host.devices, 0, Type.ENRICHER, RECIPE, prototype(true), prototype(false));
    }

    ItemMachineRuntime(LineBlockEntity host, DeviceBay devices, int node, Type type, ResourceLocation recipeId,
          ItemStack inputItem, ItemStack outputItem) {
        this(host, devices, node, type, recipeId, inputItem, outputItem, null, false);
    }

    ItemMachineRuntime(LineBlockEntity host, DeviceBay devices, int node, Type type, ResourceLocation recipeId,
          ItemStack inputItem, ItemStack outputItem, ItemMachineRuntime previous, boolean sameStores) {
        this.host = host;
        this.devices = devices;
        this.node = node;
        this.type = type;
        this.recipeId = recipeId;
        this.inputItem = inputItem;
        this.outputItem = outputItem;
        LongSupplier capacity = () -> devices.bufferCapacity(BUFFER_CAPACITY);
        long maximum = (long) BUFFER_CAPACITY * DeviceBay.MAX_DEVICES * FactoryTier.ULTIMATE.processes;
        input = sameStores && previous != null ? previous.input : node == 0 ? new Tank(BUFFER_CAPACITY) : new Tank(capacity, maximum);
        output = sameStores && previous != null ? previous.output : node == 0 ? new Tank(BUFFER_CAPACITY) : new Tank(capacity, maximum);
        installers = previous == null ? new FactoryInstallers(host, devices, type) : previous.installers;
    }

    static ItemStack prototype(boolean input) {
        return new ItemStack(input ? Items.RAW_IRON : BuiltInRegistries.ITEM.get(DUST));
    }

    private static ItemStackToItemStackRecipe recipe(Level level, ResourceLocation id, Type type) {
        var machine = switch (type) {
            case CRUSHER -> Machine.CRUSHING;
            case SMELTER -> Machine.SMELTING;
            default -> Machine.ENRICHING;
        };
        var holder = GraphRecipes.holder(level, machine, id);
        var actual = holder == null ? null : holder.value();
        var expected = switch (machine) {
            case CRUSHING -> MekanismRecipeType.CRUSHING;
            case SMELTING -> MekanismRecipeType.SMELTING;
            default -> MekanismRecipeType.ENRICHING;
        };
        return actual instanceof ItemStackToItemStackRecipe recipe && recipe.getType() == expected.get() ? recipe : null;
    }

    static ItemStack recipeOutput(Level level, ResourceLocation id, Type type, ItemStack raw) {
        var recipe = recipe(level, id, type);
        if (recipe == null) return ItemStack.EMPTY;
        long needed = recipe.getInput().getNeededAmount(raw);
        return needed <= 0 || needed > raw.getMaxStackSize() ? ItemStack.EMPTY : recipe.getOutput(raw.copyWithCount((int) needed));
    }

    private Process recipe(Level level) {
        var recipe = recipe(level, recipeId, type);
        if (recipe == null) return null;
        ItemStack raw = inputItem;
        long needed = recipe.getInput().getNeededAmount(raw);
        if (needed <= 0 || needed > raw.getMaxStackSize()) return null;
        ItemStack result = recipe.getOutput(raw.copyWithCount((int) needed));
        return result.isEmpty() || !ItemStack.isSameItemSameComponents(outputItem, result) ? null
              : Work.pair(input, needed, output, result.getCount());
    }

    String reason(Level level) {
        if (!host.canRun()) return "paused";
        if (devices.groups().isEmpty()) return "machine";
        Process recipe = recipe(level);
        if (recipe == null) return "recipe";
        if (input.amount() < recipe.inputs().get(input)) return "input";
        if (output.space() < recipe.outputs().get(output)) return "output";
        return devices.groups().stream().anyMatch(group -> MekDevices.stepCost(type, group.spec()) <= host.battery.stored())
              ? "ready" : "power";
    }

    void tick(Level level) {
        schedule(host, level, List.of(this), energy);
    }

    static void schedule(LineBlockEntity host, Level level, List<ItemMachineRuntime> machines, EnergyScheduler energy) {
        var power = new LinePower();
        for (var machine : machines) machine.collect(level, power);
        power.apply(host, energy);
    }

    void collect(Level level, LinePower power) {
        installers.finish();
        if (!host.canRun()) return;
        Process recipe = recipe(level);
        for (DeviceBay.Group group : devices.groups()) {
            if (devices.waitingForMaintenance(group) || installers.holds(group)) continue;
            Job job = job(group, recipe);
            if (job != null) power.request(node, group.id(), job.cost(), job.maximum(), grant -> advance(job, grant, power));
        }
    }

    private Job job(DeviceBay.Group group, Process recipe) {
        if (group.batch != null) {
            return new Job(group, null, group.batch.period(), group.batch.stepCost(), group.batch.remaining(), false);
        }
        if (recipe == null) return null;
        int lanes = group.count() * group.channels();
        int period = MekDevices.enrichmentPeriod(group.spec());
        int operations = MekDevices.enrichmentOperations(group.spec());
        int maximum = (int) recipe.limit((long) lanes * operations);
        return maximum == 0 ? null : new Job(group, recipe, period, MekDevices.stepCost(type, group.spec()), maximum, period == 1);
    }

    private void advance(Job job, int grant, LinePower power) {
        grant = power.limit(grant);
        if (grant == 0) return;
        var group = job.group();
        if (job.immediate()) {
            int count = (int) job.process().limit(grant);
            if (count > 0 && job.process().execute(count, count * job.cost(), host.battery)) {
                power.used(count);
                host.setChanged();
            }
            return;
        }
        if (group.batch == null) {
            int participants = (int) job.process().limit(power.limit(job.maximum()));
            if (participants == 0) return;
            group.batch = Batch.start(job.process(), participants, job.period(), job.cost());
        }
        int count = Math.min(grant, group.batch.remaining());
        if (host.battery.spend(count * job.cost())) {
            group.batch.advance(count, job.period());
            power.used(count);
            if (group.batch.finished()) group.batch = null;
            host.setChanged();
        }
    }

    CompoundTag save() {
        CompoundTag data = new CompoundTag();
        data.putLong("input", input.amount());
        data.putLong("output", output.amount());
        data.putLong("power_cursor", energy.cursor());
        data.putLong("power_waiting", energy.waiting());
        ListTag entries = new ListTag();
        for (DeviceBay.Group group : devices.groups()) {
            if (group.batch == null) continue;
            var batch = BatchSaves.save(group.batch, input, output);
            batch.putInt("group", group.id());
            entries.add(batch);
        }
        data.put("batches", entries);
        data.put("installers", installers.save());
        return data;
    }

    void load(CompoundTag data) {
        input.restore(data.getLong("input"));
        output.restore(data.getLong("output"));
        energy.restore(data.getLong("power_cursor"), data.contains("power_waiting") ? data.getLong("power_waiting") : -1);
        for (Tag raw : data.getList("batches", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            var group = devices.groups.get(entry.getInt("group"));
            if (group == null || group.batch != null) throw new IllegalArgumentException("Invalid enrichment batch group");
            group.batch = BatchSaves.load(entry, input, output, group.count() * group.channels());
        }
        installers.load(data.getCompound("installers"));
    }
}
