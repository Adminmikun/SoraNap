package vn.soramc.soranap;

import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import vn.soramc.soranap.command.NapCommand;
import vn.soramc.soranap.command.NapThongBaoCommand;
import vn.soramc.soranap.hook.SoraCoinBridge;
import vn.soramc.soranap.hook.SoraNapExpansion;
import vn.soramc.soranap.listener.CoinWatchListener;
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
    private NapCommand napCommand;
    private CoinWatchListener coinWatchListener;
    private SoraCoinBridge soraCoinBridge;
    private SoraNapExpansion placeholderExpansion;
    private ExecutorService ioExecutor;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        this.ioExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "SoraNap-IO");
            t.setDaemon(true);
            return t;
        });

        this.buffManager = new BuffManager(this);
        this.promoManager = new PromoManager(this);
        this.announceManager = new AnnounceManager(this);
        this.luckyMoneyManager = new LuckyMoneyManager(this);
        this.donateLogger = new DonateLogger(this);

        this.napCommand = new NapCommand(this);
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

        this.soraCoinBridge = new SoraCoinBridge(this);
        boolean hookedDirect = soraCoinBridge.tryHook();

        this.coinWatchListener = new CoinWatchListener(this);
        Bukkit.getPluginManager().registerEvents(new PlayerBuffListener(this), this);
        Bukkit.getPluginManager().registerEvents(coinWatchListener, this);

        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            this.placeholderExpansion = new SoraNapExpansion(this);
            this.placeholderExpansion.register();
            getLogger().info("Đã kết nối PlaceholderAPI (%soranap_*%).");
        }

        if (hookedDirect) {
            getLogger().info("Đã liên kết trực tiếp SoraCoin (SoraCoinDepositEvent + SoraCoinAPI) — đồng bộ chuẩn xác sau khi commit SQLite.");
        } else if (Bukkit.getPluginManager().isPluginEnabled("SoraCoin")) {
            getLogger().info("Đã phát hiện SoraCoin (chế độ fallback CoinWatchListener).");
        }

        getLogger().info("SoraNap v" + getPluginMeta().getVersion() + " đã khởi động thành công!");
    }

    @Override
    public void onDisable() {
        if (placeholderExpansion != null) {
            placeholderExpansion.unregister();
            placeholderExpansion = null;
        }
        if (buffManager != null) {
            buffManager.shutdown();
        }
        if (promoManager != null) {
            promoManager.shutdown();
        }
        if (announceManager != null) {
            announceManager.shutdown();
        }
        if (ioExecutor != null) {
            ioExecutor.shutdown();
            try {
                if (!ioExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                    ioExecutor.shutdownNow();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                ioExecutor.shutdownNow();
            }
            ioExecutor = null;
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
        if (soraCoinBridge != null) {
            soraCoinBridge.tryHook();
        }
    }

    public void submitIo(Runnable task) {
        ExecutorService exec = this.ioExecutor;
        if (exec != null && !exec.isShutdown() && isEnabled()) {
            try {
                exec.execute(task);
                return;
            } catch (RejectedExecutionException ignored) {
                // Fall through to synchronous write during shutdown
            }
        }
        task.run();
    }

    public static void saveYamlAtomic(File target, YamlConfiguration yaml) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        File tmp = new File(parent, target.getName() + ".tmp");
        yaml.save(tmp);
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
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

    public NapCommand getNapCommand() {
        return napCommand;
    }

    public CoinWatchListener getCoinWatchListener() {
        return coinWatchListener;
    }

    public SoraCoinBridge getSoraCoinBridge() {
        return soraCoinBridge;
    }
}
