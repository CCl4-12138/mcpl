package cn.mcpl.line.processing;

import cn.mcpl.machine.ProcessingHost;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.core.LinePower;
import cn.mcpl.core.Batch;
import cn.mcpl.core.Process;
import cn.mcpl.core.LimitWindow;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.persistence.BatchSaves;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** 运行单输入物品工序及其工厂，按设备组计算并行加工、批次和耗电。 */
public final class ItemMachineRuntime {
    final Tank input;
    final Tank output;
    final FactoryInstallers installers;
    final DeviceBay devices;
    private final ProcessingHost host;
    private final int node;
    private final Machine machine;
    private final Type type;
    private final @Nullable ResourceLocation recipeId;
    private final ItemStack inputItem;
    // 只有完成扣料交付或推进在制进度才置位，零耗电加工也算实际运行。
    private int materialLimits;
    public int materialLimits() { return materialLimits; }

    private boolean advanced;
    private final ItemStack outputItem;

    /** 封装一次供电请求对应的设备组、加工周期和可执行数量。 */
    private record Job(DeviceBay.Group group, Process process, int period, long cost, int maximum, boolean immediate) {}

    public ItemMachineRuntime(ProcessingHost host, DeviceBay devices, int node, Machine machine, @Nullable ResourceLocation recipeId,
          ItemStack inputItem, ItemStack outputItem, Tank input, Tank output, ItemMachineRuntime previous) {
        this.host = host;
        this.devices = devices;
        this.node = node;
        this.machine = machine;
        type = machine.device();
        this.recipeId = recipeId;
        this.inputItem = inputItem;
        this.outputItem = outputItem;
        this.input = input;
        this.output = output;
        installers = previous == null ? devices.createInstallers() : previous.installers;
    }

    private static ItemStackToItemStackRecipe recipe(Level level, ResourceLocation id, Machine machine) {
        var holder = GraphRecipes.holder(level, machine, id);
        var actual = holder == null ? null : holder.value();
        return actual instanceof ItemStackToItemStackRecipe recipe && recipe.getType() == GraphRecipes.recipeType(machine) ? recipe : null;
    }

    Process recipe(Level level) {
        if (recipeId == null) return null;
        var recipe = recipe(level, recipeId, machine);
        if (recipe == null) return null;
        long needed = recipe.getInput().getNeededAmount(inputItem);
        if (needed <= 0 || needed > inputItem.getMaxStackSize()) return null;
        ItemStack result = recipe.getOutput(inputItem.copyWithCount((int) needed));
        return result.isEmpty() || !ItemStack.isSameItemSameComponents(outputItem, result) ? null
              : Work.pair(input, needed, output, result.getCount());
    }

    public DeviceBay devices() { return devices; }

    boolean advanced() { return advanced; }

    public String reason(Level level) {
        if (!host.canRun()) return "paused";
        if (recipeId == null) return "input";
        if (devices.groups().isEmpty()) return "machine";
        Process recipe = recipe(level);
        if (recipe == null) return "recipe";
        if (input.amount() < recipe.inputs().get(input)) return "input";
        if (output.space() < recipe.outputs().get(output)) return "output";
        return devices.groups().stream().anyMatch(group -> MekDevices.stepCost(type, group.spec()) <= host.battery().stored())
              ? "ready" : "power";
    }

    public void collect(Level level, LinePower power) {
        advanced = false;
        materialLimits = 0;
        installers.tick();
        if (!host.canRun()) return;
        Process recipe = recipe(level);
        if (recipe != null && !devices.groups().isEmpty()) {
            if (input.amount() < recipe.inputs().get(input)) materialLimits |= LimitWindow.INPUT;
            if (output.space() < recipe.outputs().get(output)) materialLimits |= LimitWindow.OUTPUT;
        }
        for (DeviceBay.Group group : devices.groups()) {
            if (devices.waitingForMaintenance(group) || installers.holds(group)) continue;
            try {
                Job job = job(group, recipe);
                if (job != null) power.request(node, group.id(), job.cost(), job.maximum(), job.period(), 1,
                      job.process() == null, () -> job.process() == null ? job.maximum() : (int) job.process().limit(job.maximum()),
                      grant -> advance(job, grant));
            } catch (ArithmeticException overflow) {
                power.markLimited(node);
            }
        }
    }

    private Job job(DeviceBay.Group group, Process recipe) {
        if (group.batch() != null) {
            // 在制批次沿用开工时保存的周期和耗电，即使当前配方重载为不可用也能继续结算。
            return new Job(group, null, group.batch().period(), group.batch().stepCost(), group.batch().remaining(), false);
        }
        if (recipe == null) return null;
        var work = MachineWork.of(machine, group.spec(), null);
        int period = work.period();
        long operations = group.theoreticalOperations(work.operationsPerChannel());
        int maximum = (int) recipe.limit(Math.min(Integer.MAX_VALUE, operations));
        return maximum == 0 ? null : new Job(group, recipe, period, MekDevices.stepCost(type, group.spec()), maximum, period == 1);
    }

    private void advance(Job job, int grant) {
        var group = job.group();
        if (job.immediate()) {
            // 同一节点的其他设备组可能已先处理，按当前库存收紧配额后再扣电和交付。
            int count = (int) job.process().limit(grant);
            if (count > 0 && job.process().execute(count, count * job.cost(), host.battery())) {
                group.recordWork(count, count * job.cost());
                advanced = true;
                host.setChanged();
            }
            return;
        }
        if (group.batch() == null) {
            int participants = (int) job.process().limit(job.maximum());
            if (participants == 0) return;
            group.setBatch(Batch.start(job.process(), participants, job.period(), job.cost()));
        }
        int count = Math.min(grant, group.batch().remaining());
        if (host.battery().spend(count * job.cost())) {
            advanced = true;
            group.recordWork(group.batch().advance(count, job.period()), count * job.cost());
            if (group.batch().finished()) group.setBatch(null);
            host.setChanged();
        }
    }

    public CompoundTag save() {
        CompoundTag data = new CompoundTag();
        data.putLong("input", input.amount());
        data.putLong("output", output.amount());
        ListTag entries = new ListTag();
        for (DeviceBay.Group group : devices.groups()) {
            if (group.batch() == null) continue;
            var batch = BatchSaves.save(group.batch(), input, output);
            batch.putInt("group", group.id());
            entries.add(batch);
        }
        data.put("batches", entries);
        data.put("installers", installers.save());
        return data;
    }

    public void load(CompoundTag data) {
        input.restore(data.getLong("input"));
        output.restore(data.getLong("output"));
        for (Tag raw : data.getList("batches", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            var group = devices.group(entry.getInt("group"));
            if (group == null || group.batch() != null) throw new IllegalArgumentException("Invalid item processing batch group");
            group.setBatch(BatchSaves.load(entry, input, output, group.operationsFor(group.count())));
        }
        installers.load(data.getCompound("installers"));
    }
}
