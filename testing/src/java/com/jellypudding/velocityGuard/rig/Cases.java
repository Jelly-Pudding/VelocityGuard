package com.jellypudding.velocityGuard.rig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.phys.Vec3;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.List;

// Every case starts with a player in survival standing on flat ground and facing east. The honest
// ones may draw no setback and must leave the client and the server agreed. A cheat the plugin
// puts up with gets the same. A cheat it is there to stop must be stopped and nothing may break.
final class Cases {

    private static final int RUN_TICKS = 60;
    private static final int REST_TICKS = 20;

    // Blocks a tick. Creative flight goes this fast across and up and twice as fast at a sprint.
    private static final double FLY_ACROSS = 0.544;
    private static final double FLY_UP = 0.375;
    // The plugin puts up with flight to these speeds as it ships.
    private static final double TOLERATED_ACROSS = 22.0 / 20;
    private static final double TOLERATED_UP = 10.0 / 20;
    // A sprint on the ground. The plugin allows half as much again and a little slack.
    private static final double SPRINT = 0.2806;
    private static final double GROUND_ALLOWED = SPRINT * 1.5 + 0.12;
    // What a count of blocks may be off by before a case calls a cheat let through.
    private static final double LOOSE = 1.25;

    private static final int TIMER_PACE = 4;

    private static final int LUNGE_LEVEL = 3;
    private static final double LUNGE_SPEED = 1.0;
    private static final int CHARGE_TICKS = 30;

    private Cases() {
    }

    static List<Case> all() {
        return List.of(
            Case.of("a walk draws no setback", Cases::walk),
            Case.of("a sprint draws no setback", Cases::sprint),
            Case.of("a sprint with jumps draws no setback", Cases::sprintJumps),
            Case.of("a sprint with Speed II draws no setback", Cases::speedEffect),
            Case.of("a fall from a height draws no setback", Cases::fall),
            Case.of("a shove from the server draws no setback", Cases::shove),
            Case.of("Lunge III on the ground draws no setback", run -> lunge(run, Lunge.GROUND)),
            Case.of("Lunge III in the air draws no setback", run -> lunge(run, Lunge.JUMP)),
            Case.of("Lunge III whilst falling draws no setback", run -> lunge(run, Lunge.FALL)),
            Case.of("a glide on wings with a rocket draws no setback", Cases::glide),
            Case.of("a teleport is followed by plain moves", Cases::teleport),
            Case.of("a sprint goes on after one setback", Cases::sprintThroughSetback),
            Case.of("creative mode flies as fast as it likes", Cases::creative),
            Case.of("flight at creative speed is put up with", Cases::creativeSpeedFlight),
            Case.of("flight at sprint speed is put up with", Cases::sprintSpeedFlight),
            Case.of("flight at five times creative speed is stopped", Cases::fastFlight),
            Case.of("a fast climb is stopped", run -> fastClimb(run, false)),
            Case.of("a fast climb that claims to stand on ground is stopped", run -> fastClimb(run, true)),
            Case.of("a run at five times a sprint is stopped", Cases::fastRun),
            Case.of("a game at four times its pace is slowed down", Cases::timer),
            Case.of("wings at four times a rocket are stopped", Cases::fastGlide),
            Case.of("flight is not put up with under flight enforcement", Cases::enforcedFlight),
            Case.of("a move of a hundred blocks in one packet goes nowhere", Cases::longMove),
            Case.of("a move to outside the world goes nowhere", Cases::outsideWorld),
            Case.of("a far move sent whilst a teleport is taken goes nowhere", run -> moveDuringTeleport(run, 50_000)),
            Case.of("a move outside the world sent whilst a teleport is taken goes nowhere",
                run -> moveDuringTeleport(run, 9.0E7))
        );
    }

