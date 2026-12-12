package cn.mcpl.core;

/** 公开版本的设备槽编号。仅用于菜单协议和格式 12 的读取，不参与设备属性计算。 */
public final class DeviceSlot {
    private DeviceSlot() {}

    public static int encode(DeviceIdentity identity) {
        return switch (identity.variant()) {
            case STANDARD -> identity.factoryTier();
            case LARGE -> 9;
            case ADVANCED_PUMP -> 10;
        };
    }

    /** 未知编号拒绝处理，不能回退为普通机器。 */
    public static DeviceIdentity decode(int slot) {
        return switch (slot) {
            case 9 -> DeviceIdentity.LARGE;
            case 10 -> DeviceIdentity.ADVANCED_PUMP;
            default -> slot >= 0 && slot <= 8 ? DeviceIdentity.standard(slot) : null;
        };
    }
}
