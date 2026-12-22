package vn.soramc.soranap.manager;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.util.TextUtil;

import java.io.File;
import java.io.IOException;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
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
    private final Map<String, Integer> pendingExpByPlayer = new HashMap<>();

    public LuckyMoneyManager(SoraNapPlugin plugin) {
        this.plugin = plugin;
        this.pendingExpFile = new File(plugin.getDataFolder(), "pending-exp.yml");
        loadPendingExp();
    }

    public RewardResult distributeLuckyMoney(String donorName, Player onlineDonor, long amountVnd) {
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

        // 1. Give Money & EXP to donor (works even if donor is offline: money via console, EXP queued until next join)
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
            String key = donorName.toLowerCase(Locale.ROOT);
            pendingExpByPlayer.merge(key, donorExp, Integer::sum);
            savePendingExp();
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

            for (Player player : Bukkit.getOnlinePlayers()) {
                if (player.getName().equalsIgnoreCase(donorName)) {
                    continue;
                }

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
                recipients++;
            }
        }

        return new RewardResult(donorMoney, donorExp, recipients);
    }

    public void deliverPendingExpIfAny(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        String key = player.getName().toLowerCase(Locale.ROOT);
        Integer levels = pendingExpByPlayer.remove(key);
        if (levels == null || levels <= 0) {
            return;
        }
        savePendingExp();
        player.giveExpLevels(levels);

        FileConfiguration config = plugin.getConfig();
        String prefix = config.getString("messages.prefix", "");
        String msg = config.getString("lucky-money.messages.pending-exp-delivered", "");
        if (msg != null && !msg.isBlank()) {
            player.sendMessage(TextUtil.color(prefix + msg.replace("%exp%", String.valueOf(levels))));
        }
    }

    private void dispatchMoneyCommand(String template, String playerName, long money) {
        if (template == null || template.isBlank()) {
            return;
        }
        String cmd = template
                .replace("%player%", playerName)
                .replace("%money%", String.valueOf(money));
        if (cmd.startsWith("/")) {
            cmd = cmd.substring(1);
        }
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
    }

    private long randomLong(long min, long max) {
        if (max <= min) {
            return min;
        }
        // Round to nearest 1,000$ when range is large so lucky money looks clean
        if (max >= 50_000L && min % 1_000L == 0L && max % 1_000L == 0L) {
            long minK = min / 1_000L;
            long maxK = max / 1_000L;
            return ThreadLocalRandom.current().nextLong(minK, maxK + 1L) * 1_000L;
        }
        return ThreadLocalRandom.current().nextLong(min, max + 1L);
    }

    private int randomInt(int min, int max) {
        if (max <= min) {
            return min;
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
                pendingExpByPlayer.put(key.toLowerCase(Locale.ROOT), lv);
            }
        }
    }

    private void savePendingExp() {
        if (pendingExpByPlayer.isEmpty()) {
            if (pendingExpFile.exists()) {
                pendingExpFile.delete();
            }
            return;
        }
        YamlConfiguration cfg = new YamlConfiguration();
        for (Map.Entry<String, Integer> e : pendingExpByPlayer.entrySet()) {
            cfg.set(e.getKey(), e.getValue());
        }
        try {
            plugin.getDataFolder().mkdirs();
            cfg.save(pendingExpFile);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Không thể lưu pending-exp.yml", ex);
        }
    }
}