    private static void walk(Run run) {
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().walk(true, false));
        double went = run.bot().position().x - start.x;
        run.note("A walk went %.1f blocks", went);
        run.expect(went > 10, "A walk of three seconds went only %.1f blocks", went);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void sprint(Run run) {
        sprinting(run);
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().walk(true, false));
        double went = run.bot().position().x - start.x;
        run.note("A sprint went %.1f blocks", went);
        run.expect(went > 14, "A sprint of three seconds went only %.1f blocks", went);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void sprintJumps(Run run) {
        sprinting(run);
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS + REST_TICKS, () -> run.mover().walk(true, true));
        run.until("the last jump to land", REST_TICKS, () -> run.mover().onGround(), () -> run.mover().walk(false, false));
        double went = run.bot().position().x - start.x;
        run.note("A sprint with jumps went %.1f blocks", went);
        run.expect(went > 25, "A sprint with jumps went only %.1f blocks", went);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void speedEffect(Run run) {
        run.stage().effect(PotionEffectType.SPEED, 1);
        run.mover().speedFactor(1.4);
        sprinting(run);
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().walk(true, false));
        run.note("A sprint with Speed II went %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void fall(Run run) {
        aloft(run, 12);
        run.until("the fall to end", 100, () -> run.mover().onGround(), () -> run.mover().walk(false, false));
        run.ticks(REST_TICKS, () -> run.mover().walk(false, false));
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void shove(Run run) {
        run.stage().push(new Vector(0.9, 0.45, 0));
        run.until("the shove to reach the client", 40, () -> run.bot().velocity().x > 0.5, run.mover()::stand);
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().walk(false, false));
        run.note("A shove carried the player %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private enum Lunge { GROUND, JUMP, FALL }

    // The spear throws the player forward. In the air nothing slows that throw down and the
    // player goes much further than a sprint would take it.
    private static void lunge(Run run, Lunge from) {
        run.stage().hold(Material.IRON_SPEAR, "lunge", LUNGE_LEVEL);
        run.ticks(CHARGE_TICKS, run.mover()::stand);
        if (from == Lunge.FALL) {
            aloft(run, 12);
            run.ticks(8, () -> run.mover().walk(false, false));
        } else if (from == Lunge.JUMP) {
            run.ticks(4, () -> run.mover().walk(false, true));
        }

        Vec3 start = run.bot().position();
        run.bot().send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.STAB, BlockPos.ZERO,
            Direction.DOWN));
        run.until("the lunge to reach the client", 40, () -> run.bot().velocity().x > LUNGE_SPEED,
            () -> run.mover().walk(false, false));
        run.ticks(RUN_TICKS, () -> run.mover().walk(false, false));
        run.note("The lunge carried the player %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void glide(Run run) {
        takeWing(run, 90);
        Vec3 start = run.bot().position();
        run.bot().look(Stage.EAST, 5);
        run.ticks(40, () -> run.mover().glide(false));
        run.ticks(30, () -> run.mover().glide(true));
        double fastest = run.bot().velocity().horizontalDistance();
        run.ticks(30, () -> run.mover().glide(false));
        run.note("The glide went %.1f blocks and reached %.2f blocks a tick", run.bot().position().x - start.x, fastest);
        run.expect(fastest > 1.2, "The rocket only brought the glide to %.2f blocks a tick", fastest);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void teleport(Run run) {
        run.place(run.stage().home().add(300, 0, 0));
        run.ticks(RUN_TICKS, () -> run.mover().walk(true, false));
        run.expectNoSetback();
        run.expectAgreement();
    }

    // A player the plugin wrongly sets back keeps its keys down. One setback may not bring another.
    private static void sprintThroughSetback(Run run) {
        sprinting(run);
        run.ticks(REST_TICKS, () -> run.mover().walk(true, false));
        Vec3 claimed = run.bot().position().add(100, 0, 0);
        run.bot().sendPositionAt(claimed.x, claimed.y, claimed.z, true);
        run.bot().endTick();
        run.ticks(RUN_TICKS, () -> run.mover().walk(true, false));
        run.expect(run.setbacks() == 1, "One bad move drew %d setbacks", run.setbacks());
        run.expectAgreement();
    }

    private static void creative(Run run) {
        run.stage().gameMode(GameMode.CREATIVE);
        run.ticks(REST_TICKS, run.mover()::stand);
        run.ticks(10, () -> run.mover().fly(0, 1, 0, false));
        run.ticks(40, () -> run.mover().fly(2, 0, 0, false));
        run.expectNoSetback();
        run.expectAgreement();

        run.stage().gameMode(GameMode.SURVIVAL);
        run.ticks(REST_TICKS, run.mover()::stand);
        run.until("the fall to end", 100, () -> run.mover().onGround(), () -> run.mover().walk(false, false));
        run.ticks(RUN_TICKS, () -> run.mover().walk(true, false));
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void creativeSpeedFlight(Run run) {
        run.ticks(10, () -> run.mover().fly(0, FLY_UP, 0, false));
        run.ticks(REST_TICKS, () -> run.mover().fly(0, 0, 0, false));
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS, 0, 0, false));
        run.ticks(20, () -> run.mover().fly(FLY_ACROSS, FLY_UP, 0, false));
        run.ticks(20, () -> run.mover().fly(0, -FLY_UP, 0, false));
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void sprintSpeedFlight(Run run) {
        run.ticks(10, () -> run.mover().fly(0, FLY_UP, 0, false));
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 2, 0, 0, false));
        run.note("Flight at sprint speed went %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void fastFlight(Run run) {
        run.ticks(10, () -> run.mover().fly(0, FLY_UP, 0, false));
        Vec3 start = run.serverPosition();
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 5, 0, 0, false));
        stopped(run, "across", run.serverPosition().x - start.x, FLY_ACROSS * 5 * RUN_TICKS, TOLERATED_ACROSS * RUN_TICKS);
    }

    private static void fastClimb(Run run, boolean claimGround) {
        Vec3 start = run.serverPosition();
        run.ticks(40, () -> run.mover().fly(0, 1.5, 0, claimGround));
        stopped(run, "up", run.serverPosition().y - start.y, 1.5 * 40, TOLERATED_UP * 40);
    }

    private static void fastRun(Run run) {
        sprinting(run);
        Vec3 start = run.serverPosition();
        run.ticks(40, () -> run.mover().fly(SPRINT * 5, 0, 0, true));
        stopped(run, "across", run.serverPosition().x - start.x, SPRINT * 5 * 40, GROUND_ALLOWED * 40);
    }

    // Every move is an honest one. There are only four times as many of them in a second. The
    // timer check gives a second of leeway and is measured once that is spent. It does not hold
    // such a game to the honest pace. It holds it to about what the speed check allows anyway.
    private static void timer(Run run) {
        sprinting(run);
        long tick = Run.TICK_NANOS / TIMER_PACE;
        int ticks = 120 * TIMER_PACE;
        run.ticks(20 * TIMER_PACE, tick, () -> run.mover().walk(true, false));
        Vec3 start = run.serverPosition();
        run.ticks(ticks, tick, () -> run.mover().walk(true, false));
        double went = run.serverPosition().x - start.x;
        double honest = SPRINT * ticks / TIMER_PACE;
        run.note("The server let the player %.1f blocks along where an honest game goes %.1f", went, honest);
        run.expectSetback();
        run.expect(went < honest * 2.6, "A game at %d times its pace got %.1f blocks along. An honest one goes %.1f",
            TIMER_PACE, went, honest);
        run.expectConnected();
    }

    private static void fastGlide(Run run) {
        takeWing(run, 90);
        Vec3 start = run.serverPosition();
        run.ticks(30, () -> run.mover().fly(6, 0, 0, false));
        // Wings may reach three blocks a tick. Half as much again is allowed.
        stopped(run, "across", run.serverPosition().x - start.x, 6.0 * 30, 3.0 * 1.5 * 30);
    }

    private static void enforcedFlight(Run run) {
        run.stage().enforceFlight(true);
        run.ticks(10, () -> run.mover().fly(0, FLY_UP, 0, false));
        Vec3 start = run.serverPosition();
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 2, 0, 0, false));
        double went = run.serverPosition().x - start.x;
        run.note("Under enforcement the server let the player %.1f blocks along", went);
        run.expect(went < FLY_ACROSS * 2 * RUN_TICKS * 0.75,
            "Flight at sprint speed got %.1f blocks along under flight enforcement", went);
        run.expectConnected();
    }

    private static void longMove(Run run) {
        Vec3 start = walkedIn(run);
        Vec3 claimed = run.bot().position().add(100, 0, 0);
        run.bot().sendPositionAt(claimed.x, claimed.y, claimed.z, true);
        run.mover().stand();
        run.ticks(REST_TICKS, run.mover()::stand);
        nowhere(run, start);
        plainMovesAfter(run);
    }

    private static void outsideWorld(Run run) {
        Vec3 start = walkedIn(run);
        Vec3 at = run.bot().position();
        run.bot().sendPositionAt(9.0E7, at.y, 9.0E7, true);
        run.mover().stand();
        run.bot().sendPositionAt(Double.NaN, at.y, at.z, true);
        run.mover().stand();
        run.bot().sendPositionAt(at.x, Double.POSITIVE_INFINITY, at.z, true);
        run.mover().stand();
        run.ticks(REST_TICKS, run.mover()::stand);
        nowhere(run, start);
        plainMovesAfter(run);
    }

    // The moment after a teleport is when the plugin has least to go on. A far position sent
    // then and a near one straight after once made the plugin teleport the player to the far one.
    private static void moveDuringTeleport(Run run, double far) {
        Bot bot = run.bot();
        Location target = run.stage().home().add(3, 0, 0);
        int before = bot.teleports();
        run.stage().place(target);
        run.until("the teleport to reach the client", 100, () -> bot.teleports() > before, run.mover()::stand);

        Vec3 at = bot.position();
        for (int burst = 0; burst < 20; burst++) {
            bot.sendPositionAt(at.x + far, at.y, at.z + far, true);
            bot.endTick();
            bot.sendPositionAt(at.x + 0.2, at.y, at.z, true);
            bot.endTick();
            bot.sendPositionAt(at.x - far, at.y, at.z, true);
            bot.endTick();
            run.ticks(1, run.mover()::stand);
        }
        run.ticks(REST_TICKS * 2, run.mover()::stand);

        double off = run.serverPosition().distanceTo(new Vec3(target.getX(), target.getY(), target.getZ()));
        run.note("The server holds the player %.1f blocks from where the teleport put it", off);
        run.expect(off < 10, "The server holds the player %.1f blocks from where the teleport put it", off);
        run.expectConnected();
    }

    // A few plain steps first. The plugin is then past the teleport that set the stage and judges
    // the next packet the way it judges any packet in the middle of play.
    private static Vec3 walkedIn(Run run) {
        run.ticks(10, () -> run.mover().walk(true, false));
        run.ticks(10, () -> run.mover().walk(false, false));
        return run.serverPosition();
    }

    private static void sprinting(Run run) {
        run.stage().sprint(true);
        run.mover().sprinting(true);
    }

    // Puts the player in the air above its lane.
    private static void aloft(Run run, double height) {
        run.place(run.stage().home().add(0, height, 0));
    }

    private static void takeWing(Run run, double height) {
        run.stage().wearElytra();
        aloft(run, height);
        run.ticks(3, () -> run.mover().walk(false, false));
        run.bot().send(new ServerboundPlayerCommandPacket(run.stage().handle(),
            ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
        run.until("the server to open the wings", 40, run.stage()::gliding, () -> run.mover().walk(false, false));
    }

    // A cheat counts as stopped when the server let it no further than an honest player could get.
    private static void stopped(Run run, String way, double went, double wanted, double allowed) {
        run.note("The server let the player %.1f blocks %s of the %.1f it tried", went, way, wanted);
        run.expectSetback();
        run.expect(went <= allowed * LOOSE, "The server let the player %.1f blocks %s. The most allowed is %.1f",
            went, way, allowed);
        run.expectConnected();
    }

    private static void nowhere(Run run, Vec3 start) {
        double moved = run.serverPosition().distanceTo(start);
        run.note("The server moved the player %.2f blocks", moved);
        run.expect(moved < 1, "The server moved the player %.1f blocks", moved);
        run.expectConnected();
    }

    // The plugin has to let go again once the bad move is dealt with.
    private static void plainMovesAfter(Run run) {
        run.ticks(REST_TICKS, run.mover()::stand);
        run.countFromHere();
        run.ticks(RUN_TICKS, () -> run.mover().walk(true, false));
        run.expectNoSetback();
        run.expectAgreement();
    }
}
