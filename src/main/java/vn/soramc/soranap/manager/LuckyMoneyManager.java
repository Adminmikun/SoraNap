package vn.soramc.soranap.manager;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.Nullable;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.util.TextUtil;

import java.io.File;
import java.io.IOException;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

public final class LuckyMoneyManager {

    private static final ThreadLocal<DecimalFormat> MONEY_FORMAT = ThreadLocal.withInitial(() -> {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.US);
        symbols.setGroupingSeparator(',');
        return new DecimalFormat("#,###", symbols);
    });

    public record RewardResult(long donorMoney, int donorExpLevels, int serverRecipients) {
    }

    private final SoraNapPlugin plugin;
    private final File pendingExpFile;
    private final Map<String, Integer> pendingExpByKey = new ConcurrentHashMap<>();
    private final Object fileSaveLock = new Object();

    public LuckyMoneyManager(SoraNapPlugin plugin) {
        this.plugin = plugin;
        this.pendingExpFile = new File(plugin.getDataFolder(), "pending-exp.yml");
        loadPendingExp();
    }

    public RewardResult distributeLuckyMoney(@Nullable UUID donorUuid, String donorName, Player onlineDonor, long amountVnd) {
        FileConfiguration config = plugin.getConfig();
        if (!config.getBoolean("lucky-money.enabled", true)) {
            return new RewardResult(0L, 0, 0);
        }

        String prefix = config.getString("messages.prefix", "");
        String moneyCmdTemplate = config.getString("lucky-money.money-command", "eco give %player% %money%");
        long thresholdVnd = config.getLong("lucky-money.high-tier-threshold-vnd", 50_000L);

        String donorSection = amountVnd >= thresholdVnd ? "lucky-money.donor-high" : "lucky-money.donor-low";
        long donorMinMoney = Math.max(0L, config.getLong(donorSection + ".min-money", 1_000_000L));
        long donorMaxMoney = Math.max(donorMinMoney, config.getLong(donorSection + ".max-money", 10_000_000L));
        int donorMinExp = Math.max(0, config.getInt(donorSection + ".min-exp-levels", 20));
        int donorMaxExp = Math.max(donorMinExp, config.getInt(donorSection + ".max-exp-levels", 80));

        long donorMoney = randomLong(donorMinMoney, donorMaxMoney);
        int donorExp = randomInt(donorMinExp, donorMaxExp);

        // 1. Give Money & EXP to donor (works even if donor is offline: money via console, EXP queued by UUID until next join)
        if (donorMoney > 0L) {
            dispatchMoneyCommand(moneyCmdTemplate, donorName, donorMoney);
        }

        if (onlineDonor != null && onlineDonor.isOnline()) {
            if (donorExp > 0) {
                onlineDonor.giveExpLevels(donorExp);
            }
            String donorMsg = config.getString("lucky-money.messages.donor-received", "");
            if (donorMsg != null && !donorMsg.isBlank()) {
                Map<String, String> ph = Map.of(
                        "%player%", donorName,
                        "%money%", formatMoney(donorMoney),
                        "%money_short%", formatMoneyShort(donorMoney),
                        "%exp%", String.valueOf(donorExp)
                );
                onlineDonor.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(donorMsg, ph)));
            }
        } else if (donorExp > 0) {
            UUID resolvedUuid = donorUuid;
            if (resolvedUuid == null) {
                OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(donorName);
                if (cached != null) {
                    resolvedUuid = cached.getUniqueId();
                }
            }
            String key = resolvedUuid != null
                    ? "uuid:" + resolvedUuid
                    : donorName.toLowerCase(Locale.ROOT);
            pendingExpByKey.merge(key, donorExp, (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
            savePendingExpAsync();
        }

        // 2. Distribute random Lì Xì ONLY to other currently online players (never offline players)
        int recipients = 0;
        if (config.getBoolean("lucky-money.everyone.enabled", true)) {
            boolean everyoneMoneyEnabled = config.getBoolean("lucky-money.everyone.money-enabled", true);
            long evMinMoney = Math.max(0L, config.getLong("lucky-money.everyone.min-money", 50_000L));
            long evMaxMoney = Math.max(evMinMoney, config.getLong("lucky-money.everyone.max-money", 1_000_000L));
            int evMinExp = Math.max(0, config.getInt("lucky-money.everyone.min-exp-levels", 1));
            int evMaxExp = Math.max(evMinExp, config.getInt("lucky-money.everyone.max-exp-levels", 10));

            String evMsgTemplate = everyoneMoneyEnabled
                    ? config.getString("lucky-money.messages.everyone-received", "")
                    : config.getString("lucky-money.messages.everyone-received-exp-only", "");

            List<UUID> eligibleUuids = new ArrayList<>();
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (donorUuid != null && donorUuid.equals(player.getUniqueId())) {
                    continue;
                }
                if (player.getName().equalsIgnoreCase(donorName)) {
                    continue;
                }
                eligibleUuids.add(player.getUniqueId());
            }
            recipients = eligibleUuids.size();

            final int batchSize = 15;
            if (recipients <= batchSize) {
                for (UUID targetId : eligibleUuids) {
                    Player player = Bukkit.getPlayer(targetId);
                    if (player != null && player.isOnline()) {
                        giveEveryoneReward(player, donorName, everyoneMoneyEnabled, evMinMoney, evMaxMoney,
                                evMinExp, evMaxExp, moneyCmdTemplate, evMsgTemplate, prefix);
                    }
                }
            } else if (plugin.isEnabled()) {
                final int[] cursor = {0};
                final BukkitTask[] taskHolder = new BukkitTask[1];
                taskHolder[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                    if (!plugin.isEnabled()) {
                        if (taskHolder[0] != null) taskHolder[0].cancel();
                        return;
                    }
                    int end = Math.min(cursor[0] + batchSize, eligibleUuids.size());
                    for (int i = cursor[0]; i < end; i++) {
                        Player player = Bukkit.getPlayer(eligibleUuids.get(i));
                        if (player != null && player.isOnline()) {
                            giveEveryoneReward(player, donorName, everyoneMoneyEnabled, evMinMoney, evMaxMoney,
                                    evMinExp, evMaxExp, moneyCmdTemplate, evMsgTemplate, prefix);
                        }
                    }
                    cursor[0] = end;
                    if (cursor[0] >= eligibleUuids.size() && taskHolder[0] != null) {
                        taskHolder[0].cancel();
                    }
                }, 0L, 1L);
            }
        }

        return new RewardResult(donorMoney, donorExp, recipients);
    }

    public void deliverPendingExpIfAny(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        String uuidKey = "uuid:" + player.getUniqueId();
        String legacyNameKey = player.getName().toLowerCase(Locale.ROOT);

        Integer byUuid = pendingExpByKey.remove(uuidKey);
        Integer byLegacyName = pendingExpByKey.remove(legacyNameKey);
        long total = (byUuid != null && byUuid > 0 ? byUuid : 0L)
                + (byLegacyName != null && byLegacyName > 0 ? byLegacyName : 0L);
        if (total <= 0L) {
            return;
        }
        int levels = (int) Math.min(Integer.MAX_VALUE, total);
        savePendingExpAsync();
        player.giveExpLevels(levels);

        FileConfiguration config = plugin.getConfig();
        String prefix = config.getString("messages.prefix", "");
        String msg = config.getString("lucky-money.messages.pending-exp-delivered", "");
        if (msg != null && !msg.isBlank()) {
            player.sendMessage(TextUtil.color(prefix + msg.replace("%exp%", String.valueOf(levels))));
        }
    }

    private void giveEveryoneReward(
            Player player,
            String donorName,
            boolean everyoneMoneyEnabled,
            long evMinMoney,
            long evMaxMoney,
            int evMinExp,
            int evMaxExp,
            String moneyCmdTemplate,
            String evMsgTemplate,
            String prefix
    ) {
        long money = everyoneMoneyEnabled ? randomLong(evMinMoney, evMaxMoney) : 0L;
        int exp = randomInt(evMinExp, evMaxExp);

        if (money > 0L) {
            dispatchMoneyCommand(moneyCmdTemplate, player.getName(), money);
        }
        if (exp > 0) {
            player.giveExpLevels(exp);
        }

        if (evMsgTemplate != null && !evMsgTemplate.isBlank()) {
            Map<String, String> ph = Map.of(
                    "%player%", donorName,
                    "%target%", player.getName(),
                    "%money%", formatMoney(money),
                    "%money_short%", formatMoneyShort(money),
                    "%exp%", String.valueOf(exp)
            );
            player.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(evMsgTemplate, ph)));
        }
    }

    private void dispatchMoneyCommand(String template, String playerName, long money) {
        if (template == null || template.isBlank()) {
            return;
        }
        String cmd = template
                .replace("%player%", playerName)
                .replace("%money%", String.valueOf(money))
                .replaceAll("[\r\n\u0000]", " ")
                .trim();
        if (cmd.startsWith("/")) {
            cmd = cmd.substring(1).trim();
        }
        if (!cmd.isBlank()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        }
    }

    private long randomLong(long min, long max) {
        if (max <= min) {
            return min;
        }
        // Round to nearest 1,000$ when range is large so lucky money looks clean
        if (max >= 50_000L && min % 1_000L == 0L && max % 1_000L == 0L) {
            long minK = min / 1_000L;
            long maxK = max / 1_000L;
            if (maxK == Long.MAX_VALUE) {
                return ThreadLocalRandom.current().nextLong(minK, maxK) * 1_000L;
            }
            return ThreadLocalRandom.current().nextLong(minK, maxK + 1L) * 1_000L;
        }
        if (max == Long.MAX_VALUE) {
            return ThreadLocalRandom.current().nextLong(min, max);
        }
        return ThreadLocalRandom.current().nextLong(min, max + 1L);
    }

    private int randomInt(int min, int max) {
        if (max <= min) {
            return min;
        }
        if (max == Integer.MAX_VALUE) {
            return ThreadLocalRandom.current().nextInt(min, max);
        }
        return ThreadLocalRandom.current().nextInt(min, max + 1);
    }

    public static String formatMoney(long money) {
        return MONEY_FORMAT.get().format(money) + "$";
    }

    public static String formatMoneyShort(long money) {
        if (money >= 1_000_000L) {
            if (money % 1_000_000L == 0L) {
                return (money / 1_000_000L) + "m$";
            }
            return String.format(Locale.US, "%.2fm$", money / 1_000_000.0).replaceAll("0+m\\$$", "m$").replace(".m$", "m$");
        }
        if (money >= 1_000L && money % 1_000L == 0L) {
            return (money / 1_000L) + "k$";
        }
        return MONEY_FORMAT.get().format(money) + "$";
    }

    private void loadPendingExp() {
        if (!pendingExpFile.exists()) {
            return;
        }
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(pendingExpFile);
        for (String key : cfg.getKeys(false)) {
            int lv = cfg.getInt(key, 0);
            if (lv > 0) {
                String normalized = key.startsWith("uuid:") ? key : key.toLowerCase(Locale.ROOT);
                pendingExpByKey.put(normalized, lv);
            }
        }
    }

    private void savePendingExpAsync() {
        Map<String, Integer> snapshot = Map.copyOf(pendingExpByKey);
        plugin.submitIo(() -> writeSnapshotToDisk(snapshot));
    }

    private void writeSnapshotToDisk(Map<String, Integer> snapshot) {
        synchronized (fileSaveLock) {
            if (snapshot.isEmpty()) {
                if (pendingExpFile.exists()) {
                    pendingExpFile.delete();
                }
                return;
            }
            YamlConfiguration cfg = new YamlConfiguration();
            for (Map.Entry<String, Integer> e : snapshot.entrySet()) {
                cfg.set(e.getKey(), e.getValue());
            }
            try {
                SoraNapPlugin.saveYamlAtomic(pendingExpFile, cfg);
            } catch (IOException ex) {
                plugin.getLogger().log(Level.WARNING, "Không thể lưu pending-exp.yml", ex);
            }
        }
    }
}
