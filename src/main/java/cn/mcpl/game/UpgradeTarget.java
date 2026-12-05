package cn.mcpl.game;

import mekanism.api.Upgrade;

public record UpgradeTarget(Upgrade upgrade, int count, int level) {
    public long required() { return (long) count * level; }
}
