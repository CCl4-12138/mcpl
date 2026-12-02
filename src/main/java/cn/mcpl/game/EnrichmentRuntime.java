package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.EnergyScheduler;
import cn.mcpl.core.Process;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.integration.MekDevices;
import java.util.ArrayList;
import java.util.List;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import mekanism.common.recipe.MekanismRecipeType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

/** Item buffers for the fixed raw iron enrichment preset. */
final class EnrichmentRuntime {
    private static final ResourceLocation RECIPE = ResourceLocation.fromNamespaceAndPath("mekanism", "processing/iron/dust/from_raw_ore");
    private static final ResourceLocation DUST = ResourceLocation.fromNamespaceAndPath("mekanism", "dust_iron");
    static final int BUFFER_CAPACITY = 4096;
    final Tank input = new Tank(BUFFER_CAPACITY);
    final Tank output = new Tank(BUFFER_CAPACITY);
    final FactoryInstallers installers;
    private final LineBlockEntity host;
    private final EnergyScheduler energy = new EnergyScheduler();

    private record Job(DeviceBay.Group group, Process process, int period, long cost, int maximum, boolean immediate) {}

    EnrichmentRuntime(LineBlockEntity host) {
        this.host = host;
        installers = new FactoryInstallers(host);
    }

    static ItemStack prototype(boolean input) {
        return new ItemStack(input ? Items.RAW_IRON : BuiltInRegistries.ITEM.get(DUST));
    }

    private Process recipe(Level level) {
        var actual = level.getRecipeManager().byKey(RECIPE).map(holder -> holder.value()).orElse(null);
        if (!(actual instanceof ItemStackToItemStackRecipe recipe) || recipe.getType() != MekanismRecipeType.ENRICHING.get()) return null;
        ItemStack raw = prototype(true);
        long needed = recipe.getInput().getNeededAmount(raw);
        if (needed <= 0 || needed > raw.getMaxStackSize()) return null;
        ItemStack result = recipe.getOutput(raw.copyWithCount((int) needed));
        return result.isEmpty() || !ItemStack.isSameItemSameComponents(prototype(false), result) ? null
              : Work.pair(input, needed, output, result.getCount());
    }

    String reason(Level level) {
        if (!host.canRun()) return "paused";
        if (host.devices.groups().isEmpty()) return "machine";
        Process recipe = recipe(level);
        if (recipe == null) return "recipe";
        if (input.amount() < recipe.inputs().get(input)) return "input";
        if (output.space() < recipe.outputs().get(output)) return "output";
        return host.devices.groups().stream().anyMatch(group -> MekDevices.enrichmentCost(group.spec()) <= host.battery.stored())
              ? "ready" : "power";
    }

    void tick(Level level) {
        installers.finish();
        if (!host.canRun()) return;
        Process recipe = recipe(level);
        List<Job> jobs = new ArrayList<>();
        List<EnergyScheduler.Request> demand = new ArrayList<>();
        for (DeviceBay.Group group : host.devices.groups()) {
            if (host.devices.waitingForMaintenance(group) || installers.holds(group)) continue;
            Job job = job(group, recipe);
            if (job == null) continue;
            if (job.cost() == 0) advance(job, job.maximum());
            else {
                jobs.add(job);
                demand.add(new EnergyScheduler.Request(group.id(), job.cost(), job.maximum()));
            }
        }
        int[] grants = energy.allocate(demand, host.battery.stored(), host.battery.capacity());
        for (int i = 0; i < grants.length; i++) if (grants[i] > 0) advance(jobs.get(i), grants[i]);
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
        return maximum == 0 ? null : new Job(group, recipe, period, MekDevices.enrichmentCost(group.spec()), maximum, period == 1);
    }

    private void advance(Job job, int grant) {
        var group = job.group();
        if (job.immediate()) {
            int count = (int) job.process().limit(grant);
            if (count > 0 && job.process().execute(count, count * job.cost(), host.battery)) host.setChanged();
            return;
        }
        if (group.batch == null) {
            int participants = (int) job.process().limit(job.maximum());
            if (participants == 0) return;
            group.batch = Batch.start(job.process(), participants, job.period(), job.cost());
        }
        int count = Math.min(grant, group.batch.remaining());
        if (host.battery.spend(count * job.cost())) {
            group.batch.advance(count, job.period());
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
        for (DeviceBay.Group group : host.devices.groups()) {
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
            var group = host.devices.groups.get(entry.getInt("group"));
            if (group == null || group.batch != null) throw new IllegalArgumentException("Invalid enrichment batch group");
            group.batch = BatchSaves.load(entry, input, output, group.count() * group.channels());
        }
        installers.load(data.getCompound("installers"));
    }
}
