package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.DeviceSlot;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.persistence.DeviceSpecSaves;
import java.io.IOException;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 按运行环境枚举工序和实际可用的设备，防止增减机型时漏配配方或设备身份。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MachineDefinitionGameTests {
    private MachineDefinitionGameTests() {}

    @GameTest(template = "internal_test")
    public static void machinesAndInstalledVariantsRoundTrip(GameTestHelper helper) {
        helper.assertTrue(Machine.values().length == 25, "Review the machine coverage when adding a machine");
        for (var machine : Machine.values()) {
            helper.assertTrue(!GraphRecipes.choices(helper.getLevel(), machine).isEmpty(), "No recipes for " + machine);
            if (machine == Machine.EVAPORATING) continue;
            var type = machine.device();
            for (int slot = 0; slot <= 10; slot++) {
                var identity = DeviceSlot.decode(slot);
                if (!type.available(identity)) continue;
                var spec = type.spec(0, 0, false, false).withIdentity(identity);
                helper.assertTrue(identity.equals(type.identityOf(new ItemStack(type.item(identity))))
                      && identity.channels() == (slot > 8 ? 1 : 1 + slot * 2)
                      && identity.weight() == (slot == 9 ? 4 : 1)
                      && DeviceSpecSaves.read(DeviceSpecSaves.write(spec)).equals(spec),
                      "Invalid device mapping " + type + "/" + slot);
            }
        }
        helper.succeed();
    }

    /** 错误的变体或等级不能降级为普通设备，否则会在重存时损失真实的设备信息。 */
    @GameTest(template = "internal_test")
    public static void malformedDeviceIdentityPreservesSnapshot(GameTestHelper helper) throws IOException {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var registry = helper.getLevel().registryAccess();
        try (var in = MachineDefinitionGameTests.class.getResourceAsStream("/fixtures/mcpl/v1.0.1/devices.nbt")) {
            line.loadWithComponents(NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap()).getCompound("block"), registry);
        }
        var snapshot = line.saveCustomOnly(registry);
        var group = snapshot.getCompound("mcpl_state").getCompound("graph").getCompound("nodes")
              .getCompound("4").getCompound("devices").getList("groups", Tag.TAG_COMPOUND).getCompound(0);
        group.putInt("factory_tier", 1);
        for (String variant : new String[]{"large", "advanced_pump", "unknown"}) {
            group.putString("variant", variant);
            line.loadWithComponents(snapshot, registry);
            helper.assertTrue(line.frozen() && snapshot.equals(line.saveCustomOnly(registry)), "Invalid identity was rewritten");
        }
        helper.succeed();
    }

    /** 公开版混装样本在缺附属时必须原样保留，恢复附属后才能转换并取回真实设备。 */
    @GameTest(template = "internal_test")
    public static void migrateAddonDevicesOrFreezeOriginal(GameTestHelper helper) throws IOException {
        try (var in = MachineDefinitionGameTests.class.getResourceAsStream("/fixtures/mcpl/v1.0.1/addons.nbt")) {
            var fixture = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
            var registry = helper.getLevel().registryAccess();
            var block = fixture.getCompound("block");
            var expected = block.getCompound("mcpl_state").copy();
            var packed = ItemStack.parseOptional(registry, fixture.getCompound("item"));
            boolean available = Type.PUMP.available(DeviceIdentity.ADVANCED_PUMP) && Type.SEPARATOR.available(DeviceIdentity.LARGE);
            for (int i = 0; i < 3; i++) {
                var pos = new BlockPos(1 + i, 1, 1);
                helper.setBlock(pos, McplMod.CONTROLLER.get());
                LineBlockEntity line = helper.getBlockEntity(pos);
                if (i == 1) McplMod.CONTROLLER.get().setPlacedBy(helper.getLevel(), helper.absolutePos(pos), line.getBlockState(), null, packed);
                else line.loadWithComponents(block, registry);
                var saved = line.saveCustomOnly(registry);
                var state = saved.getCompound("mcpl_state");
                if (!available) {
                    helper.assertTrue(line.frozen() && state.equals(expected), "Missing addons rewrote legacy data");
                    continue;
                }
                // 公开版安装时将自带升级拆入共享池，尚未应用的升级必须保持待分配。
                var pumps = line.graph.nodes.get(2).devices();
                var pump = pumps.groups().iterator().next().spec();
                var separator = line.graph.nodes.get(3);
                helper.assertTrue(!line.frozen() && state.getInt("version") == 13 && line.deviceSlotsUsed() == 6
                      && pump.advancedPump() && !pump.filter() && pump.speed() == 0 && pump.energy() == 0
                      && pumps.withdrawable(Type.PUMP, Upgrade.FILTER) == 1 && pumps.withdrawable(Type.PUMP, Upgrade.SPEED) == 2
                      && pumps.withdrawable(Type.PUMP, Upgrade.ENERGY) == 1
                      && separator.input().amount() == 1234 && separator.devices().count() == 2,
                      "Migrated devices, upgrades or inventory changed");
                var groups = state.getCompound("graph").getCompound("nodes").getCompound("3").getCompound("processor")
                      .getCompound("devices").getList("groups", Tag.TAG_COMPOUND);
                helper.assertTrue(groups.size() == 2 && groups.stream().map(CompoundTag.class::cast)
                      .allMatch(group -> !group.contains("tier") && group.contains("factory_tier") && group.getInt("factory_tier") == 0)
                      && groups.stream().map(CompoundTag.class::cast).anyMatch(group -> group.getString("variant").equals("large")),
                      "Variant and factory tier must be independent");
                block = saved;
                if (i == 2) {
                    var result = separator.devices().forceStack(Type.SEPARATOR, DeviceIdentity.LARGE, 1,
                          stack -> helper.assertTrue(stack.is(Type.SEPARATOR.item(DeviceIdentity.LARGE)), "Wrong device returned"));
                    helper.assertTrue(result.equals("mcpl.ok.force_removed") && line.deviceSlotsUsed() == 2, "Large device removal failed");
                }
            }
        }
        helper.succeed();
    }
}
