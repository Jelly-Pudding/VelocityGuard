package com.jellypudding.velocityGuard.listeners;

import com.jellypudding.velocityGuard.VelocityGuard;
import com.jellypudding.velocityGuard.utils.MovementUtils;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.scheduler.BukkitRunnable;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundAddEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.world.phys.Vec3;

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Listens for movement packets using Netty packet interception.
public class PacketListener implements Listener {

    private final VelocityGuard plugin;
    private final Map<UUID, Channel> playerChannels = new ConcurrentHashMap<>();
    private static final String HANDLER_NAME = "velocity_guard_handler";

    // Counters for diagnostics
    private final AtomicInteger successfulPackets = new AtomicInteger(0);
    private final AtomicInteger failedPackets = new AtomicInteger(0);
    private final AtomicInteger vehiclePackets = new AtomicInteger(0);

    private final ExecutorService asyncExecutor;

    public PacketListener(VelocityGuard plugin) {
        this.plugin = plugin;
        this.asyncExecutor = Executors.newFixedThreadPool(2, r -> {
            Thread thread = new Thread(r, "VelocityGuard-Worker");
            thread.setDaemon(true);
            return thread;
        });
        plugin.getLogger().info("Initialising packet listener");
    }

    public void inject() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);

        final Player[] onlinePlayers = plugin.getServer().getOnlinePlayers().toArray(new Player[0]);

        new BukkitRunnable() {
            int index = 0;
            final int BATCH_SIZE = 10;

            @Override
            public void run() {
                int processed = 0;
                while (index < onlinePlayers.length && processed < BATCH_SIZE) {
                    Player player = onlinePlayers[index++];
                    if (injectPlayer(player)) {
                        processed++;
                    }
                }

                if (index >= onlinePlayers.length) {
                    plugin.getLogger().info("Packet listeners registered for " + index + " players");
                    this.cancel();
                }
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        final Player player = event.getPlayer();

        asyncExecutor.execute(() -> {
            injectPlayer(player);

            new BukkitRunnable() {
                @Override
                public void run() {
                    plugin.getMovementChecker().registerPlayer(player);
                }
            }.runTask(plugin);

            if (plugin.isDebugEnabled()) {
                plugin.getLogger().info("VelocityGuard now tracking " + player.getName());
            }
        });
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        final Player player = event.getPlayer();
        final UUID playerId = player.getUniqueId();

        asyncExecutor.execute(() -> {
            uninjectPlayer(player);

            new BukkitRunnable() {
                @Override
                public void run() {
                    plugin.getMovementChecker().unregisterPlayer(playerId);
                }
            }.runTask(plugin);
        });
    }

    public boolean injectPlayer(Player player) {
        try {
            if (!(player instanceof CraftPlayer)) {
                plugin.getLogger().warning("Player " + player.getName() + " is not a CraftPlayer, cannot inject");
                return false;
            }

            CraftPlayer craftPlayer = (CraftPlayer) player;
            Channel channel = getChannel(craftPlayer);

            if (channel == null) {
                plugin.getLogger().warning("Could not get channel for player " + player.getName());
                return false;
            }

            playerChannels.put(player.getUniqueId(), channel);

            if (channel.pipeline().get(HANDLER_NAME) != null) {
                return true;
            }

            channel.pipeline().addBefore("packet_handler", HANDLER_NAME, new ChannelDuplexHandler() {
                // Set by a position that went on to the server and cleared when the client ends its tick.
                private boolean positionThisTick;

                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                    boolean position = msg instanceof ServerboundMovePlayerPacket move && move.hasPosition();
                    // The server kicks for a second position in one tick.
                    if (position && positionThisTick && plugin.getConfigManager().dropsExtraMoves()) {
                        if (plugin.isDebugEnabled()) {
                            plugin.getLogger().info("[VG-Extra] " + player.getName()
                                    + " sent a second position in one tick - left out");
                        }
                        return;
                    }

                    try {
                        if (msg instanceof ServerboundPongPacket pong) {
                            if (plugin.getMovementChecker().handlePong(
                                    player.getUniqueId(), pong.getId(), System.nanoTime())) {
                                return;
                            }
                        }
                        // Handle regular player movement.
                        else if (msg instanceof ServerboundMovePlayerPacket movePacket) {
                            // Only process if position has changed.
                            if (movePacket.hasPosition()) {
                                double x = movePacket.getX(0);
                                double y = movePacket.getY(0);
                                double z = movePacket.getZ(0);

                                if (!MovementUtils.isWithinWorldLimits(x, y, z)) {
                                    plugin.getMovementChecker().rejectMovement(player);
                                    return;
                                }

                                Location from = player.getLocation();
                                Location to = new Location(player.getWorld(), x, y, z);

                                if (from.distanceSquared(to) > 0.001) {
                                    successfulPackets.incrementAndGet();

                                    boolean allowed = plugin.getMovementChecker().processMovement(player, from, to, false, movePacket.isOnGround());

                                    if (!allowed) {
                                        return;
                                    }
                                }
                            }
                        }
                        else if (msg instanceof ServerboundPlayerActionPacket action
                                && action.getAction() == ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM) {
                            plugin.getMovementChecker().recordRiptideRelease(player);
                        }
                        // The answer to a teleport says where the client is and vanilla moves the player
                        // there unchecked. Only a move packet may move a player.
                        else if (msg instanceof ServerboundAcceptTeleportationPacket accept) {
                            Location held = player.getLocation();
                            msg = new ServerboundAcceptTeleportationPacket(accept.id(),
                                    held.getX(), held.getY(), held.getZ(), accept.yRot(), accept.xRot());
                        }
                        else if (msg instanceof ServerboundMoveVehiclePacket vehiclePacket) {
                            Entity vehicle = player.getVehicle();
                            if (vehicle != null) {
                                vehiclePackets.incrementAndGet();

                                double packetX = vehiclePacket.movingTo().position().x;
                                double packetY = vehiclePacket.movingTo().position().y;
                                double packetZ = vehiclePacket.movingTo().position().z;

                                if (!MovementUtils.isWithinWorldLimits(packetX, packetY, packetZ)) {
                                    plugin.getMovementChecker().rejectMovement(player);
                                    return;
                                }

                                Location vehicleLocation = vehicle.getLocation();

                                double dx = packetX - vehicleLocation.getX();
                                double dy = packetY - vehicleLocation.getY();
                                double dz = packetZ - vehicleLocation.getZ();

                                if (dx*dx + dy*dy + dz*dz > 0.001) {
                                    Location playerFrom = player.getLocation();
                                    Location playerTo = playerFrom.clone().add(dx, dy, dz);

                                    boolean allowed = plugin.getMovementChecker().processMovement(player, playerFrom, playerTo, true, false);

                                    if (!allowed) {
                                        return;
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {
                        failedPackets.incrementAndGet();
                        if (plugin.isDebugEnabled()) {
                            asyncExecutor.execute(() -> {
                                plugin.getLogger().warning("Error processing packet: " + e.getMessage());
                            });
                        }
                    }

                    if (position) {
                        positionThisTick = true;
                    } else if (msg instanceof ServerboundClientTickEndPacket) {
                        positionThisTick = false;
                    }

                    // Pass the packet along if it wasn't cancelled...
                    super.channelRead(ctx, msg);
                }

                @Override
                public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                    // Knockback and Lunge and plugin velocity replace what the client had. Explosions add to it.
                    if (msg instanceof ClientboundSetEntityMotionPacket motion) {
                        if (motion.id() == player.getEntityId()) {
                            recordServerVelocity(motion.movement(), false);
                        }
                    } else if (msg instanceof ClientboundAddEntityMotionPacket motion) {
                        Entity vehicle = player.getVehicle();
                        if (motion.id() == player.getEntityId()
                                || (vehicle != null && motion.id() == vehicle.getEntityId())) {
                            recordServerVelocity(motion.impulse(), true);
                        }
                    }
                    super.write(ctx, msg, promise);
                }

                private void recordServerVelocity(Vec3 velocity, boolean additive) {
                    plugin.getMovementChecker().recordServerVelocity(
                            player, velocity.x, velocity.y, velocity.z, additive);
                }
            });

            if (plugin.isDebugEnabled()) {
                asyncExecutor.execute(() -> {
                    plugin.getLogger().info("Successfully injected packet handler for " + player.getName());
                });
            }
            return true;

        } catch (Exception e) {
            final String errorMsg = e.getMessage();
            asyncExecutor.execute(() -> {
                plugin.getLogger().severe("Error injecting player " + player.getName() + ": " + errorMsg);
                if (plugin.isDebugEnabled()) {
                    e.printStackTrace();
                }
            });
            return false;
        }
    }

    private Channel getChannel(CraftPlayer player) {
        try {
            ServerPlayer handle = player.getHandle();
            ServerGamePacketListenerImpl connection = handle.connection;
            Connection networkManager = connection.connection;
            return networkManager.channel;
        } catch (Exception e) {
            final String errorMsg = e.getMessage();
            asyncExecutor.execute(() -> {
                plugin.getLogger().severe("Error getting channel for player " + player.getName() + ": " + errorMsg);
            });
            return null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        plugin.getMovementChecker().resetPlayerState(
                event.getPlayer(), event.getRespawnLocation());
    }

    public void uninject() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            uninjectPlayer(player);
        }

        asyncExecutor.shutdown();

        plugin.getLogger().info("All packet listeners have been removed");
    }

    public void uninjectPlayer(Player player) {
        if (player == null) return;
        UUID playerId = player.getUniqueId();

        Channel channel = playerChannels.remove(playerId);
        if (channel != null && channel.pipeline().get(HANDLER_NAME) != null) {
            channel.pipeline().remove(HANDLER_NAME);
            if (plugin.isDebugEnabled()) {
                asyncExecutor.execute(() -> {
                    plugin.getLogger().info("Removed packet handler from " + player.getName());
                });
            }
        }
    }
}
