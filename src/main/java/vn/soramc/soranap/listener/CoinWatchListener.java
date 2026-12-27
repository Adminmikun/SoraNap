package vn.soramc.soranap.listener;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.hook.SoraCoinBridge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Fallback listener for external coin-give commands (e.g. PlayerPoints or older SoraCoin versions).
 * When SoraCoin v1.0.1+ is connected via {@link SoraCoinBridge}, SoraCoin commands ("coin", "soracoin")
 * are ignored here because {@code SoraCoinDepositEvent} provides guaranteed post-DB-commit accuracy.
 */
public final class CoinWatchListener implements Listener {

    private static final Pattern SAFE_PLAYER_NAME = Pattern.compile("^[.*]?[a-zA-Z0-9_][a-zA-Z0-9_-]{0,31}$");
    private static final Set<String> SORACOIN_BASE_COMMANDS = Set.of("coin", "soracoin");
    private static final Set<String> ALWAYS_IGNORED_SUBCOMMANDS = Set.of(
            "pay", "chuyen", "transfer", "send", "take", "remove", "set", "reset", "look", "me", "top", "bal", "balance", "add"
    );

    private final SoraNapPlugin plugin;
    private final ThreadLocal<Boolean> selfDispatchSuppressed = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private final Map<String, Long> recentTriggerByPlayer = new ConcurrentHashMap<>();

    public CoinWatchListener(SoraNapPlugin plugin) {
        this.plugin = plugin;
    }

    public void runSuppressed(Runnable action) {
        Boolean prev = selfDispatchSuppressed.get();
        selfDispatchSuppressed.set(Boolean.TRUE);
        try {
            action.run();
        } finally {
            selfDispatchSuppressed.set(prev);
        }
    }

