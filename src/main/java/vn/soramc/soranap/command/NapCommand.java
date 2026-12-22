package vn.soramc.soranap.command;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.manager.AnnounceManager;
import vn.soramc.soranap.manager.BuffManager;
import vn.soramc.soranap.manager.LuckyMoneyManager;
import vn.soramc.soranap.manager.PromoManager;
import vn.soramc.soranap.model.BuffEffectEntry;
import vn.soramc.soranap.util.AmountParser;
import vn.soramc.soranap.util.TextUtil;
import vn.soramc.soranap.util.VnTimeParser;

import java.math.BigDecimal;
import java.math.RoundingMode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.regex.Pattern;

public final class NapCommand implements CommandExecutor, TabCompleter {

    private static final Pattern SAFE_PLAYER_NAME = Pattern.compile("^[a-zA-Z0-9_.*-]{1,32}$");
    private static final List<String> AMOUNT_SUGGESTIONS = List.of("10k", "20k", "50k", "100k", "200k", "500k", "1m");
    private static final List<String> PROMO_RATE_SUGGESTIONS = List.of("+20%", "+50%", "x2", "1.5x");
    private static final List<String> PROMO_DURATION_SUGGESTIONS = List.of("30m", "1h", "2h", "6h", "1d", "forever");

    private final SoraNapPlugin plugin;

