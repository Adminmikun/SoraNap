package vn.soramc.soranap.model;

import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

public record BuffEffectEntry(
        String key,
        PotionEffectType type,
        int level,
        String displayName
) {
    public int amplifier() {
        return Math.max(0, level - 1);
    }

    public PotionEffect toPotionEffect(int durationTicks, boolean ambient, boolean particles, boolean icon) {
        return new PotionEffect(type, durationTicks, amplifier(), ambient, particles, icon);
    }
}
