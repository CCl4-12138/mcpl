package cn.mcpl.machine;

import cn.mcpl.core.Battery;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/** 普通机器与蒸馏塔共用的运行环境。加工只访问当前世界、供电和运行开关。 */
public interface ProcessingHost {
    Level level();
    BlockPos position();
    Battery battery();
    boolean canRun();
    void setChanged();
}
