package vn.soramc.soranap.util;

import org.bukkit.Bukkit;
import vn.soramc.soranap.SoraNapPlugin;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Level;

public final class DonateLogger {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SoraNapPlugin plugin;

    public DonateLogger(SoraNapPlugin plugin) {
        this.plugin = plugin;
    }

    public void logAsync(String adminName, String playerName, long amountVnd, long coins, String effectsSummary) {
        if (!plugin.getConfig().getBoolean("logging.enabled", true)) {
            return;
        }

        String timezoneId = plugin.getConfig().getString("logging.timezone", "Asia/Ho_Chi_Minh");
        String fileName = plugin.getConfig().getString("logging.file", "history.log");

        ZoneId zoneId;
        try {
            zoneId = ZoneId.of(timezoneId);
        } catch (Exception ex) {
            zoneId = ZoneId.of("Asia/Ho_Chi_Minh");
        }

        String timestamp = ZonedDateTime.now(zoneId).format(TIME_FORMATTER);
        String line = String.format(
                "[%s] admin=%s | player=%s | amount=%s (%d VND) | coin=%d | effects=%s",
                timestamp,
                adminName,
                playerName,
                AmountParser.formatShort(amountVnd),
                amountVnd,
                coins,
                effectsSummary
        );

        Path dataDir = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path logPath = dataDir.resolve(fileName).normalize();
        if (!logPath.startsWith(dataDir)) {
            plugin.getLogger().warning("Đường dẫn logging.file không hợp lệ (ngoài thư mục plugin), dùng mặc định history.log.");
            logPath = dataDir.resolve("history.log");
        }

        final Path targetPath = logPath;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> writeLine(targetPath, line));
    }

    private synchronized void writeLine(Path logPath, String line) {
        try {
            Path parent = logPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (BufferedWriter writer = Files.newBufferedWriter(
                    logPath,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            )) {
                writer.write(line);
                writer.newLine();
            }
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Không thể ghi lịch sử nạp vào " + logPath.getFileName(), ex);
        }
    }
}
