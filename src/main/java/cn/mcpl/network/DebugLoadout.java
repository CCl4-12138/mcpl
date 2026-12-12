package cn.mcpl.network;

/** 调试装机的请求参数。命令与菜单共用同一份数据，权限和数值校验由服务端执行。 */
public record DebugLoadout(int count, int factoryTier, boolean preferLarge, int speed, int energy,
                           int empoweredSpeed, int empoweredEnergy) {
    public DebugLoadout(int count, int speed, int energy) {
        this(count, 0, false, speed, energy, 0, 0);
    }
}