    public NapCommand(SoraNapPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        FileConfiguration config = plugin.getConfig();
        String prefix = config.getString("messages.prefix", "&6&l[SoraNap] &r");

        // Regular players typing /nap or /nap info see current promo & server buff status
        if (args.length == 0 || (args.length == 1 && args[0].equalsIgnoreCase("info"))) {
            showPlayerInfo(sender);
            return true;
        }

        if (!sender.hasPermission("soranap.admin")) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("messages.no-permission", "&cBạn không có quyền!")));
            return true;
        }

        if (args[0].equalsIgnoreCase("help") || (args.length == 1 && args[0].equalsIgnoreCase("admin"))) {
            showAdminHelp(sender);
            return true;
        }

        if (args.length < 2 || !args[0].equalsIgnoreCase("admin")) {
            showAdminHelp(sender);
            return true;
        }

        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "give" -> handleGive(sender, args, prefix);
            case "promo" -> handlePromo(sender, args, prefix);
            case "reload" -> handleReload(sender, prefix);
            case "status" -> handleStatus(sender, prefix);
            case "clear" -> handleClear(sender, prefix);
            case "help" -> showAdminHelp(sender);
            default -> showAdminHelp(sender);
        }
        return true;
    }

    private void showAdminHelp(CommandSender sender) {
        for (String line : plugin.getConfig().getStringList("messages.admin-help")) {
            sender.sendMessage(TextUtil.color(line));
        }
    }

    private void showPlayerInfo(CommandSender sender) {
        FileConfiguration config = plugin.getConfig();
        AnnounceManager am = plugin.getAnnounceManager();
        PromoManager pm = plugin.getPromoManager();
        BuffManager bm = plugin.getBuffManager();

        String announceInfo = am.isActive()
                ? "&f" + am.getContent() + " &7(Còn: &a" + am.getFormattedTimeLeft() + "&7)"
                : "&7Không có";

        String promoInfo = pm.isActive()
                ? "&d&l" + pm.getLabel() + " Coin &7(Còn: &a" + pm.getFormattedTimeLeft() + "&7)"
                : "&7Hiện chưa có khuyến mãi";

        String buffInfo = bm.isActive()
                ? "&b" + bm.getActiveEffectsSummary() + " &7(Còn: &a" + TextUtil.formatDuration(bm.getRemainingSeconds()) + "&7)"
                : "&7Chưa kích hoạt";

        Map<String, String> placeholders = Map.of(
                "%announce_info%", announceInfo,
                "%promo_info%", promoInfo,
                "%buff_info%", buffInfo
        );

        for (String line : config.getStringList("messages.player-info")) {
            sender.sendMessage(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
        }
    }

    private void handlePromo(CommandSender sender, String[] args, String prefix) {
        FileConfiguration config = plugin.getConfig();
        PromoManager pm = plugin.getPromoManager();

        if (args.length < 3) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("messages.promo-usage", "")));
            return;
        }

        String action = args[2].toLowerCase(Locale.ROOT);
        switch (action) {
            case "start" -> {
                if (args.length < 4) {
                    sender.sendMessage(TextUtil.color(prefix + config.getString("messages.promo-usage", "")));
                    return;
                }
                String rawRate = args[3];
                OptionalDouble parsedRate = PromoManager.parseMultiplier(rawRate);
                if (parsedRate.isEmpty()) {
                    String msg = config.getString("messages.promo-invalid-rate", "&cMức ưu đãi không hợp lệ!")
                            .replace("%input%", rawRate);
                    sender.sendMessage(TextUtil.color(prefix + msg));
                    return;
                }

                long durationSeconds = 0L;
                if (args.length >= 6) {
                    OptionalLong twoTok = VnTimeParser.parseTwoTokenDateTime(args[4], args[5], plugin.getAnnounceManager().getZoneId());
                    if (twoTok.isPresent()) {
                        durationSeconds = Math.max(1L, (twoTok.getAsLong() - System.currentTimeMillis()) / 1000L);
                    } else {
                        String msg = config.getString("messages.promo-invalid-duration", "&cThời lượng không hợp lệ!")
                                .replace("%input%", args[4] + " " + args[5]);
                        sender.sendMessage(TextUtil.color(prefix + msg));
                        return;
                    }
                } else if (args.length == 5) {
                    OptionalLong parsedDuration = PromoManager.parseDurationSeconds(args[4]);
                    if (parsedDuration.isEmpty()) {
                        String msg = config.getString("messages.promo-invalid-duration", "&cThời lượng không hợp lệ!")
                                .replace("%input%", args[4]);
                        sender.sendMessage(TextUtil.color(prefix + msg));
                        return;
                    }
                    durationSeconds = parsedDuration.getAsLong();
                }

                double mult = parsedRate.getAsDouble();
                String displayLabel = PromoManager.formatLabel(rawRate, mult);
                pm.startPromo(mult, displayLabel, durationSeconds);

                Map<String, String> placeholders = Map.of(
                        "%promo_label%", pm.getLabel(),
                        "%promo_time%", pm.getFormattedTimeLeft()
                );
                String ok = config.getString("messages.promo-started-admin", "&aĐã bật ưu đãi nạp!");
                sender.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(ok, placeholders)));
            }
            case "stop" -> {
                pm.stopPromo(true);
                sender.sendMessage(TextUtil.color(prefix + config.getString("messages.promo-stopped-admin", "&eĐã tắt ưu đãi nạp.")));
            }
            case "status" -> {
                if (!pm.isActive()) {
                    sender.sendMessage(TextUtil.color(prefix + config.getString("messages.promo-status-inactive", "&7Không có ưu đãi.")));
                    return;
                }
                Map<String, String> placeholders = Map.of(
                        "%promo_label%", pm.getLabel(),
                        "%promo_multiplier%", String.format(Locale.US, "%.2f", pm.getMultiplier()).replaceAll("\\.?0+$", ""),
                        "%promo_time%", pm.getFormattedTimeLeft()
                );
                String msg = config.getString("messages.promo-status-active", "");
                sender.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(msg, placeholders)));
            }
            default -> sender.sendMessage(TextUtil.color(prefix + config.getString("messages.promo-usage", "")));
        }
    }

    private void handleGive(CommandSender sender, String[] args, String prefix) {
        FileConfiguration config = plugin.getConfig();
        if (args.length < 4) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("messages.usage", "")));
            return;
        }

        String rawPlayerName = args[2].trim();
        if (!SAFE_PLAYER_NAME.matcher(rawPlayerName).matches()) {
            String msg = config.getString("messages.invalid-player", "&cTên người chơi không hợp lệ: %player%")
                    .replace("%player%", rawPlayerName);
            sender.sendMessage(TextUtil.color(prefix + msg));
            return;
        }

        Player onlineTarget = Bukkit.getPlayerExact(rawPlayerName);
        String targetName = onlineTarget != null ? onlineTarget.getName() : rawPlayerName;

        String rawAmount = args[3].trim();
        OptionalLong parsedVnd = AmountParser.parseVnd(rawAmount);
        if (parsedVnd.isEmpty()) {
            String msg = config.getString("messages.invalid-amount", "&cSố tiền không hợp lệ: %input%")
                    .replace("%input%", rawAmount);
            sender.sendMessage(TextUtil.color(prefix + msg));
            return;
        }

        long amountVnd = parsedVnd.getAsLong();
        long minVnd = Math.max(1L, config.getLong("currency.min-vnd", 1000L));
        long maxVnd = Math.max(minVnd, config.getLong("currency.max-vnd", 100_000_000L));
        if (amountVnd < minVnd || amountVnd > maxVnd) {
            String msg = config.getString("messages.amount-out-of-range", "&cSố tiền ngoài giới hạn!")
                    .replace("%min%", AmountParser.formatVnd(minVnd))
                    .replace("%max%", AmountParser.formatVnd(maxVnd));
            sender.sendMessage(TextUtil.color(prefix + msg));
            return;
        }

        PromoManager promoManager = plugin.getPromoManager();
        long vndPerCoin = Math.max(1L, config.getLong("currency.vnd-per-coin", 1000L));
        long baseCoins = BigDecimal.valueOf(amountVnd)
                .divide(BigDecimal.valueOf(vndPerCoin), 0, RoundingMode.CEILING)
                .longValue();
        double multiplier = promoManager.getEffectiveMultiplier();
        long totalCoins = BigDecimal.valueOf(amountVnd)
                .multiply(BigDecimal.valueOf(multiplier))
                .divide(BigDecimal.valueOf(vndPerCoin), 0, RoundingMode.CEILING)
                .longValue();
        long bonusCoins = Math.max(0L, totalCoins - baseCoins);

        if (totalCoins <= 0L) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("messages.coin-zero", "&cSố tiền quá nhỏ!")));
            return;
        }

        String promoNote = "";
        if (bonusCoins > 0L) {
            String rateLabel = promoManager.isActive()
                    ? promoManager.getLabel()
                    : PromoManager.formatLabel(null, multiplier);
            promoNote = " &d(" + baseCoins + " gốc + " + bonusCoins + " ưu đãi " + rateLabel + ")";
        }

        String amountFormatted = AmountParser.formatVnd(amountVnd);
        String amountShort = AmountParser.formatShort(amountVnd);

        Map<String, String> placeholders = new HashMap<>();
        placeholders.put("%player%", targetName);
        placeholders.put("%coin%", String.valueOf(totalCoins));
        placeholders.put("%base_coin%", String.valueOf(baseCoins));
        placeholders.put("%bonus_coin%", String.valueOf(bonusCoins));
        placeholders.put("%promo_note%", promoNote);
        placeholders.put("%amount_vnd%", String.valueOf(amountVnd));
        placeholders.put("%amount_formatted%", amountFormatted);
        placeholders.put("%amount_short%", amountShort);
        placeholders.put("%admin%", sender.getName());

        // 1. Dispatch console coin commands
        for (String cmdTemplate : config.getStringList("currency.coin-commands")) {
            if (cmdTemplate == null || cmdTemplate.isBlank()) {
                continue;
            }
            String resolvedCmd = TextUtil.replacePlaceholders(cmdTemplate, placeholders);
            if (resolvedCmd.startsWith("/")) {
                resolvedCmd = resolvedCmd.substring(1);
            }
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), resolvedCmd);
        }

        // 2. Trigger global server buff
        BuffManager buffManager = plugin.getBuffManager();
        List<BuffEffectEntry> triggeredEffects = buffManager.triggerBuff(targetName);
        String effectsSummary = buffManager.formatEffectsSummary(triggeredEffects);

        placeholders.put("%effects%", effectsSummary);
        placeholders.put("%duration%", String.valueOf(buffManager.getDurationMinutes()));
        placeholders.put("%time_left%", TextUtil.formatDuration(buffManager.getRemainingSeconds()));

        // 3. Broadcast announcement to entire server
        for (String line : config.getStringList("messages.broadcast")) {
            Bukkit.broadcast(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
        }

        // 4. Title & Sound for all online players
        sendGlobalTitleAndSound(config, placeholders);

        // 5. Private thank-you message for donor if online
        if (onlineTarget != null && onlineTarget.isOnline()) {
            String donorMsg = config.getString("messages.donor-private", "");
            if (donorMsg != null && !donorMsg.isBlank()) {
                onlineTarget.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(donorMsg, placeholders)));
            }
        }

        // 6. Distribute Lì Xì (Money + EXP) to donor & all online players
        LuckyMoneyManager.RewardResult lixi = plugin.getLuckyMoneyManager()
                .distributeLuckyMoney(targetName, onlineTarget, amountVnd);

        // 7. Feedback to Admin
        String adminSuccess = config.getString("messages.admin-success", "&aĐã nạp thành công!");
        sender.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(adminSuccess, placeholders)));

        // 8. Async UTC+7 log
        String promoLogTag = bonusCoins > 0L
                ? " (base=" + baseCoins + ", bonus=+" + bonusCoins + ")"
                : "";
        String lixiLogTag = lixi.donorMoney() > 0 || lixi.donorExpLevels() > 0 || lixi.serverRecipients() > 0
                ? " | lixi_donor=" + LuckyMoneyManager.formatMoneyShort(lixi.donorMoney()) + "+" + lixi.donorExpLevels() + "lv | lixi_players=" + lixi.serverRecipients()
                : "";
        plugin.getDonateLogger().logAsync(sender.getName(), targetName, amountVnd, totalCoins, effectsSummary + promoLogTag + lixiLogTag);
    }

    private void sendGlobalTitleAndSound(FileConfiguration config, Map<String, String> placeholders) {
        boolean titleEnabled = config.getBoolean("title.enabled", true);
        boolean soundEnabled = config.getBoolean("sound.enabled", true);

        Title title = null;
        if (titleEnabled) {
            String main = TextUtil.replacePlaceholders(config.getString("title.main", ""), placeholders);
            String sub = TextUtil.replacePlaceholders(config.getString("title.sub", ""), placeholders);
            long fadeIn = Math.max(0L, config.getLong("title.fade-in-ticks", 10L)) * 50L;
            long stay = Math.max(0L, config.getLong("title.stay-ticks", 70L)) * 50L;
            long fadeOut = Math.max(0L, config.getLong("title.fade-out-ticks", 20L)) * 50L;

            title = Title.title(
                    TextUtil.color(main),
                    TextUtil.color(sub),
                    Title.Times.times(Duration.ofMillis(fadeIn), Duration.ofMillis(stay), Duration.ofMillis(fadeOut))
            );
        }

        Sound sound = null;
        if (soundEnabled) {
            String rawKey = config.getString("sound.key", "entity.player.levelup").trim().toLowerCase(Locale.ROOT);
            if (!rawKey.contains(":")) {
                rawKey = "minecraft:" + rawKey;
            }
            float volume = (float) config.getDouble("sound.volume", 0.9);
            float pitch = (float) config.getDouble("sound.pitch", 1.1);
            try {
                sound = Sound.sound(Key.key(rawKey), Sound.Source.MASTER, volume, pitch);
            } catch (Exception ex) {
                plugin.getLogger().warning("Sound key không hợp lệ trong config.yml: " + rawKey);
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

    private void handleReload(CommandSender sender, String prefix) {
        plugin.reloadPluginConfig();
        sender.sendMessage(TextUtil.color(prefix + plugin.getConfig().getString("messages.reloaded", "&aĐã tải lại cấu hình!")));
    }

    private void handleStatus(CommandSender sender, String prefix) {
        BuffManager bm = plugin.getBuffManager();
        FileConfiguration config = plugin.getConfig();
        if (!bm.isActive()) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("messages.status-inactive", "&7Không có buff.")));
            return;
        }
        Map<String, String> placeholders = Map.of(
                "%donor%", bm.getLastDonor(),
                "%effects%", bm.getActiveEffectsSummary(),
                "%time%", TextUtil.formatDuration(bm.getRemainingSeconds())
        );
        String msg = config.getString("messages.status-active", "");
        sender.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(msg, placeholders)));
    }

    private void handleClear(CommandSender sender, String prefix) {
        plugin.getBuffManager().clearBuff();
        sender.sendMessage(TextUtil.color(prefix + plugin.getConfig().getString("messages.cleared", "&eĐã xóa buff.")));
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission("soranap.admin")) {
            if (args.length == 1) {
                return filterPrefix(List.of("info"), args[0]);
            }
            return List.of();
        }

        if (args.length == 1) {
            return filterPrefix(List.of("admin", "help", "info"), args[0]);
        }

        if (args.length == 2 && args[0].equalsIgnoreCase("admin")) {
            return filterPrefix(List.of("give", "promo", "status", "clear", "reload", "help"), args[1]);
        }

        if (args.length == 3 && args[0].equalsIgnoreCase("admin")) {
            if (args[1].equalsIgnoreCase("give")) {
                List<String> names = new ArrayList<>();
                for (Player player : Bukkit.getOnlinePlayers()) {
                    names.add(player.getName());
                }
                return filterPrefix(names, args[2]);
            }
            if (args[1].equalsIgnoreCase("promo")) {
                return filterPrefix(List.of("start", "stop", "status"), args[2]);
            }
        }

        if (args.length == 4 && args[0].equalsIgnoreCase("admin")) {
            if (args[1].equalsIgnoreCase("give")) {
                return filterPrefix(AMOUNT_SUGGESTIONS, args[3]);
            }
            if (args[1].equalsIgnoreCase("promo") && args[2].equalsIgnoreCase("start")) {
                return filterPrefix(PROMO_RATE_SUGGESTIONS, args[3]);
            }
        }

        if (args.length == 5 && args[0].equalsIgnoreCase("admin")
                && args[1].equalsIgnoreCase("promo")
                && args[2].equalsIgnoreCase("start")) {
            return filterPrefix(PROMO_DURATION_SUGGESTIONS, args[4]);
        }

        return List.of();
    }

    private List<String> filterPrefix(List<String> candidates, String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(candidate);
            }
        }
        return result;
    }
}
