package vn.soramc.soranap.command;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.hook.SoraCoinBridge;
import vn.soramc.soranap.listener.CoinWatchListener;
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
import java.util.UUID;
import java.util.regex.Pattern;

public final class NapCommand implements CommandExecutor, TabCompleter {

    private static final Pattern SAFE_PLAYER_NAME = Pattern.compile("^[.*]?[a-zA-Z0-9_][a-zA-Z0-9_-]{0,31}$");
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
            case "give" -> handleGive(sender, args, prefix, true);
            case "trigger", "notify" -> handleGive(sender, args, prefix, false);
            case "promo" -> handlePromo(sender, args, prefix);
            case "reload" -> handleReload(sender, prefix);
            case "status" -> handleStatus(sender, prefix);
            case "clear" -> handleClear(sender, prefix);
            case "help" -> showAdminHelp(sender);
            default -> showAdminHelp(sender);
        }
        return true;
    }

    /**
     * Called directly by {@link SoraCoinBridge} ONLY AFTER SoraCoin has committed a deposit,
     * top-up package, or personal offer atomically to SQLite.
     */
    public void triggerFromSoraCoinEvent(
            @Nullable UUID playerUuid,
            String rawPlayerName,
            long coinsAdded,
            long instantCoins,
            long priceVnd,
            String packageName,
            String actorLabel,
            String source
    ) {
        if (rawPlayerName == null || !SAFE_PLAYER_NAME.matcher(rawPlayerName).matches() || coinsAdded <= 0L) {
            return;
        }
        FileConfiguration config = plugin.getConfig();
        long vndPerCoin = Math.max(1L, config.getLong("currency.vnd-per-coin", 1000L));
        long maxVnd = Math.max(1_000L, config.getLong("currency.max-vnd", 100_000_000L));

        boolean isPackageOrOffer = "PACKAGE".equalsIgnoreCase(source) || "PERSONAL_OFFER".equalsIgnoreCase(source);
        long resolvedVnd;
        if (priceVnd > 0L) {
            resolvedVnd = Math.min(priceVnd, maxVnd);
        } else if (isPackageOrOffer) {
            resolvedVnd = 0L;
        } else {
            resolvedVnd = safeMultiplyClamped(coinsAdded, vndPerCoin, maxVnd);
        }

        String sourceTag = (packageName != null && !packageName.isBlank())
                ? actorLabel + "/SoraCoin:" + packageName
                : actorLabel + "/SoraCoin:" + source;

        executeCelebration(
                null,
                sourceTag,
                playerUuid,
                rawPlayerName,
                resolvedVnd,
                coinsAdded,
                coinsAdded,
                0L,
                "",
                false,
                false,
                isPackageOrOffer
        );
    }

    /**
     * Fallback called by CoinWatchListener when an external coin-give command (e.g. PlayerPoints)
     * credits coins to a member's account. Does NOT re-dispatch coin-commands.
     */
    public void triggerExternalCoinDeposit(String rawPlayerName, long coins, String actorLabel) {
        if (rawPlayerName == null || !SAFE_PLAYER_NAME.matcher(rawPlayerName).matches() || coins <= 0L) {
            return;
        }
        FileConfiguration config = plugin.getConfig();
        long vndPerCoin = Math.max(1L, config.getLong("currency.vnd-per-coin", 1000L));
        long maxVnd = Math.max(1_000L, config.getLong("currency.max-vnd", 100_000_000L));
        long amountVnd = safeMultiplyClamped(coins, vndPerCoin, maxVnd);

        executeCelebration(
                null,
                actorLabel,
                null,
                rawPlayerName,
                amountVnd,
                coins,
                coins,
                0L,
                "",
                false,
                false,
                false
        );
    }

    private static long safeMultiplyClamped(long a, long b, long maxCap) {
        if (a <= 0L || b <= 0L) {
            return 0L;
        }
        if (a > maxCap / b) {
            return maxCap;
        }
        return a * b;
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

    private void handleGive(CommandSender sender, String[] args, String prefix, boolean dispatchCoinCommands) {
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

        String rawAmount = args[3].trim();
        long minVnd = Math.max(1L, config.getLong("currency.min-vnd", 1000L));
        long maxVnd = Math.max(minVnd, config.getLong("currency.max-vnd", 100_000_000L));

        long amountVnd;
        if (!dispatchCoinCommands && (rawAmount.equals("0") || rawAmount.equalsIgnoreCase("0d") || rawAmount.equalsIgnoreCase("0đ"))) {
            amountVnd = 0L;
        } else {
            OptionalLong parsedVnd = AmountParser.parseVnd(rawAmount);
            if (parsedVnd.isEmpty()) {
                String msg = config.getString("messages.invalid-amount", "&cSố tiền không hợp lệ: %input%")
                        .replace("%input%", rawAmount);
                sender.sendMessage(TextUtil.color(prefix + msg));
                return;
            }
            amountVnd = parsedVnd.getAsLong();
            if (dispatchCoinCommands && (amountVnd < minVnd || amountVnd > maxVnd)) {
                String msg = config.getString("messages.amount-out-of-range", "&cSố tiền ngoài giới hạn!")
                        .replace("%min%", AmountParser.formatVnd(minVnd))
                        .replace("%max%", AmountParser.formatVnd(maxVnd));
                sender.sendMessage(TextUtil.color(prefix + msg));
                return;
            }
            if (!dispatchCoinCommands && amountVnd > maxVnd) {
                amountVnd = maxVnd;
            }
        }

        // Optional explicit coin count for /nap admin trigger <player> <vnd> [coins]
        Long explicitCoins = null;
        if (!dispatchCoinCommands && args.length >= 5) {
            try {
                long c = Long.parseLong(args[4].trim());
                if (c > 0L) {
                    explicitCoins = c;
                }
            } catch (NumberFormatException ignored) {
                // Ignore non-numeric trailing args in trigger mode
            }
        }

        PromoManager promoManager = plugin.getPromoManager();
        long vndPerCoin = Math.max(1L, config.getLong("currency.vnd-per-coin", 1000L));
        long baseCoins;
        long totalCoins;
        long bonusCoins;
        String promoNote = "";

        if (explicitCoins != null) {
            baseCoins = explicitCoins;
            totalCoins = explicitCoins;
            bonusCoins = 0L;
        } else if (!dispatchCoinCommands) {
            // Trigger-only without explicit coins: compute base estimate without fabricating promo bonus
            try {
                baseCoins = amountVnd > 0L
                        ? BigDecimal.valueOf(amountVnd).divide(BigDecimal.valueOf(vndPerCoin), 0, RoundingMode.CEILING).longValueExact()
                        : 0L;
            } catch (ArithmeticException ex) {
                String msg = config.getString("messages.amount-out-of-range", "&cSố tiền ngoài giới hạn!")
                        .replace("%min%", AmountParser.formatVnd(minVnd))
                        .replace("%max%", AmountParser.formatVnd(maxVnd));
                sender.sendMessage(TextUtil.color(prefix + msg));
                return;
            }
            totalCoins = baseCoins;
            bonusCoins = 0L;
        } else {
            try {
                baseCoins = BigDecimal.valueOf(amountVnd)
                        .divide(BigDecimal.valueOf(vndPerCoin), 0, RoundingMode.CEILING)
                        .longValueExact();
                double multiplier = promoManager.getEffectiveMultiplier();
                totalCoins = BigDecimal.valueOf(amountVnd)
                        .multiply(BigDecimal.valueOf(multiplier))
                        .divide(BigDecimal.valueOf(vndPerCoin), 0, RoundingMode.CEILING)
                        .longValueExact();
                bonusCoins = Math.max(0L, totalCoins - baseCoins);
                if (bonusCoins > 0L) {
                    String rateLabel = promoManager.isActive()
                            ? promoManager.getLabel()
                            : PromoManager.formatLabel(null, multiplier);
                    promoNote = " &d(" + baseCoins + " gốc + " + bonusCoins + " ưu đãi " + rateLabel + ")";
                }
            } catch (ArithmeticException ex) {
                String msg = config.getString("messages.amount-out-of-range", "&cSố tiền ngoài giới hạn!")
                        .replace("%min%", AmountParser.formatVnd(minVnd))
                        .replace("%max%", AmountParser.formatVnd(maxVnd));
                sender.sendMessage(TextUtil.color(prefix + msg));
                return;
            }
        }

        if (dispatchCoinCommands && totalCoins <= 0L) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("messages.coin-zero", "&cSố tiền quá nhỏ!")));
            return;
        }

        // If SoraCoin direct API bridge is active on /nap admin give, credit atomically FIRST and ONLY celebrate if DB succeeds
        SoraCoinBridge bridge = plugin.getSoraCoinBridge();
        if (dispatchCoinCommands && bridge != null && bridge.isConnected()) {
            final long finalVnd = amountVnd;
            final long finalTotalCoins = totalCoins;
            final long finalBaseCoins = baseCoins;
            final long finalBonusCoins = bonusCoins;
            final String finalPromoNote = promoNote;
            final String actorName = sender.getName();

            bridge.giveByName(rawPlayerName, totalCoins, actorName, "")
                    .thenAccept(outcome -> {
                        if (!plugin.isEnabled()) {
                            return;
                        }
                        try {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (!plugin.isEnabled()) {
                                return;
                            }
                        if (!outcome.success()) {
                            String errMsg = config.getString(
                                            "messages.coin-credit-failed",
                                            "&#FF6B6BKhông thể cộng Sora Coin cho &f%player% &#FF6B6B(Lý do: &#FFE066%error%&#FF6B6B). Đã hủy phát Buff & Lì Xì."
                                    )
                                    .replace("%player%", rawPlayerName)
                                    .replace("%error%", outcome.errorKey() != null ? outcome.errorKey() : "database-error");
                            sender.sendMessage(TextUtil.color(prefix + errMsg));
                            return;
                        }
                        executeCelebration(
                                sender,
                                actorName,
                                null,
                                rawPlayerName,
                                finalVnd,
                                finalTotalCoins,
                                finalBaseCoins,
                                finalBonusCoins,
                                finalPromoNote,
                                false,
                                true,
                                false
                        );
                        });
                        } catch (IllegalPluginAccessException ignored) {
                        }
                    });
            return;
        }

        executeCelebration(
                sender,
                sender.getName(),
                null,
                rawPlayerName,
                amountVnd,
                totalCoins,
                baseCoins,
                bonusCoins,
                promoNote,
                dispatchCoinCommands,
                false,
                false
        );
    }

    private void executeCelebration(
            @Nullable CommandSender adminSender,
            String actorName,
            @Nullable UUID knownTargetUuid,
            String rawPlayerName,
            long amountVnd,
            long totalCoins,
            long baseCoins,
            long bonusCoins,
            String promoNote,
            boolean dispatchCoinCommands,
            boolean creditedViaBridge,
            boolean skipDonorPrivate
    ) {
        FileConfiguration config = plugin.getConfig();
        String prefix = config.getString("messages.prefix", "&6&l[SoraNap] &r");

        Player onlineTarget = knownTargetUuid != null ? Bukkit.getPlayer(knownTargetUuid) : Bukkit.getPlayerExact(rawPlayerName);
        if (onlineTarget == null) {
            onlineTarget = Bukkit.getPlayerExact(rawPlayerName);
        }
        String targetName = onlineTarget != null ? onlineTarget.getName() : rawPlayerName;
        UUID resolvedUuid = onlineTarget != null ? onlineTarget.getUniqueId() : knownTargetUuid;

        CoinWatchListener watchListener = plugin.getCoinWatchListener();
        if (watchListener != null) {
            watchListener.markTriggered(targetName);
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
        placeholders.put("%admin%", actorName);

        // 1. Dispatch console coin commands ONLY in fallback mode (when SoraCoinBridge is not active)
        if (dispatchCoinCommands) {
            Runnable dispatch = () -> {
                for (String cmdTemplate : config.getStringList("currency.coin-commands")) {
                    if (cmdTemplate == null || cmdTemplate.isBlank()) {
                        continue;
                    }
                    String resolvedCmd = sanitizeControlChars(TextUtil.replacePlaceholders(cmdTemplate, placeholders)).trim();
                    if (resolvedCmd.startsWith("/")) {
                        resolvedCmd = resolvedCmd.substring(1).trim();
                    }
                    if (!resolvedCmd.isBlank()) {
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), resolvedCmd);
                    }
                }
            };
            if (watchListener != null) {
                watchListener.runSuppressed(dispatch);
            } else {
                dispatch.run();
            }
        }

        // 2. Trigger global server buff (Hero of the Village default + random additional effects, 30m)
        BuffManager buffManager = plugin.getBuffManager();
        List<BuffEffectEntry> triggeredEffects = buffManager.triggerBuff(targetName);
        String effectsSummary = buffManager.formatEffectsSummary(triggeredEffects);

        placeholders.put("%effects%", effectsSummary);
        placeholders.put("%duration%", String.valueOf(buffManager.getDurationMinutes()));
        placeholders.put("%time_left%", TextUtil.formatDuration(buffManager.getRemainingSeconds()));

        // 3. Distribute Lì Xì BEFORE broadcast so announcement truthfully reflects actual rewards
        boolean luckyMoneyEnabled = config.getBoolean("lucky-money.enabled", true);
        LuckyMoneyManager.RewardResult lixi = plugin.getLuckyMoneyManager()
                .distributeLuckyMoney(resolvedUuid, targetName, onlineTarget, amountVnd);

        // 4. Broadcast announcement to entire server (skip Lì Xì line if lucky-money is disabled)
        for (String line : config.getStringList("messages.broadcast")) {
            if (!luckyMoneyEnabled && line != null) {
                String lowerLine = line.toLowerCase(Locale.ROOT);
                if (lowerLine.contains("lì xì") || lowerLine.contains("li xi")) {
                    continue;
                }
            }
            Bukkit.broadcast(TextUtil.color(TextUtil.replacePlaceholders(line, placeholders)));
        }

        // 5. Title & Sound for all online players
        sendGlobalTitleAndSound(config, placeholders);

        // 6. Private thank-you message for donor if online (skipped for SoraCoin packages/offers since SoraCoin sends its own detailed receipt)
        if (!skipDonorPrivate && onlineTarget != null && onlineTarget.isOnline()) {
            String donorMsg = config.getString("messages.donor-private", "");
            if (donorMsg != null && !donorMsg.isBlank()) {
                onlineTarget.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(donorMsg, placeholders)));
            }
        }

        // 7. Feedback to Admin (if invoked via command)
        if (adminSender != null) {
            String successKey = (dispatchCoinCommands || creditedViaBridge)
                    ? "messages.admin-success"
                    : "messages.admin-trigger-success";
            String fallback = successKey.equals("messages.admin-success")
                    ? "&aĐã nạp thành công!"
                    : "&aĐã kích hoạt thông báo, buff và lì xì cho &b%player%&a (không cộng trùng Coin)!";
            String adminSuccess = config.getString(successKey, fallback);
            adminSender.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(adminSuccess, placeholders)));
        }

        // 8. Async UTC+7 log
        String promoLogTag = bonusCoins > 0L
                ? " (base=" + baseCoins + ", bonus=+" + bonusCoins + ")"
                : "";
        String modeTag = dispatchCoinCommands ? "" : " [api-or-hook]";
        String lixiLogTag = lixi.donorMoney() > 0 || lixi.donorExpLevels() > 0 || lixi.serverRecipients() > 0
                ? " | lixi_donor=" + LuckyMoneyManager.formatMoneyShort(lixi.donorMoney()) + "+" + lixi.donorExpLevels() + "lv | lixi_players=" + lixi.serverRecipients()
                : "";
        plugin.getDonateLogger().logAsync(actorName, targetName, amountVnd, totalCoins, effectsSummary + promoLogTag + modeTag + lixiLogTag);
    }

    private static String sanitizeControlChars(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("[\r\n\u0000]", " ");
    }

    private void sendGlobalTitleAndSound(FileConfiguration config, Map<String, String> placeholders) {
        boolean titleEnabled = config.getBoolean("title.enabled", true);
        boolean soundEnabled = config.getBoolean("sound.enabled", true);

        Title title = null;
        if (titleEnabled) {
            String main = TextUtil.replacePlaceholders(config.getString("title.main", ""), placeholders);
            String sub = TextUtil.replacePlaceholders(config.getString("title.sub", ""), placeholders);
            long fadeIn = Math.min(600L, Math.max(0L, config.getLong("title.fade-in-ticks", 10L))) * 50L;
            long stay = Math.min(600L, Math.max(0L, config.getLong("title.stay-ticks", 70L))) * 50L;
            long fadeOut = Math.min(600L, Math.max(0L, config.getLong("title.fade-out-ticks", 20L))) * 50L;

            title = Title.title(
                    TextUtil.color(main),
                    TextUtil.color(sub),
                    Title.Times.times(Duration.ofMillis(fadeIn), Duration.ofMillis(stay), Duration.ofMillis(fadeOut))
            );
        }

        Sound sound = null;
        if (soundEnabled) {
            String rawKey = config.getString("sound.key", "entity.ender_dragon.growl").trim().toLowerCase(Locale.ROOT);
            if (!rawKey.contains(":")) {
                rawKey = "minecraft:" + rawKey;
            }
            float volume = (float) Math.max(0.0, Math.min(2.0, config.getDouble("sound.volume", 1.0)));
            float pitch = (float) Math.max(0.5, Math.min(2.0, config.getDouble("sound.pitch", 1.0)));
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
            return filterPrefix(List.of("give", "trigger", "promo", "status", "clear", "reload", "help"), args[1]);
        }

        if (args.length == 3 && args[0].equalsIgnoreCase("admin")) {
            if (args[1].equalsIgnoreCase("give") || args[1].equalsIgnoreCase("trigger") || args[1].equalsIgnoreCase("notify")) {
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
            if (args[1].equalsIgnoreCase("give") || args[1].equalsIgnoreCase("trigger") || args[1].equalsIgnoreCase("notify")) {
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
