package vn.soramc.soranap.manager;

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
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

public final class AnnounceManager {

    private final SoraNapPlugin plugin;
    private final File stateFile;
    private final Object fileSaveLock = new Object();

    private record AnnounceSnapshot(
            boolean active,
            String content,
            long endEpochMillis,
            long intervalSeconds,
            int remainingRepeats,
            ZoneId zoneId
    ) {
        boolean isCurrentlyActive() {
            return active && (endEpochMillis <= 0L || System.currentTimeMillis() < endEpochMillis);
        }
    }

    private boolean active;
    private String content = "";
    private long endEpochMillis = 0L;      // 0 = until manually stopped or repeats finish
    private long intervalSeconds = 300L;
    private int remainingRepeats = -1;     // -1 = unlimited (time-based), >= 0 = remaining scheduled repeats

    private long defaultIntervalSeconds = 300L;
    private boolean notifyOnJoin = true;
    private ZoneId zoneId = VnTimeParser.DEFAULT_VN_ZONE;
    private volatile AnnounceSnapshot snapshot = new AnnounceSnapshot(false, "", 0L, 300L, -1, VnTimeParser.DEFAULT_VN_ZONE);

    private BukkitTask expiryTask;
    private BukkitTask repeatTask;

    public AnnounceManager(SoraNapPlugin plugin) {
        this.plugin = plugin;
        this.stateFile = new File(plugin.getDataFolder(), "announce-state.yml");
        reloadConfigSettings();
        loadState();
    }

    public void reloadConfigSettings() {
        FileConfiguration config = plugin.getConfig();
        this.defaultIntervalSeconds = Math.max(1L, config.getLong("announce.interval-seconds", 300L));
        this.notifyOnJoin = config.getBoolean("announce.notify-on-join", true);
        this.zoneId = VnTimeParser.resolveZone(config.getString("logging.timezone", "Asia/Ho_Chi_Minh"));
        if (active) {
            if (this.intervalSeconds <= 0L) {
                this.intervalSeconds = this.defaultIntervalSeconds;
            }
            restartTasks();
        }
        publishSnapshot();
    }

    private void publishSnapshot() {
        this.snapshot = new AnnounceSnapshot(
                this.active,
                this.content == null ? "" : this.content,
                this.endEpochMillis,
                this.intervalSeconds,
                this.remainingRepeats,
                this.zoneId
        );
    }

    /**
     * Starts an announcement in interval mode (repeats every intervalSeconds until endEpochMillis).
     */
    public void startByInterval(String messageContent, long endEpochMillis, long customIntervalSeconds) {
        this.active = true;
        this.content = messageContent.trim();
        this.endEpochMillis = Math.max(0L, endEpochMillis);
        this.intervalSeconds = customIntervalSeconds > 0L ? customIntervalSeconds : this.defaultIntervalSeconds;
        this.remainingRepeats = -1;
        publishSnapshot();

        saveState();
        restartTasks();
        broadcastNow();
    }

    /**
     * Starts an announcement in count mode (totalRepeats total broadcasts, including the immediate first one).
     * Remaining broadcasts are spaced evenly across the remaining time until endEpochMillis (or use defaultIntervalSeconds if forever).
     */
    public void startByCount(String messageContent, long endEpochMillis, int totalRepeats) {
        int clampedCount = Math.max(1, totalRepeats);
        this.active = true;
        this.content = messageContent.trim();
        this.endEpochMillis = Math.max(0L, endEpochMillis);

        if (clampedCount == 1) {
            this.intervalSeconds = this.defaultIntervalSeconds;
            this.remainingRepeats = 0;
            publishSnapshot();
            broadcastNow();
            stopAnnounce(false);
            return;
        }

        int afterFirst = clampedCount - 1;
        if (this.endEpochMillis > 0L) {
            long totalSec = Math.max(1L, (this.endEpochMillis - System.currentTimeMillis()) / 1000L);
            this.intervalSeconds = Math.max(1L, totalSec / afterFirst);
        } else {
            this.intervalSeconds = this.defaultIntervalSeconds;
        }
        this.remainingRepeats = afterFirst;
        publishSnapshot();

        saveState();
        restartTasks();
        broadcastNow();
    }

    public void updateIntervalSeconds(long newIntervalSeconds) {
        this.intervalSeconds = Math.max(1L, newIntervalSeconds);
        publishSnapshot();
        if (active) {
            saveState();
            restartTasks();
        }
    }

    public void stopAnnounce(boolean notifyEnded) {
        boolean wasActive = this.active;
        this.active = false;
        this.content = "";
        this.endEpochMillis = 0L;
        this.remainingRepeats = -1;
        publishSnapshot();

        cancelTasks();
        saveState();

        if (notifyEnded && wasActive) {
            String msg = plugin.getConfig().getString("announce.messages.ended", "");
            if (msg != null && !msg.isBlank()) {
                String prefix = plugin.getConfig().getString("messages.prefix", "");
                Bukkit.broadcast(TextUtil.color(prefix + msg));
            }
        }
    }

    public boolean isActive() {
        return snapshot.isCurrentlyActive();
    }

    public String getContent() {
        AnnounceSnapshot snap = this.snapshot;
        return snap.isCurrentlyActive() ? snap.content() : "";
    }

    public long getIntervalSeconds() {
        return snapshot.intervalSeconds();
    }

    public int getRemainingRepeats() {
        return snapshot.remainingRepeats();
    }

    public ZoneId getZoneId() {
        return snapshot.zoneId();
    }

    public String getRepeatModeDisplay() {
        AnnounceSnapshot snap = this.snapshot;
        if (snap.remainingRepeats() >= 0) {
            return "Còn " + snap.remainingRepeats() + " lần (mỗi " + snap.intervalSeconds() + "s)";
        }
        return "Mỗi " + snap.intervalSeconds() + "s";
    }

