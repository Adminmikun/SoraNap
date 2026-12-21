package vn.soramc.soranap.manager;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.util.TextUtil;
import vn.soramc.soranap.util.VnTimeParser;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.logging.Level;

public final class PromoManager {

    private final SoraNapPlugin plugin;
    private final File stateFile;

    private boolean active;
    private double multiplier = 1.0;
    private String label = "";
    private long endEpochMillis = 0L; // 0 = unlimited until manually stopped
    private long totalDurationMillis = 0L;

    private boolean bossBarEnabled;
    private BossBar.Color bossBarColor;
    private BossBar.Overlay bossBarOverlay;
    private String bossBarTitleTemplate;
    private boolean notifyOnJoin;
    private int autoAnnounceMinutes;

    private BossBar promoBossBar;
    private BukkitTask tickTask;
    private BukkitTask announceTask;

    public PromoManager(SoraNapPlugin plugin) {
        this.plugin = plugin;
        this.stateFile = new File(plugin.getDataFolder(), "promo-state.yml");
        reloadConfigSettings();
        loadState();
    }

    public void reloadConfigSettings() {
        FileConfiguration config = plugin.getConfig();
        this.bossBarEnabled = config.getBoolean("promo.bossbar.enabled", true);
        this.bossBarColor = parseColor(config.getString("promo.bossbar.color", "PINK"));
        this.bossBarOverlay = parseOverlay(config.getString("promo.bossbar.overlay", "PROGRESS"));
        this.bossBarTitleTemplate = config.getString(
                "promo.bossbar.title",
                "&d&l🔥 KHUYẾN MÃI NẠP &e&l%promo_label% &8| &fThời gian còn: &a%promo_time%"
        );
        this.notifyOnJoin = config.getBoolean("promo.notify-on-join", true);
        this.autoAnnounceMinutes = Math.max(0, config.getInt("promo.auto-announce-interval-minutes", 15));

        if (active) {
            restartTasksAndBossBar();
        }
    }

    /**
     * Parses promo expressions such as "+50%", "50%", "x2", "2x", "1.5x", "x1.5".
     */
    public static OptionalDouble parseMultiplier(String raw) {
        if (raw == null || raw.isBlank()) {
            return OptionalDouble.empty();
        }
        String s = raw.trim().toLowerCase(Locale.ROOT).replace(" ", "").replace(",", ".");
        try {
            if (s.endsWith("%")) {
                String num = s.substring(0, s.length() - 1);
                if (num.startsWith("+")) {
                    num = num.substring(1);
                }
                double percent = Double.parseDouble(num);
                if (percent <= 0 || percent > 1000) {
                    return OptionalDouble.empty();
                }
                return OptionalDouble.of(1.0 + (percent / 100.0));
            }
            if (s.startsWith("x") || s.endsWith("x")) {
                String num = s.startsWith("x") ? s.substring(1) : s.substring(0, s.length() - 1);
                double mult = Double.parseDouble(num);
                if (mult <= 1.0 || mult > 10.0) {
                    return OptionalDouble.empty();
                }
                return OptionalDouble.of(mult);
            }
            double mult = Double.parseDouble(s);
            if (mult > 1.0 && mult <= 10.0) {
                return OptionalDouble.of(mult);
            }
        } catch (NumberFormatException ignored) {
            return OptionalDouble.empty();
        }
        return OptionalDouble.empty();
    }

    public static String formatLabel(String rawInput, double mult) {
        if (rawInput != null && rawInput.contains("%")) {
            long pct = Math.round((mult - 1.0) * 100.0);
            return "+" + pct + "%";
        }
        if (Math.abs(mult - Math.rint(mult)) < 1e-6) {
            return "x" + Math.round(mult);
        }
        long pct = Math.round((mult - 1.0) * 100.0);
        return "+" + pct + "%";
    }

    /**
     * Parses durations like 30m, 30p, 2h, 1d, 60s. Returns 0 for unlimited ("forever", "vinhvien", "0").
     */
    public static OptionalLong parseDurationSeconds(String raw) {
        if (raw == null || raw.isBlank()) {
            return OptionalLong.of(0L);
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.equals("0") || s.equals("forever") || s.equals("vinhvien") || s.equals("unlimited")) {
            return OptionalLong.of(0L);
        }
        OptionalLong vnEnd = VnTimeParser.parseEndEpochMillis(s, VnTimeParser.DEFAULT_VN_ZONE);
        if (vnEnd.isEmpty()) {
            return OptionalLong.empty();
        }
        long endMs = vnEnd.getAsLong();
        if (endMs == 0L) {
            return OptionalLong.of(0L);
        }
        return OptionalLong.of(Math.max(1L, (endMs - System.currentTimeMillis()) / 1000L));
    }

