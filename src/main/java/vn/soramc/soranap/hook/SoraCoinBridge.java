package vn.soramc.soranap.hook;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import vn.soramc.soranap.SoraNapPlugin;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/**
 * Reflection-safe direct integration bridge with SoraCoin v1.0.1+.
 *
 * <p>Uses Bukkit's dynamic EventExecutor and cached Method handles so SoraNap:
 * <ul>
 *   <li>Listens directly to {@code SoraCoinDepositEvent} fired ONLY AFTER SQLite commits;</li>
 *   <li>Credits coins via {@code SoraCoinAPI.giveByName(...)} and awaits the real DB result before
 *       triggering buffs, lucky money, or broadcasts;</li>
 *   <li>Compiles cleanly as a standalone Maven project without requiring SoraCoin in ~/.m2.</li>
 * </ul>
 */
public final class SoraCoinBridge implements Listener {

    public record GiveOutcome(boolean success, long newBalance, String errorKey) {
    }

    private final SoraNapPlugin plugin;
    private volatile boolean connected;

    private Object apiInstance;
    private Method giveByNameMethod;
    private Method resultSuccessMethod;
    private Method resultNewBalanceMethod;
    private Method resultErrorKeyMethod;

    // Cached getters on SoraCoinDepositEvent
    private Method evPlayerUuid;
    private Method evPlayerName;
    private Method evCoinsAdded;
    private Method evInstantCoins;
    private Method evPriceVnd;
    private Method evPackageName;
    private Method evActor;
    private Method evSource;
    private Method evCountsAsDeposit;
    private Method evSilent;
    private Method evSetHandled;

    public SoraCoinBridge(SoraNapPlugin plugin) {
        this.plugin = plugin;
    }