    public String getFormattedTimeLeft() {
        AnnounceSnapshot snap = this.snapshot;
        if (!snap.isCurrentlyActive()) {
            return "Không có";
        }
        if (snap.endEpochMillis() <= 0L) {
            return snap.remainingRepeats() == 0 ? "1 lần" : "Đến khi tắt";
        }
        long sec = Math.max(0L, (snap.endEpochMillis() - System.currentTimeMillis()) / 1000L);
        return TextUtil.formatDuration(sec);
    }

    public String getFormattedEndTimeVn() {
        AnnounceSnapshot snap = this.snapshot;
        if (!snap.isCurrentlyActive()) {
            return "Không có";
        }
        return VnTimeParser.formatVnDateTime(snap.endEpochMillis(), snap.zoneId());
    }

    public void handlePlayerJoin(Player player) {
        if (!isActive() || !notifyOnJoin || player == null || !player.isOnline()) {
            return;
        }
        Map<String, String> placeholders = buildPlaceholders();
        for (String line : plugin.getConfig().getStringList("announce.messages.join-chat")) {
            player.sendMessage(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
        }
    }

    public void shutdown() {
        cancelTasks();
    }

    private void broadcastNow() {
        if (!active) {
            return;
        }
        Map<String, String> placeholders = buildPlaceholders();
        for (String line : plugin.getConfig().getStringList("announce.messages.broadcast-chat")) {
            Bukkit.broadcast(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
        }
    }

    private void broadcastRepeat() {
        if (!isActive()) {
            return;
        }
        if (Bukkit.getOnlinePlayers().isEmpty()) {
            return;
        }
        Map<String, String> placeholders = buildPlaceholders();
        List<String> lines = plugin.getConfig().getStringList("announce.messages.repeat-chat");
        for (String line : lines) {
            Bukkit.broadcast(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
        }

        if (remainingRepeats > 0) {
            remainingRepeats--;
            publishSnapshot();
            if (remainingRepeats <= 0) {
                stopAnnounce(true);
            } else {
                saveState();
            }
        }
    }

    private void restartTasks() {
        cancelTasks();

        long intervalTicks = Math.max(1L, intervalSeconds) * 20L;
        repeatTask = Bukkit.getScheduler().runTaskTimer(plugin, this::broadcastRepeat, intervalTicks, intervalTicks);

        if (endEpochMillis > 0L) {
            expiryTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                if (active && System.currentTimeMillis() >= endEpochMillis) {
                    stopAnnounce(true);
                }
            }, 20L, 20L);
        }
    }

    private void cancelTasks() {
        if (repeatTask != null) {
            repeatTask.cancel();
            repeatTask = null;
        }
        if (expiryTask != null) {
            expiryTask.cancel();
            expiryTask = null;
        }
    }

    private Map<String, String> buildPlaceholders() {
        Map<String, String> map = new HashMap<>();
        map.put("%content%", content);
        map.put("%time%", getFormattedTimeLeft());
        map.put("%end_time_vn%", getFormattedEndTimeVn());
        map.put("%interval%", getRepeatModeDisplay());
        return map;
    }

    private void loadState() {
        if (!stateFile.exists()) {
            return;
        }
        YamlConfiguration state = YamlConfiguration.loadConfiguration(stateFile);
        if (!state.getBoolean("active", false)) {
            return;
        }
        long savedEnd = state.getLong("end-epoch-millis", 0L);
        if (savedEnd > 0L && System.currentTimeMillis() >= savedEnd) {
            clearStateFile();
            return;
        }
        String savedContent = state.getString("content", "");
        if (savedContent == null || savedContent.isBlank()) {
            clearStateFile();
            return;
        }
        this.active = true;
        this.content = savedContent;
        this.endEpochMillis = savedEnd;
        this.intervalSeconds = Math.max(1L, state.getLong("interval-seconds", defaultIntervalSeconds));
        this.remainingRepeats = state.getInt("remaining-repeats", -1);
        publishSnapshot();
        restartTasks();
        plugin.getLogger().info("Đã khôi phục thông báo nạp (" + getRepeatModeDisplay() + ", kết thúc VN: " + getFormattedEndTimeVn() + ").");
    }

    private void saveState() {
        final boolean snapActive = this.active;
        final String snapContent = this.content;
        final long snapEnd = this.endEpochMillis;
        final long snapInterval = this.intervalSeconds;
        final int snapRepeats = this.remainingRepeats;
        Runnable ioTask = () -> {
            synchronized (fileSaveLock) {
                if (!snapActive) {
                    clearStateFileSync();
                    return;
                }
                YamlConfiguration state = new YamlConfiguration();
                state.set("active", true);
                state.set("content", snapContent);
                state.set("end-epoch-millis", snapEnd);
                state.set("interval-seconds", snapInterval);
                state.set("remaining-repeats", snapRepeats);
                try {
                    SoraNapPlugin.saveYamlAtomic(stateFile, state);
                } catch (IOException ex) {
                    plugin.getLogger().log(Level.WARNING, "Không thể lưu announce-state.yml", ex);
                }
            }
        };
        plugin.submitIo(ioTask);
    }

    private void clearStateFile() {
        plugin.submitIo(() -> {
            synchronized (fileSaveLock) {
                clearStateFileSync();
            }
        });
    }

    private void clearStateFileSync() {
        if (stateFile.exists() && !stateFile.delete()) {
            YamlConfiguration state = new YamlConfiguration();
            state.set("active", false);
            try {
                state.save(stateFile);
            } catch (IOException ignored) {
            }
        }
    }
}
