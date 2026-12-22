package vn.soramc.soranap;

import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import vn.soramc.soranap.command.NapCommand;
import vn.soramc.soranap.command.NapThongBaoCommand;
import vn.soramc.soranap.hook.SoraNapExpansion;
import vn.soramc.soranap.listener.PlayerBuffListener;
import vn.soramc.soranap.manager.AnnounceManager;
import vn.soramc.soranap.manager.BuffManager;
import vn.soramc.soranap.manager.LuckyMoneyManager;
import vn.soramc.soranap.manager.PromoManager;
import vn.soramc.soranap.util.DonateLogger;

public final class SoraNapPlugin extends JavaPlugin {

    private BuffManager buffManager;
    private PromoManager promoManager;
    private AnnounceManager announceManager;
    private LuckyMoneyManager luckyMoneyManager;
    private DonateLogger donateLogger;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        this.buffManager = new BuffManager(this);
        this.promoManager = new PromoManager(this);
        this.announceManager = new AnnounceManager(this);
        this.luckyMoneyManager = new LuckyMoneyManager(this);
        this.donateLogger = new DonateLogger(this);

        NapCommand napCommand = new NapCommand(this);
        PluginCommand napCmd = getCommand("nap");
        if (napCmd != null) {
            napCmd.setExecutor(napCommand);
            napCmd.setTabCompleter(napCommand);
        }

        NapThongBaoCommand tbCommand = new NapThongBaoCommand(this);
        PluginCommand tbCmd = getCommand("napthongbao");
        if (tbCmd != null) {
            tbCmd.setExecutor(tbCommand);
            tbCmd.setTabCompleter(tbCommand);
        }

        Bukkit.getPluginManager().registerEvents(new PlayerBuffListener(this), this);

        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new SoraNapExpansion(this).register();
            getLogger().info("Đã kết nối PlaceholderAPI (%soranap_*%).");
        }

        getLogger().info("SoraNap v" + getPluginMeta().getVersion() + " đã khởi động thành công!");
    }

    @Override
    public void onDisable() {
        if (buffManager != null) {
            buffManager.shutdown();
        }
        if (promoManager != null) {
            promoManager.shutdown();
        }
        if (announceManager != null) {
            announceManager.shutdown();
        }
        getLogger().info("SoraNap đã tắt an toàn.");
    }

    public void reloadPluginConfig() {
        reloadConfig();
        if (buffManager != null) {
            buffManager.reload();
        }
        if (promoManager != null) {
            promoManager.reloadConfigSettings();
        }
        if (announceManager != null) {
            announceManager.reloadConfigSettings();
        }
    }

    public BuffManager getBuffManager() {
        return buffManager;
    }

    public PromoManager getPromoManager() {
        return promoManager;
    }

    public AnnounceManager getAnnounceManager() {
        return announceManager;
    }

    public LuckyMoneyManager getLuckyMoneyManager() {
        return luckyMoneyManager;
    }

    public DonateLogger getDonateLogger() {
        return donateLogger;
    }
}
