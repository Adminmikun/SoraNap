package vn.soramc.soranap.listener;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.manager.AnnounceManager;
import vn.soramc.soranap.manager.BuffManager;
import vn.soramc.soranap.manager.PromoManager;

public final class PlayerBuffListener implements Listener {

    private final SoraNapPlugin plugin;

    public PlayerBuffListener(SoraNapPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();

        BuffManager buffManager = plugin.getBuffManager();
        if (buffManager.isActive() && buffManager.isReapplyOnJoin()) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline()) {
                    buffManager.applyActiveBuffs(player);
                }
            }, 5L);
        }

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                plugin.getLuckyMoneyManager().deliverPendingExpIfAny(player);
            }
        }, 20L);

        AnnounceManager announceManager = plugin.getAnnounceManager();
        PromoManager promoManager = plugin.getPromoManager();
        if (announceManager.isActive() || promoManager.isActive()) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!player.isOnline()) {
                    return;
                }
                if (announceManager.isActive()) {
                    announceManager.handlePlayerJoin(player);
                }
                if (promoManager.isActive()) {
                    promoManager.handlePlayerJoin(player);
                }
            }, 60L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        BuffManager buffManager = plugin.getBuffManager();
        if (!buffManager.isActive() || !buffManager.isReapplyOnRespawn()) {
            return;
        }
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                buffManager.applyActiveBuffs(player);
            }
        }, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        BuffManager buffManager = plugin.getBuffManager();
        if (!buffManager.isActive()) {
            return;
        }
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                buffManager.handleWorldChange(player);
            }
        }, 1L);
    }
}
