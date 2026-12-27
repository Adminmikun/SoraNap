package vn.soramc.soranap.command;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.manager.AnnounceManager;
import vn.soramc.soranap.util.TextUtil;
import vn.soramc.soranap.util.VnTimeParser;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class NapThongBaoCommand implements CommandExecutor, TabCompleter {

    private static final Pattern REPEAT_COUNT_PATTERN = Pattern.compile("^([0-9]+)(?:l|lan)?$", Pattern.CASE_INSENSITIVE);
    private static final List<String> SUB_SUGGESTIONS = List.of("\"Nội dung ưu đãi\"", "help", "status", "stop", "tat", "off", "interval");
    private static final List<String> TIME_SUGGESTIONS = List.of("30m", "2h", "1d", "23:59", "forever");
    private static final List<String> REPEAT_SUGGESTIONS = List.of("30s", "60s", "120s", "5l", "10l", "10");

    private final SoraNapPlugin plugin;

    public NapThongBaoCommand(SoraNapPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        FileConfiguration config = plugin.getConfig();
        String prefix = config.getString("messages.prefix", "&6&l[SoraNap] &r");

        if (!sender.hasPermission("soranap.admin")) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("messages.no-permission", "&cBạn không có quyền!")));
            return true;
        }

        AnnounceManager am = plugin.getAnnounceManager();

        if (args.length == 0 || (args.length == 1 && args[0].equalsIgnoreCase("status"))) {
            if (!am.isActive()) {
                sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.status-inactive", "&7Hiện không có thông báo nạp nào.")));
                sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.usage", "")));
            } else {
                String msg = config.getString("announce.messages.status-active", "");
                sender.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(msg, Map.of(
                        "%content%", am.getContent(),
                        "%time%", am.getFormattedTimeLeft(),
                        "%end_time_vn%", am.getFormattedEndTimeVn(),
                        "%interval%", am.getRepeatModeDisplay()
                ))));
            }
            return true;
        }

        if (args.length == 1) {
            String single = args[0].toLowerCase(Locale.ROOT);
            if (single.equals("help") || single.equals("?")) {
                for (String line : config.getStringList("announce.messages.help")) {
                    sender.sendMessage(TextUtil.color(line));
                }
                return true;
            }
            if (single.equals("stop") || single.equals("off") || single.equals("tat") || single.equals("clear")) {
                am.stopAnnounce(true);
                sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.stopped-admin", "&eĐã tắt thông báo nạp.")));
                return true;
            }
        }

        if (args.length == 2 && args[0].equalsIgnoreCase("interval")) {
            if (!am.isActive()) {
                sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.status-inactive", "&7Hiện không có thông báo nạp nào.")));
                return true;
            }
            OptionalLong parsedInterval = VnTimeParser.parseIntervalSeconds(args[1]);
            if (parsedInterval.isEmpty()) {
                sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.invalid-interval", "&cSố giây không hợp lệ!")));
                return true;
            }
            am.updateIntervalSeconds(parsedInterval.getAsLong());
            String msg = config.getString("announce.messages.interval-updated", "&aĐã đổi chu kỳ nhắc lại thành &e%interval%&a!")
                    .replace("%interval%", parsedInterval.getAsLong() + "s");
            sender.sendMessage(TextUtil.color(prefix + msg));
            return true;
        }

        // Parse: /napthongbao "<nội dung>" <time> [lặp_giây_hoặc_số_lần]
        String full = String.join(" ", args).trim().replace('\u201c', '"').replace('\u201d', '"');
        if (!full.startsWith("\"")) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.usage", "")));
            return true;
        }

        int closeQuote = full.indexOf('"', 1);
        if (closeQuote <= 1) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.usage", "")));
            return true;
        }

        String content = full.substring(1, closeQuote).trim();
        if (content.isEmpty()) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.usage", "")));
            return true;
        }

        String remainder = full.substring(closeQuote + 1).trim();
        String[] tail = remainder.isEmpty() ? new String[0] : remainder.split("\\s+");
        if (tail.length == 0) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.usage", "")));
            return true;
        }

        ZoneId zone = am.getZoneId();
        long endEpochMillis = 0L;
        int repeatArgIndex = 0;

        if (tail.length >= 2) {
            OptionalLong twoTokenDate = VnTimeParser.parseTwoTokenDateTime(tail[0], tail[1], zone);
            if (twoTokenDate.isPresent()) {
                endEpochMillis = twoTokenDate.getAsLong();
                repeatArgIndex = 2;
            }
        }

        if (repeatArgIndex == 0 && tail.length >= 1) {
            OptionalLong singleEnd = VnTimeParser.parseEndEpochMillis(tail[0], zone);
            if (singleEnd.isEmpty()) {
                String err = config.getString("announce.messages.invalid-time", "&cThời gian không hợp lệ: &f%input%")
                        .replace("%input%", tail[0]);
                sender.sendMessage(TextUtil.color(prefix + err));
                return true;
            }
            endEpochMillis = singleEnd.getAsLong();
            repeatArgIndex = 1;
        }

        // Parse optional repeat argument: <60s / 2m> OR <10 / 10l>
        if (repeatArgIndex + 1 < tail.length) {
            sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.usage", "")));
            return true;
        }
        if (repeatArgIndex < tail.length) {
            String repeatToken = tail[repeatArgIndex].trim();
            OptionalLong durationSec = VnTimeParser.parseRelativeDurationSeconds(repeatToken);
            if (durationSec.isPresent()) {
                am.startByInterval(content, endEpochMillis, durationSec.getAsLong());
            } else {
                Matcher countMatcher = REPEAT_COUNT_PATTERN.matcher(repeatToken);
                if (countMatcher.matches()) {
                    try {
                        int count = Integer.parseInt(countMatcher.group(1));
                        if (count <= 0 || count > 10000) {
                            sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.invalid-repeat", "&cSố lần/giây lặp không hợp lệ!")));
                            return true;
                        }
                        am.startByCount(content, endEpochMillis, count);
                    } catch (NumberFormatException ex) {
                        sender.sendMessage(TextUtil.color(prefix + config.getString("announce.messages.invalid-repeat", "&cSố lần/giây lặp không hợp lệ!")));
                        return true;
                    }
                } else {
                    String err = config.getString("announce.messages.invalid-repeat", "&cTham số lặp lại không hợp lệ: &f%input%")
                            .replace("%input%", repeatToken);
                    sender.sendMessage(TextUtil.color(prefix + err));
                    return true;
                }
            }
        } else {
            am.startByInterval(content, endEpochMillis, 0L);
        }

        String ok = config.getString("announce.messages.started-admin", "&aĐã bật thông báo nạp!");
        sender.sendMessage(TextUtil.color(prefix + TextUtil.replacePlaceholders(ok, Map.of(
                "%content%", content,
                "%time%", am.isActive() ? am.getFormattedTimeLeft() : "1 lần",
                "%end_time_vn%", am.isActive() ? am.getFormattedEndTimeVn() : "Đã gửi xong",
                "%interval%", am.isActive() ? am.getRepeatModeDisplay() : "1 lần"
        ))));
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission("soranap.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            return filterPrefix(SUB_SUGGESTIONS, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("interval")) {
            return filterPrefix(List.of("30s", "60s", "120s", "300s"), args[1]);
        }

        String joined = String.join(" ", args).replace('\u201c', '"').replace('\u201d', '"');
        if (joined.startsWith("\"")) {
            int closeIdx = joined.indexOf('"', 1);
            if (closeIdx <= 1) {
                return List.of();
            }
            String after = joined.substring(closeIdx + 1).trim();
            int afterCount = after.isEmpty() ? 0 : after.split("\\s+").length;
            boolean endsWithSpace = args[args.length - 1].isEmpty();
            int slot = endsWithSpace ? afterCount + 1 : Math.max(1, afterCount);
            if (slot == 1) {
                return filterPrefix(TIME_SUGGESTIONS, args[args.length - 1]);
            }
            if (slot == 2) {
                return filterPrefix(REPEAT_SUGGESTIONS, args[args.length - 1]);
            }
        }
        return List.of();
    }

    private List<String> filterPrefix(List<String> candidates, String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(lower)) {
                result.add(c);
            }
        }
        return result;
    }
}
