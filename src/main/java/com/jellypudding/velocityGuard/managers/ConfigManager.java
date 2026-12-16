package com.jellypudding.velocityGuard.managers;

import com.jellypudding.velocityGuard.VelocityGuard;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.logging.Level;

public class ConfigManager {

    private static final double TICKS_PER_SECOND = 20.0;

    private static final String OLD_LAYOUT_SECTION = "checks";
    private static final String OLD_LAYOUT_FILE    = "config-old.yml";

    // Speeds are read in blocks per second and held in blocks per tick.
    private final double maxOnFoot;
    private final double maxFlying;
    private final double maxClimbing;
    private final double maxGliding;
    private final double maxRiding;
    private final double maxRidingOnIce;

    private final boolean timerCheckEnabled;
    private final boolean dropExtraMoves;
    private final boolean debugMode;

    public ConfigManager(VelocityGuard plugin) {
        plugin.saveDefaultConfig();
        replaceOldLayout(plugin);
        FileConfiguration config = plugin.getConfig();

        maxOnFoot      = perTick(config, "max-speed.on-foot",       12.0);
        maxFlying      = perTick(config, "max-speed.flying",        22.0);
        maxClimbing    = perTick(config, "max-speed.climbing",      15.0);
        maxGliding     = perTick(config, "max-speed.gliding",       105.0);
        maxRiding      = perTick(config, "max-speed.riding",        40.0);
        maxRidingOnIce = perTick(config, "max-speed.riding-on-ice", 80.0);

        timerCheckEnabled = config.getBoolean("timer-check", true);
        dropExtraMoves    = config.getBoolean("drop-extra-moves", true);
        debugMode         = config.getBoolean("debug", false);
    }

    private static double perTick(FileConfiguration config, String path, double blocksPerSecond) {
        return Math.max(0.0, config.getDouble(path, blocksPerSecond)) / TICKS_PER_SECOND;
    }

    // Versions before 3.9 had a much longer file with other names in it. It is kept beside the new one.
    private static void replaceOldLayout(VelocityGuard plugin) {
        if (!plugin.getConfig().isConfigurationSection(OLD_LAYOUT_SECTION)) return;

        File current = new File(plugin.getDataFolder(), "config.yml");
        File old     = new File(plugin.getDataFolder(), OLD_LAYOUT_FILE);
        try {
            Files.move(current.toPath(), old.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not set the old config.yml aside. Defaults are in use.", e);
            return;
        }
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
        plugin.getLogger().warning("config.yml has a new and much shorter layout. Your old file is now "
                + OLD_LAYOUT_FILE + " and the new one holds the defaults.");
    }

    public double getMaxOnFoot()          { return maxOnFoot; }
    public double getMaxFlying()          { return maxFlying; }
    public double getMaxClimbing()        { return maxClimbing; }
    public double getMaxGliding()         { return maxGliding; }
    public double getMaxRiding()          { return maxRiding; }
    public double getMaxRidingOnIce()     { return maxRidingOnIce; }
    public boolean isTimerCheckEnabled()  { return timerCheckEnabled; }
    public boolean dropsExtraMoves()      { return dropExtraMoves; }
    public boolean isDebugModeEnabled()   { return debugMode; }
}
