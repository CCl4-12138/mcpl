package cn.mcpl.game;

import java.util.Locale;
import net.minecraft.core.Direction;

public enum LineSide {
    TOP("sun"),
    BOTTOM("oxygen"),
    LEFT("water"),
    RIGHT("none"),
    FRONT("fuel"),
    BACK("energy");

    private final String role;

    LineSide(String role) {
        this.role = role;
    }

    public String key() { return name().toLowerCase(Locale.ROOT); }
    public String role() { return role; }

    public Direction direction(Direction front) {
        return switch (this) {
            case TOP -> Direction.UP;
            case BOTTOM -> Direction.DOWN;
            case LEFT -> front.getClockWise();
            case RIGHT -> front.getCounterClockWise();
            case FRONT -> front;
            case BACK -> front.getOpposite();
        };
    }
}
