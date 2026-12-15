package com.jellypudding.velocityGuard.rig;

import com.jellypudding.velocityGuard.VelocityGuard;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

// The server's side of a case. Everything here runs on the server thread and is what an owner
// or another plugin could do to a player. It is also where a case asks what the server holds.
final class Stage {

    private static final int ANSWER_SECONDS = 20;
    private static final int EFFECT_TICKS = 20 * 600;
    // Facing east. Every lane runs along the x axis.
    static final float EAST = -90;

    private final Plugin plugin;
    private final Player player;
    private final Location home;

    Stage(Plugin plugin, String name, int lane) {
        this.plugin = plugin;
        this.player = ask(() -> Bukkit.getPlayerExact(name));
        if (player == null) {
            throw new RigFailure("The server holds no player called " + name);
        }
        this.home = ask(() -> {
            World world = player.getWorld();
            int z = lane * 100;
            return new Location(world, 0.5, world.getHighestBlockYAt(0, z) + 1, z + 0.5, EAST, 0);
        });
    }

    Location home() {
        return home.clone();
    }

    double floor() {
        return home.getY();
    }

    void place(Location at) {
        tell(() -> {
            player.setFallDistance(0);
            player.teleport(at);
        });
    }

    // Where the server holds the boat the player rides or the player itself once it is off.
    Location where() {
        return ask(() -> player.getVehicle() != null ? player.getVehicle().getLocation() : player.getLocation());
    }

    boolean riding() {
        return ask(player::isInsideVehicle);
    }

    // Lays blue ice along the lane for a boat to run on.
    void layIce(int length) {
        tell(() -> {
            World world = player.getWorld();
            for (int x = -2; x < length; x++) {
                for (int z = -1; z <= 1; z++) {
                    world.getBlockAt(home.getBlockX() + x, home.getBlockY() - 1, home.getBlockZ() + z)
                        .setType(Material.BLUE_ICE);
                }
            }
        });
    }

    // Raises the start of the lane by one block and leaves a drop where it ends.
    void layLedge(int length) {
        tell(() -> {
            World world = player.getWorld();
            for (int x = -2; x < length; x++) {
                for (int z = -1; z <= 1; z++) {
                    world.getBlockAt(home.getBlockX() + x, home.getBlockY(), home.getBlockZ() + z)
                        .setType(x < 2 ? Material.AIR : Material.STONE);
                }
            }
        });
    }

    // Bars the lane off from side to side.
    void layBars(int at) {
        tell(() -> {
            World world = player.getWorld();
            for (int y = 0; y < 3; y++) {
                for (int z = -4; z <= 4; z++) {
                    world.getBlockAt(home.getBlockX() + at, home.getBlockY() + y, home.getBlockZ() + z)
                        .setType(Material.IRON_BARS);
                }
            }
        });
    }

    // Seats the player at the helm of a boat where its lane starts and says where the boat is.
    Location board() {
        return ask(() -> {
            Entity boat = player.getWorld().spawnEntity(home, EntityType.OAK_BOAT);
            boat.addPassenger(player);
            return boat.getLocation();
        });
    }

    boolean gliding() {
        return ask(player::isGliding);
    }

    double health() {
        return ask(player::getHealth);
    }

    void gameMode(GameMode mode) {
        tell(() -> player.setGameMode(mode));
    }

    void sprint(boolean sprinting) {
        tell(() -> player.setSprinting(sprinting));
    }

    void effect(PotionEffectType type, int amplifier) {
        tell(() -> player.addPotionEffect(new PotionEffect(type, EFFECT_TICKS, amplifier)));
    }

    // What a hit or another plugin does. The server sends the client its new speed.
    void push(Vector velocity) {
        tell(() -> player.setVelocity(velocity));
    }

    void hold(Material item, String enchantment, int level) {
        tell(() -> {
            ItemStack stack = new ItemStack(item);
            Enchantment found = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)
                .get(NamespacedKey.minecraft(enchantment));
            if (found == null) {
                throw new RigFailure("The server knows no enchantment called " + enchantment);
            }
            stack.addUnsafeEnchantment(found, level);
            player.getInventory().setItemInMainHand(stack);
        });
    }

    void wearElytra() {
        tell(() -> player.getInventory().setChestplate(new ItemStack(Material.ELYTRA)));
    }

    // The no fly zone another plugin can put a player under.
    void enforceFlight(boolean enforce) {
        tell(() -> {
            VelocityGuard guard = (VelocityGuard) Bukkit.getPluginManager().getPlugin("VelocityGuard");
            if (enforce) {
                guard.getAPI().enableFlightEnforcement(player);
            } else {
                guard.getAPI().disableFlightEnforcement(player);
            }
        });
    }

    // Some packets want the entity they are about.
    ServerPlayer handle() {
        return ((CraftPlayer) player).getHandle();
    }

    private void tell(Runnable work) {
        ask(() -> {
            work.run();
            return null;
        });
    }

    private <T> T ask(Callable<T> question) {
        try {
            return Bukkit.getScheduler().callSyncMethod(plugin, question).get(ANSWER_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RigFailure("The rig was stopped whilst it asked the server something", e);
        } catch (ExecutionException e) {
            throw new RigFailure("The server could not do what the case asked. " + e.getCause(), e.getCause());
        } catch (TimeoutException e) {
            throw new RigFailure("The server gave no answer in " + ANSWER_SECONDS + " seconds", e);
        }
    }
}
