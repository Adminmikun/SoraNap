package vn.soramc.soranap.hook;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vn.soramc.soranap.SoraNapPlugin;
import vn.soramc.soranap.manager.BuffManager;
import vn.soramc.soranap.manager.PromoManager;
import vn.soramc.soranap.util.TextUtil;

import java.util.Locale;

public final class SoraNapExpansion extends PlaceholderExpansion {

    private final SoraNapPlugin plugin;

    public SoraNapExpansion(SoraNapPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "soranap";
    }

    @Override
    public @NotNull String getAuthor() {
        return "SoraMC";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        BuffManager bm = plugin.getBuffManager();
        PromoManager pm = plugin.getPromoManager();
        return switch (params.toLowerCase(Locale.ROOT)) {
            case "active" -> bm.isActive() ? "true" : "false";
            case "time_left" -> bm.isActive() ? TextUtil.formatDuration(bm.getRemainingSeconds()) : "00:00";
            case "seconds_left" -> String.valueOf(bm.getRemainingSeconds());
            case "last_donor" -> bm.getLastDonor().isEmpty() ? "Chưa có" : bm.getLastDonor();
            case "effects" -> bm.getActiveEffectsSummary();
            case "promo_active" -> pm.isActive() ? "true" : "false";
            case "promo_label" -> pm.isActive() ? pm.getLabel() : "Không có";
            case "promo_multiplier" -> String.format(Locale.US, "%.2f", pm.getEffectiveMultiplier()).replaceAll("\\.?0+$", "");
            case "promo_time_left" -> pm.getFormattedTimeLeft();
            default -> null;
        };
    }
}