    public void startPromo(double multiplier, String displayLabel, long durationSeconds) {
        this.active = true;
        this.multiplier = multiplier;
        this.label = displayLabel;
        if (durationSeconds > 0) {
            this.totalDurationMillis = durationSeconds * 1000L;
            this.endEpochMillis = System.currentTimeMillis() + this.totalDurationMillis;
        } else {
            this.totalDurationMillis = 0L;
            this.endEpochMillis = 0L;
        }

        saveState();
        restartTasksAndBossBar();
        broadcastPromoStart();
    }

    public void stopPromo(boolean announce) {
        boolean wasActive = this.active;
        this.active = false;
        this.multiplier = 1.0;
        this.label = "";
        this.endEpochMillis = 0L;
        this.totalDurationMillis = 0L;

        cancelTasksAndBossBar();
        saveState();

        if (announce && wasActive) {
            String msg = plugin.getConfig().getString("promo.messages.ended", "");
            if (msg != null && !msg.isBlank()) {
                String prefix = plugin.getConfig().getString("messages.prefix", "");
                Bukkit.broadcast(TextUtil.color(prefix + msg));
            }
        }
    }

    public double getEffectiveMultiplier() {
        double baseConfigMult = Math.max(0.01, plugin.getConfig().getDouble("currency.bonus-multiplier", 1.0));
        if (isActive()) {
            return multiplier;
        }
        return baseConfigMult;
    }

    public boolean isActive() {
        if (!active) {
            return false;
        }
        if (endEpochMillis > 0L && System.currentTimeMillis() >= endEpochMillis) {
            stopPromo(true);
            return false;
        }
        return true;
    }

    public double getMultiplier() {
        return isActive() ? multiplier : 1.0;
    }

    public String getLabel() {
        return isActive() ? label : "";
    }

    public long getRemainingSeconds() {
        if (!isActive() || endEpochMillis <= 0L) {
            return 0L;
        }
        return Math.max(0L, (endEpochMillis - System.currentTimeMillis()) / 1000L);
    }

    public String getFormattedTimeLeft() {
        if (!isActive()) {
            return "Không có";
        }
        if (endEpochMillis <= 0L) {
            return "Đến khi tắt";
        }
        return TextUtil.formatDuration(getRemainingSeconds());
    }

    public boolean isNotifyOnJoin() {
        return notifyOnJoin;
    }

    public void handlePlayerJoin(Player player) {
        if (!isActive() || player == null || !player.isOnline()) {
            return;
        }
        if (bossBarEnabled && promoBossBar != null) {
            player.showBossBar(promoBossBar);
        }
        if (notifyOnJoin) {
            List<String> lines = plugin.getConfig().getStringList("promo.messages.join-notify");
            Map<String, String> placeholders = buildPlaceholders();
            for (String line : lines) {
                player.sendMessage(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
            }
        }
    }

    public void hideBossBar(Player player) {
        if (promoBossBar != null && player != null) {
            player.hideBossBar(promoBossBar);
        }
    }

    public void shutdown() {
        cancelTasksAndBossBar();
    }

    private void restartTasksAndBossBar() {
        cancelTasksAndBossBar();

        if (bossBarEnabled) {
            promoBossBar = BossBar.bossBar(
                    TextUtil.color(buildBossBarTitle()),
                    computeBossBarProgress(),
                    bossBarColor,
                    bossBarOverlay
            );
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.showBossBar(promoBossBar);
            }
        }

        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickPromo, 20L, 20L);