    public void markTriggered(String playerName) {
        if (playerName != null && !playerName.isBlank()) {
            long now = System.currentTimeMillis();
            recentTriggerByPlayer.put(playerName.toLowerCase(Locale.ROOT), now);
            pruneExpiredIfLarge(now);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onServerCommand(ServerCommandEvent event) {
        if (Boolean.TRUE.equals(selfDispatchSuppressed.get())) {
            return;
        }
        handleRawCommand(event.getCommand(), event.getSender().getName(), null, true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (Boolean.TRUE.equals(selfDispatchSuppressed.get())) {
            return;
        }
        Player sender = event.getPlayer();
        handleRawCommand(event.getMessage(), sender.getName(), sender, false);
    }

    private void handleRawCommand(String rawCommand, String actorName, Player playerSender, boolean isConsole) {
        FileConfiguration config = plugin.getConfig();
        if (!config.getBoolean("soracoin-hook.enabled", true)) {
            return;
        }
        if (rawCommand == null || rawCommand.isBlank()) {
            return;
        }

        String trimmed = rawCommand.trim();
        if (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty()) {
            return;
        }

        List<String> tokens = tokenizeRespectingQuotes(trimmed);
        if (tokens.size() < 4) {
            return;
        }

        // Normalize base command (strip plugin namespace like "soracoin:coin" -> "coin")
        String baseCmd = tokens.get(0).toLowerCase(Locale.ROOT);
        int colonIdx = baseCmd.indexOf(':');
        if (colonIdx >= 0 && colonIdx + 1 < baseCmd.length()) {
            baseCmd = baseCmd.substring(colonIdx + 1);
        }

        // If direct SoraCoin event bridge is active, skip SoraCoin commands here (handled post-DB-commit)
        SoraCoinBridge bridge = plugin.getSoraCoinBridge();
        if (bridge != null && bridge.isConnected() && SORACOIN_BASE_COMMANDS.contains(baseCmd)) {
            return;
        }

        Set<String> watchedCommands = toLowerSet(config.getStringList("soracoin-hook.watch-commands"));
        if (!watchedCommands.contains(baseCmd)) {
            return;
        }

        // Strict permission check matched to the target command plugin (prevents false-positive trigger on denied commands)
        if (!isConsole && playerSender != null && !hasRequiredCommandPermission(playerSender, baseCmd)) {
            return;
        }

        String subCmd = tokens.get(1).toLowerCase(Locale.ROOT);
        if (ALWAYS_IGNORED_SUBCOMMANDS.contains(subCmd)) {
            return;
        }
        Set<String> giveSubs = toLowerSet(config.getStringList("soracoin-hook.give-subcommands"));
        if (!giveSubs.contains(subCmd)) {
            return;
        }

        // Scan flags outside quoted strings only
        Set<String> ignoreFlags = toLowerSet(config.getStringList("soracoin-hook.ignore-flags"));
        boolean hasDepositFlag = false;
        for (int i = 4; i < tokens.size(); i++) {
            String tok = tokens.get(i);
            if (tok.startsWith("\"") && tok.endsWith("\"") && tok.length() >= 2) {
                continue;
            }
            String lowerTok = tok.toLowerCase(Locale.ROOT);
            if (ignoreFlags.contains(lowerTok)) {
                return;
            }
            if (lowerTok.equals("--deposit")) {
                hasDepositFlag = true;
            }
        }

        // For SoraCoin fallback commands, require --deposit so compensation/event rewards don't trigger donation buffs
        if (SORACOIN_BASE_COMMANDS.contains(baseCmd) && !hasDepositFlag) {
            return;
        }

        String targetName = tokens.get(2).trim();
        if (!SAFE_PLAYER_NAME.matcher(targetName).matches()) {
            return;
        }

        long coins = parsePositiveCoins(tokens.get(3));
        long minCoins = Math.max(1L, config.getLong("soracoin-hook.min-coins-to-trigger", 1L));
        if (coins < minCoins) {
            return;
        }

        // Atomic deduplication window to prevent double-trigger race conditions
        long dedupMs = Math.max(0L, config.getLong("soracoin-hook.dedup-cooldown-ms", 2000L));
        String key = targetName.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        AtomicBoolean allowed = new AtomicBoolean(false);
        recentTriggerByPlayer.compute(key, (k, last) -> {
            if (last != null && (now - last) < dedupMs) {
                return last;
            }
            allowed.set(true);
            return now;
        });
        if (!allowed.get()) {
            return;
        }
        pruneExpiredIfLarge(now);

        String sourceLabel = isConsole ? "Console/" + baseCmd : actorName + "/" + baseCmd;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (plugin.isEnabled() && plugin.getNapCommand() != null) {
                plugin.getNapCommand().triggerExternalCoinDeposit(targetName, coins, sourceLabel);
            }
        }, 1L);
    }

    private static boolean hasRequiredCommandPermission(Player sender, String baseCmd) {
        if (sender.isOp()) {
            return true;
        }
        if (SORACOIN_BASE_COMMANDS.contains(baseCmd)) {
            return sender.hasPermission("soracoin.use") && sender.hasPermission("soracoin.admin.give");
        }
        return sender.hasPermission("playerpoints.give");
    }

    private void pruneExpiredIfLarge(long now) {
        if (recentTriggerByPlayer.size() > 256) {
            long ttl = Math.max(10_000L, plugin.getConfig().getLong("soracoin-hook.dedup-cooldown-ms", 2000L) * 5L);
            recentTriggerByPlayer.entrySet().removeIf(e -> (now - e.getValue()) > ttl);
        }
    }

    static List<String> tokenizeRespectingQuotes(String input) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '"') {
                inQuotes = !inQuotes;
                cur.append(c);
            } else if (Character.isWhitespace(c) && !inQuotes) {
                if (!cur.isEmpty()) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (!cur.isEmpty()) {
            out.add(cur.toString());
        }
        return out;
    }

    static long parsePositiveCoins(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1L;
        }
        try {
            long val = Long.parseLong(raw.trim());
            return val > 0L ? val : -1L;
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }

    private Set<String> toLowerSet(List<String> list) {
        Set<String> set = new HashSet<>();
        if (list != null) {
            for (String item : list) {
                if (item != null && !item.isBlank()) {
                    set.add(item.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return set;
    }
}
