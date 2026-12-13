package com.jellypudding.velocityGuard.processors;

import com.jellypudding.velocityGuard.VelocityGuard;
import com.jellypudding.velocityGuard.managers.ConfigManager;
import com.jellypudding.velocityGuard.utils.MovementUtils;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class MovementChecker {

    private final VelocityGuard plugin;

    private final Map<UUID, PlayerMovementState> playerStates = new ConcurrentHashMap<>();

    private record FlightEnforcementConfig(
            boolean groundOnViolation,
            int     airTickThreshold,
            boolean groundWhenStationary) {}

    private final Map<UUID, FlightEnforcementConfig> flightEnforcedPlayers = new ConcurrentHashMap<>();

    private static final double SETBACK_RESYNC_TOLERANCE   = 0.5;
    private static final double SETBACK_RESYNC_TOLERANCE_Y = 0.5;

    private static final long SETBACK_RETELEPORT_MS = 500L;

    // A setback always costs this long. A client that confirms at once would otherwise
    // get one free move per setback and could outrun the limit that way.
    private static final long SETBACK_HOLD_MS = 150L;

    private static final long SERVER_VELOCITY_WINDOW_MS = 3_000L;

    private static final int MAX_CATCHUP_TICKS = 4;

    // Vanilla refuses anything longer. Checked before a block is looked up.
    private static final double MAX_PACKET_DISTANCE_SQ = 20.0 * 20.0;

    // How far a client may be from the server position and still be taken at its word after a teleport.
    private static final double MAX_RESYNC_DISTANCE_SQ = 10.0 * 10.0;

    public MovementChecker(VelocityGuard plugin) {
        this.plugin = plugin;
        startStationaryGroundCheck();
    }

    public boolean processMovement(Player player, Location from, Location to,
                                   boolean isVehicle, boolean clientOnGround) {
        if (player == null || from == null || to == null || player.isDead()) return true;

        final UUID id  = player.getUniqueId();
        final long now = System.currentTimeMillis();
        final ConfigManager cfg = plugin.getConfigManager();

        PlayerMovementState state = playerStates.computeIfAbsent(
                id, k -> new PlayerMovementState(from, now));

        if (state.awaitingSetback) {
            Location target = state.setbackTarget;
            boolean confirmed = target != null && now >= state.setbackHoldUntilMs
                    && (isAtSetbackTarget(to, target) || state.transactionAcknowledged(state.setbackAnchorTxnId));
            if (!confirmed) {
                if (now - state.lastSetbackMs > SETBACK_RETELEPORT_MS) {
                    state.lastSetbackMs = now;
                    teleportToServerPosition(player, state);
                }
                if (plugin.isDebugEnabled()) {
                    plugin.getLogger().info(String.format(
                            "[VG-Setback] %s PINNED: client at (%.1f,%.1f,%.1f) - denying",
                            player.getName(), to.getX(), to.getY(), to.getZ()));
                }
                return false;
            }
            // This packet is judged from the target like any other. Waving it through would hand out a free move per setback.
            state.reset(target, now);
            state.wasOnGround = clientOnGround;
        }

        if (state.awaitingTeleport) {
            if (state.transactionAcknowledged(state.teleportAnchorTxnId)
                    || (state.settleUntilMs > 0 && now >= state.settleUntilMs)) {
                state.awaitingTeleport = false;
                state.settleUntilMs    = 0;
            }
            return resync(state, from, to, now, clientOnGround);
        }

        if (now < state.blockedUntilMs) return false;
        if (state.blockedUntilMs > 0) {
            state.blockedUntilMs = 0;
            return resync(state, from, to, now, clientOnGround);
        }

        GameMode gm = player.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) {
            state.wasInCreative = true;
            state.anchor(isNearServerPosition(from, to) ? to : from, now, true);
            state.airTicks = 0;
            return true;
        }

        if (state.wasInCreative) {
            state.wasInCreative = false;
            state.reset(isNearServerPosition(from, to) ? to : from, now);
            return true;
        }

        double dx = to.getX() - state.lastPosition.getX();
        double dz = to.getZ() - state.lastPosition.getZ();
        double dy = to.getY() - state.lastPosition.getY();
        if (dx * dx + dy * dy + dz * dz > MAX_PACKET_DISTANCE_SQ) {
            return setback(player, state, "Move too long for one packet");
        }

        boolean currentlyGliding = player.isGliding();
        if (!currentlyGliding && state.wasGliding) {
            state.elytraLandingMs = now;
        }
        state.wasGliding = currentlyGliding;

        double packetDistance = Math.sqrt(dx * dx + dz * dz);
        boolean nowOnGround = isVehicle ? PhysicsEngine.isNearGroundAt(to) : clientOnGround;

        int expectedTicks = 1;

        int budgetTicks = (int) Math.max(1L,
                Math.min(MAX_CATCHUP_TICKS, Math.round((now - state.lastPacketMs) / 50.0)));

        if (!isVehicle && MovementUtils.isNearSlime(player)) {
            state.lastSlimeContactMs = now;
        }

        if (cfg.isTimerCheckEnabled()) {
            boolean tooFast = TimerCheck.onMovement(state, cfg.getTimerDriftNanos());
            if (tooFast) {
                state.timerViolations += 1.0;
                if (plugin.isDebugEnabled()) {
                    plugin.getLogger().info(String.format(
                            "[VG-Timer] %s  timerViolations=%.1f  ping=%dms",
                            player.getName(), state.timerViolations,
                            state.transactionPingNanos / 1_000_000L));
                }
                if (state.timerViolations >= cfg.getTimerMaxViolations()) {
                    return setback(player, state, "Timer / speed cheat detected");
                }
            } else {
                state.timerViolations = Math.max(0.0, state.timerViolations - 0.25);
            }
        }

        boolean speedViolation = false;
        boolean exceededThisPacket = false;

        boolean serverSideAirborne = !PhysicsEngine.isNearGroundAt(to);

        // Players under flight enforcement get no flight allowance at all.
        FlightEnforcementConfig flightCfg = flightEnforcedPlayers.get(id);
        boolean flightTolerated = flightCfg == null && !isVehicle;
        double flightMaxH = flightTolerated ? cfg.getFlightMaxHorizontal() * budgetTicks : 0.0;
        double flightMaxV = flightTolerated ? cfg.getFlightMaxVertical() * budgetTicks : 0.0;

        if (!checkSpecialSpeedExemption(player, state, now, cfg)) {
            double maxAllowed = computeMaxAllowedDisplacementVehicle(
                    player, state, budgetTicks, cfg, isVehicle, to, nowOnGround);
            if (serverSideAirborne) maxAllowed = Math.max(maxAllowed, flightMaxH);

            if (packetDistance > 0.001 && packetDistance > maxAllowed) {
                double excess = packetDistance - maxAllowed;
                state.violationBuffer += excess;
                exceededThisPacket = true;

                if (plugin.isDebugEnabled()) {
                    plugin.getLogger().info(String.format(
                            "[VG] %s  actual=%.3f  max=%.3f  budget=%d  trackedSpeed=%.3f  buf=%.3f%s",
                            player.getName(), packetDistance, maxAllowed, budgetTicks,
                            state.trackedSpeed, state.violationBuffer,
                            isVehicle ? " (vehicle)" : ""));
                }

                if (state.violationBuffer >= cfg.getViolationThreshold()) {
                    speedViolation = true;
                }
            }
        }

        boolean normalJump = !isVehicle && state.wasOnGround && !nowOnGround && dy > 0.3;

        boolean jumpLaunched = !isVehicle && !state.wasOnGround && !nowOnGround
                && serverSideAirborne && dy > 0.3 && state.trackedVelocityY <= 0.1
                && PhysicsEngine.isNearGroundAt(state.lastPosition);

        double gravityPreJump = player.hasPotionEffect(PotionEffectType.SLOW_FALLING)
                ? 0.01 : PhysicsEngine.GRAVITY;
        double effectiveVelocityY = state.trackedVelocityY;
        if (normalJump || jumpLaunched) {
            effectiveVelocityY = (PhysicsEngine.getJumpVelocity(player) - gravityPreJump)
                    * PhysicsEngine.VERTICAL_DRAG;
        }
        boolean velocityLaunch = false;

        // A client that claims to stand on ground the server cannot find is checked as well.
        boolean leftGround = !state.wasOnGround || !PhysicsEngine.isNearGroundAt(state.lastPosition);

        if (cfg.isFlightCheckEnabled() && !isVehicle && !speedViolation && leftGround
                && serverSideAirborne
                && !checkSpecialSpeedExemption(player, state, now, cfg)) {

            boolean yExempt = currentlyGliding
                    || MovementUtils.isInLiquid(player)
                    || player.isFlying()
                    || player.hasPotionEffect(PotionEffectType.LEVITATION)
                    || MovementUtils.isClimbing(player)
                    || MovementUtils.isInBubbleColumn(player)
                    || (state.lastSlimeContactMs > 0
                            && now - state.lastSlimeContactMs < 1_000)
                    || (state.lastDamageMs > 0
                            && now - state.lastDamageMs < cfg.getKnockbackDuration())
                    || (state.lastRiptideMs > 0
                            && now - state.lastRiptideMs < cfg.getRiptideDuration());

            if (!yExempt) {
                if (MovementUtils.isInGeyserColumn(to)) {
                    state.lastGeyserMs = now;
                }
                yExempt = state.lastGeyserMs > 0 && now - state.lastGeyserMs < 1_500;
            }

            if (!yExempt) {
                double gravityVal = player.hasPotionEffect(PotionEffectType.SLOW_FALLING)
                        ? 0.01 : PhysicsEngine.GRAVITY;
                double maxDy = 0.0;
                double vy    = effectiveVelocityY;
                for (int t = 0; t < budgetTicks; t++) {
                    maxDy += vy;
                    vy = (vy - gravityVal) * PhysicsEngine.VERTICAL_DRAG;
                }
                double yTolerance = cfg.getPerTickTolerance() * 1.5 * budgetTicks;
                double yThreshold = maxDy * cfg.getLeniencyMultiplier() + yTolerance;
                if (flightMaxV > 0.0) yThreshold = Math.max(yThreshold, flightMaxV);
                if (dy >= 0 && dy > yThreshold) {
                    if (state.lastVelocityMs > 0
                            && now - state.lastVelocityMs < SERVER_VELOCITY_WINDOW_MS
                            && state.pendingVelocityY > 0.0) {
                        double launchVy = Math.max(0.0, effectiveVelocityY) + state.pendingVelocityY;
                        double kMaxDy = 0.0;
                        double kvy = launchVy;
                        for (int t = 0; t < budgetTicks; t++) {
                            kMaxDy += kvy;
                            kvy = (kvy - gravityVal) * PhysicsEngine.VERTICAL_DRAG;
                        }
                        if (dy <= kMaxDy * cfg.getLeniencyMultiplier() + yTolerance) {
                            state.pendingVelocityY = 0.0;
                            effectiveVelocityY = launchVy;
                            velocityLaunch = true;
                            if (plugin.isDebugEnabled()) {
                                plugin.getLogger().info(String.format(
                                        "[VG-Y] %s  dy=%.3f explained by server velocity (vy=%.2f)",
                                        player.getName(), dy, launchVy));
                            }
                        }
                    }
                    if (!velocityLaunch) {
                        double excess = dy - yThreshold;
                        state.violationBuffer += excess;
                        exceededThisPacket = true;
                        if (plugin.isDebugEnabled()) {
                            plugin.getLogger().info(String.format(
                                    "[VG-Y] %s  dy=%.3f  maxDy=%.3f  effVy=%.3f  budget=%d  buf=%.3f",
                                    player.getName(), dy, maxDy, effectiveVelocityY,
                                    budgetTicks, state.violationBuffer));
                        }
                        if (state.violationBuffer >= cfg.getViolationThreshold()) {
                            speedViolation = true;
                        }
                    }
                }
            }
        }

        // Only a packet that is clean on both axes pays the buffer down.
        if (!exceededThisPacket) {
            state.violationBuffer = Math.max(0.0, state.violationBuffer - cfg.getViolationDecay());
        }

        if (!speedViolation) {
            double actualPerTick = packetDistance / expectedTicks;

            if (isVehicle) {
                state.trackedSpeed = Math.min(actualPerTick, PhysicsEngine.MAX_VEHICLE_SPEED);
            } else {
                boolean isJumpTick = (state.wasOnGround || jumpLaunched) && !nowOnGround;
                double maxPerTick = currentlyGliding
                        ? PhysicsEngine.simulateElytraHorizontal(state.trackedSpeed, state.trackedVelocityY)
                        : PhysicsEngine.simulateOneTick(
                                state.trackedSpeed,
                                PhysicsEngine.isNearGroundAt(state.lastPosition) && !isJumpTick,
                                MovementUtils.isInLiquid(player),
                                player.isSprinting(),
                                PhysicsEngine.getPotionSpeedModifier(player),
                                PhysicsEngine.getBlockSlipperiness(state.lastPosition),
                                isJumpTick);
                state.trackedSpeed = Math.min(actualPerTick, maxPerTick);
            }

            if (currentlyGliding) {
                state.trackedVelocityY = dy;
            } else if (normalJump || jumpLaunched || velocityLaunch) {
                state.trackedVelocityY = effectiveVelocityY;
            } else if (!isVehicle && !nowOnGround && serverSideAirborne) {
                double gravityVal = player.hasPotionEffect(PotionEffectType.SLOW_FALLING)
                        ? 0.01 : PhysicsEngine.GRAVITY;
                double vy = state.trackedVelocityY;
                for (int t = 0; t < expectedTicks; t++) {
                    vy = (vy - gravityVal) * PhysicsEngine.VERTICAL_DRAG;
                }
                state.trackedVelocityY = vy;
            } else {
                state.trackedVelocityY = 0.0;
            }

            state.wasOnGround   = nowOnGround;
            state.lastPosition  = to.clone();
        }

        state.lastPacketMs = now;

        int flightThreshold = flightCfg != null ? flightCfg.airTickThreshold() : 40;
        boolean flyingViolation = false;

        if (!speedViolation && flightCfg != null) {
            boolean ridingGhast    = MovementUtils.isRidingGhast(player);
            boolean justUsedRiptide = state.lastRiptideMs > 0
                    && (now - state.lastRiptideMs < 1_500);
            boolean recentExplosionKb = state.lastVelocityMs > 0
                    && (now - state.lastVelocityMs < 1_500);
            boolean recentGeyser = state.lastGeyserMs > 0
                    && (now - state.lastGeyserMs < 1_500);

            if (!justUsedRiptide && !ridingGhast && !recentExplosionKb && !recentGeyser) {
                MovementUtils.FlightResult fr = MovementUtils.checkFlying(
                        player, from, to, state.airTicks,
                        plugin.isDebugEnabled(), plugin.getLogger(), flightThreshold);
                state.airTicks    = fr.newAirTicks();
                flyingViolation   = fr.violation();
            } else if (plugin.isDebugEnabled() && state.airTicks > 30) {
                plugin.getLogger().info(player.getName()
                        + " exempt from flight check: "
                        + (ridingGhast ? "riding ghast"
                           : justUsedRiptide ? "recent riptide"
                           : recentExplosionKb ? "server velocity" : "geyser"));
            }
        }

        if (speedViolation) {
            if (plugin.isDebugEnabled()) {
                plugin.getLogger().info("[VG] " + player.getName()
                        + " flagged for speed (buffer exceeded threshold).");
            }
            return setback(player, state, "Excessive speed detected");
        }

        if (flyingViolation && state.airTicks >= flightThreshold) {
            if (flightCfg != null && flightCfg.groundOnViolation()) {
                groundPlayerForViolation(player);
                return false;
            }
            return setback(player, state, "Illegal flight detected");
        }

        if (plugin.isDebugEnabled() && exceededThisPacket) {
            plugin.getLogger().info(String.format(
                    "[VG-Decision] %s OVER (buffering, not cancelled) dist=%.3f budget=%d buf=%.2f",
                    player.getName(), packetDistance, budgetTicks, state.violationBuffer));
        }

        return true;
    }

    private double computeMaxAllowedDisplacement(Player player, PlayerMovementState state,
                                                 int ticks, Location to, ConfigManager cfg,
                                                 boolean toOnGround) {
        long now = System.currentTimeMillis();

        if (player.isGliding()) {
            double maxH = PhysicsEngine.simulateElytraHorizontal(state.trackedSpeed, state.trackedVelocityY);
            return maxH * ticks * cfg.getLeniencyMultiplier()
                    + cfg.getPerTickTolerance() * ticks;
        }

        if (state.elytraLandingMs > 0
                && now - state.elytraLandingMs < cfg.getElytraLandingDuration()) {
            return state.trackedSpeed * ticks * 3.5 * cfg.getLeniencyMultiplier()
                    + cfg.getPerTickTolerance() * ticks;
        }

        if (state.lastDamageMs > 0) {
            long elapsed = now - state.lastDamageMs;
            if (state.lastDragonDamage && elapsed < 5_000) {
                return 500.0 * ticks;
            }
            if (elapsed < cfg.getKnockbackDuration()) {
                double kbFactor = cfg.getKnockbackMultiplier()
                        * (1.0 - (double) elapsed / cfg.getKnockbackDuration());
                double kbTracked = state.trackedSpeed * (1.0 + kbFactor);
                return computeSimulatedMax(player, state,
                        Math.max(kbTracked, velocityBoostedSpeed(state, now)),
                        ticks, to, cfg, toOnGround);
            }
        }

        if (state.lastRiptideMs > 0) {
            long elapsed = now - state.lastRiptideMs;
            if (elapsed < cfg.getRiptideDuration()) {
                double rtFactor = cfg.getRiptideMultiplier()
                        * (1.0 - (double) elapsed / cfg.getRiptideDuration());
                double rtTracked = state.trackedSpeed * (1.0 + rtFactor);
                return computeSimulatedMax(player, state,
                        Math.max(rtTracked, velocityBoostedSpeed(state, now)),
                        ticks, to, cfg, toOnGround);
            }
        }

        return computeSimulatedMax(player, state, velocityBoostedSpeed(state, now),
                ticks, to, cfg, toOnGround);
    }

    private double velocityBoostedSpeed(PlayerMovementState state, long now) {
        if (state.lastVelocityMs > 0 && state.pendingVelocityH > 0.0) {
            long elapsed = now - state.lastVelocityMs;
            if (elapsed < SERVER_VELOCITY_WINDOW_MS) {
                return state.trackedSpeed + state.pendingVelocityH
                        * (1.0 - (double) elapsed / SERVER_VELOCITY_WINDOW_MS);
            }
        }
        return state.trackedSpeed;
    }

    private double computeSimulatedMax(Player player, PlayerMovementState state,
                                       double startSpeed, int ticks, Location to,
                                       ConfigManager cfg, boolean toOnGround) {
        boolean onGround  = state.wasOnGround;
        boolean inLiquid  = MovementUtils.isInLiquid(player);
        boolean sprinting = player.isSprinting();
        double  speedMod  = PhysicsEngine.getPotionSpeedModifier(player);
        float   slip      = PhysicsEngine.getBlockSlipperiness(state.lastPosition);
        boolean couldJump = !toOnGround
                && (onGround || PhysicsEngine.isNearGroundAt(state.lastPosition));

        double totalMax  = 0.0;
        double speed     = startSpeed;
        boolean grounded = onGround;

        for (int t = 0; t < ticks; t++) {
            boolean jumpTick = (t == 0) && couldJump;
            if (jumpTick) grounded = false;
            speed    = PhysicsEngine.simulateOneTick(speed, grounded && !jumpTick, inLiquid,
                                                     sprinting, speedMod, slip, jumpTick);
            totalMax += speed;
        }

        return totalMax * cfg.getLeniencyMultiplier()
                + cfg.getPerTickTolerance() * ticks;
    }

    private double computeMaxAllowedDisplacementVehicle(Player player, PlayerMovementState state,
                                                        int ticks, ConfigManager cfg,
                                                        boolean isVehicle, Location to,
                                                        boolean toOnGround) {
        if (!isVehicle) {
            return computeMaxAllowedDisplacement(player, state, ticks, to, cfg, toOnGround);
        }

        long now = System.currentTimeMillis();
        if (state.lastDamageMs > 0 && state.lastDragonDamage
                && now - state.lastDamageMs < 5_000) {
            return 500.0 * ticks;
        }

        double vMult = MovementUtils.isOnIce(player)
                ? cfg.getVehicleIceSpeedMultiplier()
                : cfg.getVehicleSpeedMultiplier();
        return PhysicsEngine.MAX_VEHICLE_SPEED * vMult * ticks * cfg.getLeniencyMultiplier()
                + cfg.getPerTickTolerance() * ticks;
    }

    private boolean checkSpecialSpeedExemption(Player player, PlayerMovementState state,
                                               long now, ConfigManager cfg) {
        if (state.lastDamageMs > 0 && now - state.lastDamageMs < 150) return true;
        if (state.lastRiptideMs > 0 && now - state.lastRiptideMs < 500) return true;
        return false;
    }

    private boolean setback(Player player, PlayerMovementState state, String reason) {
        long now = System.currentTimeMillis();
        state.awaitingSetback = true;
        state.setbackTarget   = null;
        state.lastSetbackMs   = now;
        state.setbackHoldUntilMs = now + SETBACK_HOLD_MS;
        state.violationBuffer = 0.0;
        state.timerViolations = 0.0;

        teleportToServerPosition(player, state);

        if (plugin.isDebugEnabled()) {
            plugin.getLogger().info("[VG] Setback " + player.getName() + " - " + reason);
        }
        return false;
    }

    // A setback only ever goes to where the server holds the player. A position a client
    // claimed could be anywhere and teleporting there is how a setback gets abused.
    private void teleportToServerPosition(Player player, PlayerMovementState state) {
        new BukkitRunnable() {
            @Override public void run() {
                if (!player.isOnline()) return;
                Location target = player.getLocation();
                // The next transaction leaves after the teleport. Its answer proves the client took it.
                state.setbackAnchorTxnId = state.lastSentTransactionId();
                state.setbackTarget = target;
                player.teleport(target);
            }
        }.runTask(plugin);
    }

    private static boolean isAtSetbackTarget(Location to, Location target) {
        double dx = to.getX() - target.getX();
        double dz = to.getZ() - target.getZ();
        return dx * dx + dz * dz <= SETBACK_RESYNC_TOLERANCE * SETBACK_RESYNC_TOLERANCE
                && Math.abs(to.getY() - target.getY()) <= SETBACK_RESYNC_TOLERANCE_Y;
    }

    private static boolean isNearServerPosition(Location from, Location to) {
        return from.distanceSquared(to) <= MAX_RESYNC_DISTANCE_SQ;
    }

    // Resumes tracking once a teleport or a pause is over. A client that is not where the server
    // holds it is either still catching up or lying and its packet is dropped either way.
    private static boolean resync(PlayerMovementState state, Location from, Location to,
                                  long now, boolean clientOnGround) {
        boolean near = isNearServerPosition(from, to);
        state.anchor(near ? to : from, now, clientOnGround);
        return near;
    }

    // For a packet whose coordinates are not even inside the world.
    public void rejectMovement(Player player) {
        PlayerMovementState state = playerStates.get(player.getUniqueId());
        if (state != null && !state.awaitingSetback) {
            setback(player, state, "Position outside the world");
        }
    }

    private void groundPlayerForViolation(Player player) {
        PlayerMovementState state = playerStates.get(player.getUniqueId());
        if (state == null) return;
        state.blockedUntilMs = System.currentTimeMillis() + 1_000L;
        state.airTicks = 0;

        if (plugin.isDebugEnabled()) {
            new BukkitRunnable() {
                @Override public void run() {
                    if (!player.isOnline()) return;
                    plugin.getLogger().info("[VG] Grounded " + player.getName()
                            + " after flight violation.");
                }
            }.runTask(plugin);
        }
    }

    private void startStationaryGroundCheck() {
        new BukkitRunnable() {
            @Override public void run() {
                if (flightEnforcedPlayers.isEmpty()) return;
                long now = System.currentTimeMillis();

                for (Map.Entry<UUID, FlightEnforcementConfig> entry
                        : flightEnforcedPlayers.entrySet()) {
                    if (!entry.getValue().groundWhenStationary()) continue;

                    UUID id    = entry.getKey();
                    PlayerMovementState state = playerStates.get(id);

                    if (state != null && now < state.blockedUntilMs) continue;
                    if (state != null && now - state.lastPacketMs < 1_000L) continue;

                    Player player = plugin.getServer().getPlayer(id);
                    if (player == null || !player.isOnline()) continue;
                    if (player.getGameMode() == GameMode.CREATIVE
                            || player.getGameMode() == GameMode.SPECTATOR) continue;
                    if (player.isGliding() || player.isFlying()) continue;
                    if (player.hasPotionEffect(PotionEffectType.LEVITATION)) continue;
                    if (MovementUtils.isNearGround(player)
                            || MovementUtils.isInLiquid(player)) continue;

                    groundPlayerForViolation(player);
                }
            }
        }.runTaskTimer(plugin, 20L, 10L);
    }

    public void registerPlayer(Player player) {
        if (player == null) return;
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();

        PlayerMovementState state = playerStates.computeIfAbsent(
                id, k -> new PlayerMovementState(player.getLocation(), now));
        state.reset(player.getLocation(), now);
        state.blockedUntilMs = 0;
        state.lastDamageMs   = 0;
        state.lastRiptideMs  = 0;
        state.lastVelocityMs = 0;
        state.lastGeyserMs   = 0;
        beginTeleportGate(state, now);
    }

    public int registerOutgoingTransaction(UUID id, long sendNano) {
        PlayerMovementState state = playerStates.get(id);
        if (state == null) return Integer.MIN_VALUE;
        int transactionId = state.nextTransactionId();
        state.onTransactionSent(transactionId, sendNano);
        return transactionId;
    }

    public boolean handlePong(UUID id, int transactionId, long nowNano) {
        PlayerMovementState state = playerStates.get(id);
        if (state == null) return false;
        boolean matched = state.onTransactionResponse(transactionId, nowNano);
        if (matched) TimerCheck.onTransaction(state);
        return matched;
    }

    public void unregisterPlayer(UUID id) {
        if (id == null) return;
        playerStates.remove(id);
        flightEnforcedPlayers.remove(id);
    }

    public void recordPlayerDamage(Player player, boolean isDragonDamage) {
        if (player == null) return;
        PlayerMovementState state = playerStates.get(player.getUniqueId());
        if (state == null) return;
        state.lastDamageMs    = System.currentTimeMillis();
        state.lastDragonDamage = isDragonDamage;

        if (plugin.isDebugEnabled()) {
            plugin.getLogger().info(player.getName() + " took damage"
                    + (isDragonDamage ? " (dragon)" : "")
                    + " - knockback allowance applied.");
        }
    }

    public void recordRiptideUse(Player player) {
        if (player == null) return;
        PlayerMovementState state = playerStates.get(player.getUniqueId());
        if (state == null) return;
        state.lastRiptideMs = System.currentTimeMillis();

        if (plugin.isDebugEnabled()) {
            plugin.getLogger().info(player.getName()
                    + " used riptide - riptide speed allowance applied.");
        }
    }

    public void recordRiptideRelease(Player player) {
        if (player == null || !player.isInWaterOrRain()) return;
        ItemStack item = player.getActiveItem();
        if (item.getType() != Material.TRIDENT) return;
        int level = item.getEnchantmentLevel(Enchantment.RIPTIDE);
        if (level <= 0) return;

        Vector v = player.getLocation().getDirection().multiply(0.75 * (level + 1));
        recordServerVelocity(player, v.getX(), v.getY(), v.getZ(), true);
    }

    // additive is false when the velocity replaces the one the client had.
    public void recordServerVelocity(Player player, double vx, double vy, double vz, boolean additive) {
        if (player == null) return;
        PlayerMovementState state = playerStates.get(player.getUniqueId());
        if (state == null) return;

        long now = System.currentTimeMillis();
        long elapsed = now - state.lastVelocityMs;
        boolean pending = state.lastVelocityMs > 0 && elapsed < SERVER_VELOCITY_WINDOW_MS;
        double pendingH = pending ? state.pendingVelocityH * (1.0 - (double) elapsed / SERVER_VELOCITY_WINDOW_MS) : 0.0;
        double pendingY = pending ? Math.max(0.0, state.pendingVelocityY) : 0.0;
        double horizontal = Math.sqrt(vx * vx + vz * vz);

        state.pendingVelocityH = additive ? pendingH + horizontal : Math.max(pendingH, horizontal);
        state.pendingVelocityY = additive ? pendingY + vy : Math.max(pendingY, vy);
        state.lastVelocityMs = now;

        if (plugin.isDebugEnabled()) {
            plugin.getLogger().info(String.format(
                    "%s server velocity (%.2f, %.2f, %.2f) - velocity allowance applied.",
                    player.getName(), vx, vy, vz));
        }
    }

    public void addFlightEnforcement(UUID id, boolean groundOnViolation,
                                     int airTickThreshold, boolean groundWhenStationary) {
        if (id == null) return;
        flightEnforcedPlayers.put(id,
                new FlightEnforcementConfig(groundOnViolation, airTickThreshold, groundWhenStationary));
    }

    public void removeFlightEnforcement(UUID id) {
        if (id == null) return;
        flightEnforcedPlayers.remove(id);
    }

    public boolean isFlightEnforced(UUID id) {
        return id != null && flightEnforcedPlayers.containsKey(id);
    }

    public void resetPlayerState(Player player, Location location) {
        PlayerMovementState state = playerStates.get(player.getUniqueId());
        if (state == null || location == null) return;

        if (state.awaitingSetback && state.setbackTarget != null) {
            double dx = location.getX() - state.setbackTarget.getX();
            double dy = location.getY() - state.setbackTarget.getY();
            double dz = location.getZ() - state.setbackTarget.getZ();
            if (dx * dx + dy * dy + dz * dz < 0.01) {
                return;
            }
        }

        long now = System.currentTimeMillis();
        state.awaitingSetback = false;
        state.reset(location, now);
        beginTeleportGate(state, now);
    }

    private void beginTeleportGate(PlayerMovementState state, long now) {
        state.teleportAnchorTxnId  = state.lastSentTransactionId();
        state.settleUntilMs        = now + 2_000L;
        state.awaitingTeleport     = true;
    }
}