        if (autoAnnounceMinutes > 0) {
            long intervalTicks = autoAnnounceMinutes * 60L * 20L;
            announceTask = Bukkit.getScheduler().runTaskTimer(plugin, this::broadcastReminder, intervalTicks, intervalTicks);
        }
    }

    private void cancelTasksAndBossBar() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        if (announceTask != null) {
            announceTask.cancel();
            announceTask = null;
        }
        if (promoBossBar != null) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.hideBossBar(promoBossBar);
            }
            promoBossBar = null;
        }
    }

    private void tickPromo() {
        if (!active) {
            cancelTasksAndBossBar();
            return;
        }
        if (endEpochMillis > 0L && System.currentTimeMillis() >= endEpochMillis) {
            stopPromo(true);
            return;
        }
        if (bossBarEnabled && promoBossBar != null) {
            promoBossBar.progress(computeBossBarProgress());
            promoBossBar.name(TextUtil.color(buildBossBarTitle()));
        }
    }

    private float computeBossBarProgress() {
        if (endEpochMillis <= 0L || totalDurationMillis <= 0L) {
            return 1.0f;
        }
        long remainingMs = Math.max(0L, endEpochMillis - System.currentTimeMillis());
        float progress = (float) remainingMs / (float) totalDurationMillis;
        return Math.max(0.0f, Math.min(1.0f, progress));
    }

    private String buildBossBarTitle() {
        return TextUtil.replacePlaceholders(bossBarTitleTemplate, buildPlaceholders());
    }

    private void broadcastPromoStart() {
        FileConfiguration config = plugin.getConfig();
        Map<String, String> placeholders = buildPlaceholders();

        for (String line : config.getStringList("promo.messages.started-broadcast")) {
            Bukkit.broadcast(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
        }

        Title title = null;
        if (config.getBoolean("promo.title.enabled", true)) {
            String main = TextUtil.replacePlaceholders(config.getString("promo.title.main", ""), placeholders);
            String sub = TextUtil.replacePlaceholders(config.getString("promo.title.sub", ""), placeholders);
            title = Title.title(
                    TextUtil.color(main),
                    TextUtil.color(sub),
                    Title.Times.times(Duration.ofMillis(500), Duration.ofMillis(3500), Duration.ofMillis(1000))
            );
        }

        Sound sound = null;
        if (config.getBoolean("promo.sound.enabled", true)) {
            String rawKey = config.getString("promo.sound.key", "ui.toast.challenge_complete").trim().toLowerCase(Locale.ROOT);
            if (!rawKey.contains(":")) {
                rawKey = "minecraft:" + rawKey;
            }
            try {
                sound = Sound.sound(
                        Key.key(rawKey),
                        Sound.Source.MASTER,
                        (float) config.getDouble("promo.sound.volume", 0.9),
                        (float) config.getDouble("promo.sound.pitch", 1.0)
                );
            } catch (Exception ex) {
                plugin.getLogger().warning("Promo sound key không hợp lệ: " + rawKey);
            }
        }

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (title != null) {
                player.showTitle(title);
            }
            if (sound != null) {
                player.playSound(sound);
            }
        }
    }

    private void broadcastReminder() {
        if (!isActive() || Bukkit.getOnlinePlayers().isEmpty()) {
            return;
        }
        Map<String, String> placeholders = buildPlaceholders();
        for (String line : plugin.getConfig().getStringList("promo.messages.auto-announce")) {
            Bukkit.broadcast(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
        }
    }

    private Map<String, String> buildPlaceholders() {
        Map<String, String> map = new HashMap<>();
        map.put("%promo_label%", label);
        map.put("%promo_multiplier%", String.format(Locale.US, "%.2f", multiplier).replaceAll("\\.?0+$", ""));
        map.put("%promo_time%", getFormattedTimeLeft());
        return map;
    }

    private void loadState() {
        if (!stateFile.exists()) {
            return;
        }
        YamlConfiguration state = YamlConfiguration.loadConfiguration(stateFile);
        boolean savedActive = state.getBoolean("active", false);
        if (!savedActive) {
            return;
        }
        long savedEnd = state.getLong("end-epoch-millis", 0L);
        if (savedEnd > 0L && System.currentTimeMillis() >= savedEnd) {
            saveClearedState();
            return;
        }

        this.active = true;
        this.multiplier = Math.max(1.01, state.getDouble("multiplier", 1.5));
        this.label = state.getString("label", formatLabel(null, this.multiplier));
        this.endEpochMillis = savedEnd;
        this.totalDurationMillis = state.getLong("total-duration-millis", 0L);
        restartTasksAndBossBar();
        plugin.getLogger().info("Đã khôi phục sự kiện khuyến mãi nạp " + this.label + " (Còn: " + getFormattedTimeLeft() + ").");
    }

    private void saveState() {
        if (!active) {
            saveClearedState();
            return;
        }
        YamlConfiguration state = new YamlConfiguration();
        state.set("active", true);
        state.set("multiplier", multiplier);
        state.set("label", label);
        state.set("end-epoch-millis", endEpochMillis);
        state.set("total-duration-millis", totalDurationMillis);
        try {
            plugin.getDataFolder().mkdirs();
            state.save(stateFile);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Không thể lưu promo-state.yml", ex);
        }
    }

    private void saveClearedState() {
        if (stateFile.exists() && !stateFile.delete()) {
            YamlConfiguration state = new YamlConfiguration();
            state.set("active", false);
            try {
                state.save(stateFile);
            } catch (IOException ignored) {
            }
        }
    }

    private BossBar.Color parseColor(String raw) {
        if (raw == null) return BossBar.Color.PINK;
        try {
            return BossBar.Color.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return BossBar.Color.PINK;
        }
    }

    private BossBar.Overlay parseOverlay(String raw) {
        if (raw == null) return BossBar.Overlay.PROGRESS;
        try {
            return BossBar.Overlay.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return BossBar.Overlay.PROGRESS;
        }
    }
}
