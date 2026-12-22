package vn.soramc.soranap.manager;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.model.BuffEffectEntry;
import vn.soramc.soranap.util.TextUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class BuffManager {

    private static final Map<String, String> LEGACY_EFFECT_ALIASES = Map.of(
            "jump", "jump_boost",
            "damage_resistance", "resistance",
            "fast_digging", "haste",
            "increase_damage", "strength",
            "slow", "slowness",
            "slow_digging", "mining_fatigue",
            "heal", "instant_health",
            "harm", "instant_damage",
            "confusion", "nausea"
    );

    private final SoraNapPlugin plugin;
    private final List<BuffEffectEntry> pool = new ArrayList<>();
    private final List<BuffEffectEntry> activeEffects = new ArrayList<>();
    private final Set<String> worldBlacklist = new HashSet<>();

    private boolean buffEnabled;
    private int durationMinutes;
    private int maxDurationMinutes;
    private String pickMode;
    private int pickCount;
    private String stackMode;
    private boolean ambient;
    private boolean particles;
    private boolean icon;
    private boolean reapplyOnJoin;
    private boolean reapplyOnRespawn;

    private BukkitTask countdownTask;
    private long remainingSeconds;
    private String lastDonor = "";

    public BuffManager(SoraNapPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        FileConfiguration config = plugin.getConfig();
        this.buffEnabled = config.getBoolean("buff.enabled", true);
        this.durationMinutes = Math.max(1, config.getInt("buff.duration-minutes", 15));
        this.maxDurationMinutes = Math.max(this.durationMinutes, config.getInt("buff.max-duration-minutes", 60));
        this.pickMode = config.getString("buff.pick-mode", "ALL").trim().toUpperCase(Locale.ROOT);
        this.pickCount = Math.max(1, config.getInt("buff.pick-count", 3));
        this.stackMode = config.getString("buff.stack-mode", "EXTEND").trim().toUpperCase(Locale.ROOT);
        this.ambient = config.getBoolean("buff.ambient", true);
        this.particles = config.getBoolean("buff.particles", false);
        this.icon = config.getBoolean("buff.icon", true);
        this.reapplyOnJoin = config.getBoolean("buff.reapply-on-join", true);
        this.reapplyOnRespawn = config.getBoolean("buff.reapply-on-respawn", true);

        this.worldBlacklist.clear();
        for (String worldName : config.getStringList("buff.world-blacklist")) {
            if (worldName != null && !worldName.isBlank()) {
                this.worldBlacklist.add(worldName.toLowerCase(Locale.ROOT));
            }
        }

        loadPool(config);
    }

    private void loadPool(FileConfiguration config) {
        pool.clear();
        Registry<PotionEffectType> registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT);

        List<Map<?, ?>> rawList = config.getMapList("buff.pool");
        for (Map<?, ?> entryMap : rawList) {
            Object rawEffect = entryMap.get("effect");
            if (rawEffect == null) {
                continue;
            }
            String keyStr = rawEffect.toString().trim().toLowerCase(Locale.ROOT);
            if (keyStr.startsWith("minecraft:")) {
                keyStr = keyStr.substring("minecraft:".length());
            }
            keyStr = LEGACY_EFFECT_ALIASES.getOrDefault(keyStr, keyStr);

            NamespacedKey nsKey = NamespacedKey.fromString(keyStr);
            PotionEffectType type = nsKey != null ? registry.get(nsKey) : null;
            if (type == null) {
                plugin.getLogger().warning("Không tìm thấy hiệu ứng hợp lệ trong config: " + rawEffect);
                continue;
            }

            int level = 1;
            Object rawLevel = entryMap.get("level");
            if (rawLevel instanceof Number num) {
                level = Math.max(1, num.intValue());
            } else if (rawLevel != null) {
                try {
                    level = Math.max(1, Integer.parseInt(rawLevel.toString().trim()));
                } catch (NumberFormatException ignored) {
                    level = 1;
                }
            }

            String displayName = entryMap.get("name") != null
                    ? entryMap.get("name").toString().trim()
                    : keyStr + " " + level;

            pool.add(new BuffEffectEntry(keyStr, type, level, displayName));
        }

        if (pool.isEmpty()) {
            plugin.getLogger().warning("Danh sách buff.pool trong config.yml đang trống hoặc không hợp lệ!");
        }
    }

    public List<BuffEffectEntry> triggerBuff(String donorName) {
        if (!buffEnabled || pool.isEmpty()) {
            return Collections.emptyList();
        }

        List<BuffEffectEntry> selected = selectEffects();
        long addedSeconds = durationMinutes * 60L;
        long maxSeconds = maxDurationMinutes * 60L;
        boolean wasActive = isActive();
        List<BuffEffectEntry> previousEffects = new ArrayList<>(this.activeEffects);

        if (wasActive && "EXTEND".equals(stackMode)) {
            this.remainingSeconds = Math.min(maxSeconds, this.remainingSeconds + addedSeconds);
            Map<PotionEffectType, BuffEffectEntry> merged = new LinkedHashMap<>();
            for (BuffEffectEntry existing : previousEffects) {
                merged.put(existing.type(), existing);
            }
            for (BuffEffectEntry next : selected) {
                merged.put(next.type(), next);
            }
            this.activeEffects.clear();
            this.activeEffects.addAll(merged.values());
        } else {
            this.remainingSeconds = addedSeconds;
            if (wasActive) {
                removeEffectsFromAllOnlinePlayers(previousEffects);
            }
            this.activeEffects.clear();
            this.activeEffects.addAll(selected);
        }

        this.lastDonor = donorName;
        applyToAllOnlinePlayers();
        ensureCountdownTask();
        return List.copyOf(this.activeEffects);
    }

    private List<BuffEffectEntry> selectEffects() {
        if ("ALL".equals(pickMode) || pickCount >= pool.size()) {
            return new ArrayList<>(pool);
        }
        List<BuffEffectEntry> shuffled = new ArrayList<>(pool);
        Collections.shuffle(shuffled);
        return new ArrayList<>(shuffled.subList(0, pickCount));
    }

    private void applyToAllOnlinePlayers() {
        int ticks = (int) Math.min(Integer.MAX_VALUE, remainingSeconds * 20L);
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isWorldBlacklisted(player)) {
                continue;
            }
            for (BuffEffectEntry entry : activeEffects) {
                player.addPotionEffect(entry.toPotionEffect(ticks, ambient, particles, icon));
            }
        }
    }

    private void removeEffectsFromAllOnlinePlayers(List<BuffEffectEntry> effects) {
        if (effects.isEmpty()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            for (BuffEffectEntry entry : effects) {
                player.removePotionEffect(entry.type());
            }
        }
    }

    public void applyActiveBuffs(Player player) {
        if (!isActive() || player == null || !player.isOnline()) {
            return;
        }
        if (isWorldBlacklisted(player)) {
            return;
        }
        int ticks = (int) Math.min(Integer.MAX_VALUE, remainingSeconds * 20L);
        if (ticks <= 0) {
            return;
        }
        for (BuffEffectEntry entry : activeEffects) {
            player.addPotionEffect(entry.toPotionEffect(ticks, ambient, particles, icon));
        }
    }

    public void handleWorldChange(Player player) {
        if (!isActive() || player == null || !player.isOnline()) {
            return;
        }
        if (isWorldBlacklisted(player)) {
            for (BuffEffectEntry entry : activeEffects) {
                player.removePotionEffect(entry.type());
            }
        } else {
            applyActiveBuffs(player);
        }
    }

    private void ensureCountdownTask() {
        if (countdownTask == null || countdownTask.isCancelled()) {
            countdownTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickCountdown, 20L, 20L);
        }
    }

    private void tickCountdown() {
        if (remainingSeconds <= 1L) {
            finishBuff(true);
            return;
        }
        remainingSeconds--;
    }

    private void finishBuff(boolean announceEnd) {
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
        remainingSeconds = 0L;
        activeEffects.clear();

        if (announceEnd) {
            String endedMsg = plugin.getConfig().getString("messages.buff-ended", "");
            if (endedMsg != null && !endedMsg.isBlank()) {
                String prefix = plugin.getConfig().getString("messages.prefix", "");
                Bukkit.broadcast(TextUtil.color(prefix + endedMsg));
            }
        }
    }

    public void clearBuff() {
        List<BuffEffectEntry> toRemove = new ArrayList<>(activeEffects);
        finishBuff(false);
        removeEffectsFromAllOnlinePlayers(toRemove);
    }

    public void shutdown() {
        finishBuff(false);
    }

    public boolean isActive() {
        return remainingSeconds > 0L && !activeEffects.isEmpty();
    }

    public boolean isBuffEnabled() {
        return buffEnabled;
    }

    public boolean isReapplyOnJoin() {
        return reapplyOnJoin;
    }

    public boolean isReapplyOnRespawn() {
        return reapplyOnRespawn;
    }

    public long getRemainingSeconds() {
        return remainingSeconds;
    }

    public int getDurationMinutes() {
        return durationMinutes;
    }

    public String getLastDonor() {
        return lastDonor;
    }

    public String getActiveEffectsSummary() {
        if (activeEffects.isEmpty()) {
            return "Không có";
        }
        return activeEffects.stream()
                .map(BuffEffectEntry::displayName)
                .collect(Collectors.joining(", "));
    }

    public String formatEffectsSummary(List<BuffEffectEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return "Không có";
        }
        return entries.stream()
                .map(BuffEffectEntry::displayName)
                .collect(Collectors.joining(", "));
    }

    private boolean isWorldBlacklisted(Player player) {
        return worldBlacklist.contains(player.getWorld().getName().toLowerCase(Locale.ROOT));
    }
}
