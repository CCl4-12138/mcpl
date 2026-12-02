package cn.mcpl.game;

import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
import mekanism.common.util.WorldUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

record SolarConditions(double peak, double rate) {
    static SolarConditions measure(Level level, BlockPos pos) {
        Biome biome = level.getBiomeManager().getBiome(pos).value();
        boolean precipitation = biome.getPrecipitationAt(pos) != Biome.Precipitation.NONE;
        float temperatureOffset = (float) ((HeatAPI.AMBIENT_TEMP - HeatAPI.getAmbientTemp(level, pos)) / 25);
        float climate = 1.0F + 0.3F * temperatureOffset
              + (precipitation ? -0.3F * biome.getModifiedClimateSettings().downfall() : 0);
        double peak = Math.max(0, MekanismConfig.general.maxSolarNeutronActivatorRate.get() * climate);
        if (!WorldUtils.canSeeSun(level, pos.above())) return new SolarConditions(peak, 0);
        float rate = (float) peak * WorldUtils.getSunBrightness(level, 1.0F);
        return new SolarConditions(peak, Math.max(0, precipitation && (level.isRaining() || level.isThundering()) ? rate * 0.2F : rate));
    }
}