    @SuppressWarnings("unchecked")
    public boolean tryHook() {
        HandlerList.unregisterAll(this);
        Plugin scPlugin = Bukkit.getPluginManager().getPlugin("SoraCoin");
        if (scPlugin == null || !scPlugin.isEnabled()) {
            this.connected = false;
            return false;
        }
        try {
            ClassLoader cl = scPlugin.getClass().getClassLoader();
            Method getApi = scPlugin.getClass().getMethod("getAPI");
            Object api = getApi.invoke(scPlugin);
            if (api == null) {
                plugin.getLogger().warning("SoraCoin đã bật nhưng getAPI() trả về null — chuyển về chế độ fallback.");
                return false;
            }

            Method giveByName = api.getClass().getMethod(
                    "giveByName", String.class, long.class, boolean.class, String.class, String.class
            );

            Class<?> resultClass = Class.forName("vn.soramc.soracoin.storage.StorageProvider$BalanceMutationResult", true, cl);
            Method resSuccess = resultClass.getMethod("success");
            Method resNewBalance = resultClass.getMethod("newBalance");
            Method resErrorKey = resultClass.getMethod("errorKey");

            Class<? extends Event> eventClass = (Class<? extends Event>) Class.forName(
                    "vn.soramc.soracoin.api.event.SoraCoinDepositEvent", true, cl
            );
            this.evPlayerUuid = eventClass.getMethod("getPlayerUuid");
            this.evPlayerName = eventClass.getMethod("getPlayerName");
            this.evCoinsAdded = eventClass.getMethod("getCoinsAdded");
            this.evInstantCoins = eventClass.getMethod("getInstantCoins");
            this.evPriceVnd = eventClass.getMethod("getPriceVnd");
            this.evPackageName = eventClass.getMethod("getPackageName");
            this.evActor = eventClass.getMethod("getActor");
            this.evSource = eventClass.getMethod("getSource");
            this.evCountsAsDeposit = eventClass.getMethod("isCountsAsDeposit");
            this.evSilent = eventClass.getMethod("isSilent");
            this.evSetHandled = eventClass.getMethod("setHandledByExternalBroadcast", boolean.class);

            this.apiInstance = api;
            this.giveByNameMethod = giveByName;
            this.resultSuccessMethod = resSuccess;
            this.resultNewBalanceMethod = resNewBalance;
            this.resultErrorKeyMethod = resErrorKey;

            Bukkit.getPluginManager().registerEvent(
                    eventClass,
                    this,
                    EventPriority.NORMAL,
                    (listener, event) -> onSoraCoinDeposit(event),
                    plugin,
                    true
            );

            this.connected = true;
            return true;
        } catch (ClassNotFoundException | NoSuchMethodException ex) {
            plugin.getLogger().warning("Phát hiện SoraCoin phiên bản cũ chưa có SoraCoinDepositEvent/giveByName — dùng chế độ fallback: " + ex.getMessage());
            this.connected = false;
            return false;
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.WARNING, "Không thể móc nối trực tiếp SoraCoin API — dùng chế độ fallback", ex);
            this.connected = false;
            return false;
        }
    }

    public boolean isConnected() {
        return connected && Bukkit.getPluginManager().isPluginEnabled("SoraCoin");
    }

    private void onSoraCoinDeposit(Event event) {
        if (!plugin.getConfig().getBoolean("soracoin-hook.enabled", true)) {
            return;
        }
        try {
            boolean countsAsDeposit = (Boolean) evCountsAsDeposit.invoke(event);
            boolean silent = (Boolean) evSilent.invoke(event);
            long coinsAdded = (Long) evCoinsAdded.invoke(event);
            if (!countsAsDeposit || silent || coinsAdded <= 0L) {
                return;
            }
            long minCoins = Math.max(1L, plugin.getConfig().getLong("soracoin-hook.min-coins-to-trigger", 1L));
            if (coinsAdded < minCoins) {
                return;
            }

            UUID playerUuid = (UUID) evPlayerUuid.invoke(event);
            String playerName = (String) evPlayerName.invoke(event);
            long instantCoins = (Long) evInstantCoins.invoke(event);
            long priceVnd = (Long) evPriceVnd.invoke(event);
            String packageName = (String) evPackageName.invoke(event);
            String actor = (String) evActor.invoke(event);
            String source = (String) evSource.invoke(event);

            // Tell SoraCoin that SoraNap has taken over the server-wide broadcast (prevents double broadcast)
            evSetHandled.invoke(event, true);

            if (plugin.getNapCommand() != null) {
                plugin.getNapCommand().triggerFromSoraCoinEvent(
                        playerUuid,
                        playerName,
                        coinsAdded,
                        instantCoins,
                        priceVnd,
                        packageName,
                        actor,
                        source
                );
            }
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.SEVERE, "Lỗi xử lý sự kiện SoraCoinDepositEvent", ex);
        }
    }

    /**
     * Credits Sora Coin directly via SoraCoinAPI.giveByName(...) and resolves to a typed GiveOutcome.
     * Must be invoked on the Bukkit main thread.
     */
    @SuppressWarnings("unchecked")
    public CompletableFuture<GiveOutcome> giveByName(
            String playerName,
            long amount,
            String actor,
            String reason
    ) {
        if (!isConnected() || apiInstance == null || giveByNameMethod == null) {
            return CompletableFuture.completedFuture(new GiveOutcome(false, 0L, "soracoin-not-connected"));
        }
        try {
            CompletableFuture<Object> rawFuture = (CompletableFuture<Object>) giveByNameMethod.invoke(
                    apiInstance, playerName, amount, true, actor, reason
            );
            return rawFuture.thenApply(res -> {
                if (res == null) {
                    return new GiveOutcome(false, 0L, "database-error");
                }
                try {
                    boolean ok = (Boolean) resultSuccessMethod.invoke(res);
                    long bal = (Long) resultNewBalanceMethod.invoke(res);
                    String err = (String) resultErrorKeyMethod.invoke(res);
                    return new GiveOutcome(ok, bal, err);
                } catch (Throwable ex) {
                    plugin.getLogger().log(Level.SEVERE, "Lỗi đọc kết quả từ SoraCoinAPI", ex);
                    return new GiveOutcome(false, 0L, "database-error");
                }
            }).exceptionally(ex -> {
                plugin.getLogger().log(Level.SEVERE, "Lỗi gọi SoraCoinAPI.giveByName cho " + playerName, ex);
                return new GiveOutcome(false, 0L, "database-error");
            });
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.SEVERE, "Không thể gọi SoraCoinAPI.giveByName", ex);
            return CompletableFuture.completedFuture(new GiveOutcome(false, 0L, "database-error"));
        }
    }
}
