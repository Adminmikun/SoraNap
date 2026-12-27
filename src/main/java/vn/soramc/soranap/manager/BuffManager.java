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

    private static final Map<String, String> LEGACY_EFFECT_ALIASES = Map.ofEntries(
            Map.entry("jump", "jump_boost"),
            Map.entry("damage_resistance", "resistance"),
            Map.entry("fast_digging", "haste"),
            Map.entry("increase_damage", "strength"),
            Map.entry("slow", "slowness"),
            Map.entry("slow_digging", "mining_fatigue"),
            Map.entry("heal", "instant_health"),
            Map.entry("harm", "instant_damage"),
            Map.entry("confusion", "nausea"),
            Map.entry("hero_village", "hero_of_the_village"),
            Map.entry("village_hero", "hero_of_the_village"),
            Map.entry("hero", "hero_of_the_village")
    );

    private final SoraNapPlugin plugin;
    private final List<BuffEffectEntry> alwaysEffects = new ArrayList<>();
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

    private record BuffSnapshot(boolean active, long remainingSeconds, String lastDonor, String effectsSummary) {
    }

    private BukkitTask countdownTask;
    private long remainingSeconds;
    private String lastDonor = "";
    private volatile BuffSnapshot snapshot = new BuffSnapshot(false, 0L, "", "Không có");

    public BuffManager(SoraNapPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        FileConfiguration config = plugin.getConfig();
        this.buffEnabled = config.getBoolean("buff.enabled", true);
        this.durationMinutes = Math.max(1, config.getInt("buff.duration-minutes", 30));
        this.maxDurationMinutes = Math.max(this.durationMinutes, config.getInt("buff.max-duration-minutes", 120));
        this.pickMode = config.getString("buff.pick-mode", "RANDOM").trim().toUpperCase(Locale.ROOT);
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

        loadEffectList(config, "buff.always-effects", alwaysEffects, false);
        loadEffectList(config, "buff.pool", pool, true);

        if (!this.buffEnabled && isActive()) {
            clearBuff();
            return;
        }

        if (this.remainingSeconds > 0L) {
            long maxSec = this.maxDurationMinutes * 60L;
            if (this.remainingSeconds > maxSec) {
                this.remainingSeconds = maxSec;
            }
            publishSnapshot();
        }
    }

    private void loadEffectList(FileConfiguration config, String path, List<BuffEffectEntry> target, boolean warnIfEmpty) {
        target.clear();
        Registry<PotionEffectType> registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT);

        List<Map<?, ?>> rawList = config.getMapList(path);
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
                plugin.getLogger().warning("Không tìm thấy hiệu ứng hợp lệ trong " + path + ": " + rawEffect);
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

            target.add(new BuffEffectEntry(keyStr, type, level, displayName));
        }

        if (warnIfEmpty && target.isEmpty() && alwaysEffects.isEmpty()) {
            plugin.getLogger().warning("Danh sách " + path + " trong config.yml đang trống hoặc không hợp lệ!");
        }
    }

    public List<BuffEffectEntry> triggerBuff(String donorName) {
        if (!buffEnabled || (alwaysEffects.isEmpty() && pool.isEmpty())) {
            return Collections.emptyList();
        }

        long addedSeconds = durationMinutes * 60L;
        long maxSeconds = maxDurationMinutes * 60L;
        boolean wasActive = isActive();
        List<BuffEffectEntry> previousEffects = new ArrayList<>(this.activeEffects);

        if (wasActive && "EXTEND".equals(stackMode)) {
            this.remainingSeconds = Math.min(maxSeconds, this.remainingSeconds + addedSeconds);
            Map<PotionEffectType, BuffEffectEntry> merged = new LinkedHashMap<>();
            // 1. Always-on effects first (e.g., Hero of the Village)
            for (BuffEffectEntry guaranteed : alwaysEffects) {
                merged.put(guaranteed.type(), guaranteed);
            }
            // 2. Keep previously active effects
            for (BuffEffectEntry existing : previousEffects) {
                merged.putIfAbsent(existing.type(), existing);
            }
            // 3. Pick additional random effects, prioritizing ones not yet active (never downgrade higher levels)
            List<BuffEffectEntry> additional = selectAdditionalEffects(merged.keySet());
            for (BuffEffectEntry next : additional) {
                merged.merge(next.type(), next, (oldVal, newVal) -> newVal.level() > oldVal.level() ? newVal : oldVal);
            }
            this.activeEffects.clear();
            this.activeEffects.addAll(merged.values());
        } else {
            this.remainingSeconds = addedSeconds;
            if (wasActive) {
                removeEffectsFromAllOnlinePlayers(previousEffects);
            }
            Map<PotionEffectType, BuffEffectEntry> fresh = new LinkedHashMap<>();
            for (BuffEffectEntry guaranteed : alwaysEffects) {
                fresh.put(guaranteed.type(), guaranteed);
            }
            for (BuffEffectEntry next : selectAdditionalEffects(fresh.keySet())) {
                fresh.merge(next.type(), next, (oldVal, newVal) -> newVal.level() > oldVal.level() ? newVal : oldVal);
            }
            this.activeEffects.clear();
            this.activeEffects.addAll(fresh.values());
        }

        this.lastDonor = donorName;
        publishSnapshot();
        applyToAllOnlinePlayers();
        ensureCountdownTask();
        return List.copyOf(this.activeEffects);
    }

    private List<BuffEffectEntry> selectAdditionalEffects(Set<PotionEffectType> alreadyActive) {
        if (pool.isEmpty()) {
            return Collections.emptyList();
        }
        if ("ALL".equals(pickMode)) {
            return new ArrayList<>(pool);
        }

        // Prioritize picking random effects that are not already active
        List<BuffEffectEntry> unpicked = new ArrayList<>();
        List<BuffEffectEntry> alreadyPicked = new ArrayList<>();
        for (BuffEffectEntry entry : pool) {
            if (alreadyActive.contains(entry.type())) {
                alreadyPicked.add(entry);
            } else {
                unpicked.add(entry);
            }
        }

        Collections.shuffle(unpicked);
        List<BuffEffectEntry> chosen = new ArrayList<>();
        int count = Math.min(pickCount, pool.size());
        for (BuffEffectEntry entry : unpicked) {
            if (chosen.size() >= count) {
                break;
            }
            chosen.add(entry);
        }
        if (chosen.size() < count) {
            Collections.shuffle(alreadyPicked);
            for (BuffEffectEntry entry : alreadyPicked) {
                if (chosen.size() >= count) {
                    break;
                }
                chosen.add(entry);
            }
        }
        return chosen;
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
        publishSnapshot();
    }

    private void finishBuff(boolean announceEnd) {
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
        remainingSeconds = 0L;
        activeEffects.clear();
        publishSnapshot();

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

    private void publishSnapshot() {
        boolean isNowActive = remainingSeconds > 0L && !activeEffects.isEmpty();
        String summary = activeEffects.isEmpty()
                ? "Không có"
                : activeEffects.stream().map(BuffEffectEntry::displayName).collect(Collectors.joining(", "));
        this.snapshot = new BuffSnapshot(isNowActive, Math.max(0L, remainingSeconds), lastDonor == null ? "" : lastDonor, summary);
    }

    public boolean isActive() {
        return snapshot.active();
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
        return snapshot.remainingSeconds();
    }

    public int getDurationMinutes() {
        return durationMinutes;
    }

    public String getLastDonor() {
        return snapshot.lastDonor();
    }

    public String getActiveEffectsSummary() {
        return snapshot.effectsSummary();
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
