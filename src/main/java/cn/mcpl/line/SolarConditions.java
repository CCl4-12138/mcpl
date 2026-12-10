package cn.mcpl.line;

import java.util.Collection;
import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
import mekanism.common.util.WorldUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

record SolarConditions(double peak, double rate) {
    record VariantRates(double standard, double large) {
        static final VariantRates ZERO = new VariantRates(0, 0);

        double forGroup(DeviceBay.Group group) { return group.spec().large() ? large : standard; }
        boolean hasSunlight() { return standard > 0 || large > 0; }
    }

    static VariantRates measureVariants(Level level, BlockPos pos, Collection<DeviceBay.Group> groups) {
        boolean standard = false;
        boolean large = false;
        for (var group : groups) {
            if (group.spec().large()) large = true;
            else standard = true;
        }
        return new VariantRates(standard ? measure(level, pos).rate() : 0, large ? measureLarge(level, pos).rate() : 0);
    }

    static SolarConditions measure(Level level, BlockPos pos) {
        Biome biome = level.getBiomeManager().getBiome(pos).value();
        boolean precipitation = biome.getPrecipitationAt(pos) != Biome.Precipitation.NONE;
        float climate = climate(level, pos, biome, precipitation);
        double peak = Math.max(0, MekanismConfig.general.maxSolarNeutronActivatorRate.get() * climate);
        if (!WorldUtils.canSeeSun(level, pos.above())) return new SolarConditions(peak, 0);
        float rate = (float) peak * WorldUtils.getSunBrightness(level, 1.0F);
        return new SolarConditions(peak, Math.max(0, precipitation && (level.isRaining() || level.isThundering()) ? rate * 0.2F : rate));
    }

    static SolarConditions measureLarge(Level level, BlockPos pos) {
        int blocked = 0;
        float climate = 0;
        BlockPos top = pos.above(2);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                BlockPos panel = top.offset(x, 0, z);
                if (!panelCanSeeSun(level, panel)) {
                    blocked++;
                    continue;
                }
                Biome biome = level.getBiomeManager().getBiome(panel).value();
                boolean precipitation = biome.getPrecipitationAt(panel) != Biome.Precipitation.NONE;
                float efficiency = climate(level, panel, biome, precipitation);
                if (precipitation && (level.isRaining() || level.isThundering())) efficiency *= 0.2F;
                climate += efficiency;
            }
        }
        float reduction = blocked == 0 ? 0 : blocked <= 5 ? 0.4F + (blocked - 1) * 0.1F : 0.8F + (blocked - 5) * 0.05F;
        double peak = Math.max(0, MekanismConfig.general.maxSolarNeutronActivatorRate.get() * (climate / 9));
        return new SolarConditions(peak, peak * WorldUtils.getSunBrightness(level, 1.0F) * (1 - Math.min(1, reduction)));
    }

    private static boolean panelCanSeeSun(Level level, BlockPos panel) {
        if (level.getFluidState(panel).isEmpty()) return WorldUtils.canSeeSun(level, panel);
        BlockPos above = panel.above();
        if (!WorldUtils.canSeeSun(level, above)) return false;
        var state = level.getBlockState(above);
        return !state.liquid() && state.getLightBlock(level, above) <= 0;
    }

    private static float climate(Level level, BlockPos pos, Biome biome, boolean precipitation) {
        float temperatureOffset = (float) ((HeatAPI.AMBIENT_TEMP - HeatAPI.getAmbientTemp(level, pos)) / 25);
        return 1.0F + 0.3F * temperatureOffset
              + (precipitation ? -0.3F * biome.getModifiedClimateSettings().downfall() : 0);
    }
}
