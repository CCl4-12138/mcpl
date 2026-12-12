package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.persistence.DeviceSpecSaves;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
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
                if (!type.available(slot)) continue;
                var spec = type.spec(0, 0, false, false).withTier(slot);
                helper.assertTrue(type.tierOf(new ItemStack(type.item(slot))) == slot
                      && type.channels(slot) == (slot > 8 ? 1 : 1 + slot * 2)
                      && MekDevices.deviceWeight(slot) == (slot == 9 ? 4 : 1)
                      && DeviceSpecSaves.read(DeviceSpecSaves.write(spec)).equals(spec),
                      "Invalid device mapping " + type + "/" + slot);
            }
        }
        helper.succeed();
    }
}
