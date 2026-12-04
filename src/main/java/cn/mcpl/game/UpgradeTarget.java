package cn.mcpl.game;

import mekanism.api.Upgrade;

public record UpgradeTarget(Upgrade upgrade, int count, int level) {
    public int required() { return count * level; }
}
