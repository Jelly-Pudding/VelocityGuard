package com.jellypudding.velocityGuard.rig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.world.entity.player.Input;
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
    // What vanilla reaches at a walk and a sprint and on a rocket and a fast horse and blue ice.
    private static final double WALK = 0.2158;
    private static final double SPRINT = 0.2806;
    private static final double ROCKET = 1.68;
    private static final double FAST_HORSE = 0.73;
    private static final double ICE_BOAT = 3.6;
    // The speeds the plugin puts up with as it ships.
    private static final double ON_FOOT = 12.0 / 20;
    private static final double FLYING = 22.0 / 20;
    private static final double CLIMBING = 15.0 / 20;
    private static final double GLIDING = 65.0 / 20;
    private static final double RIDING = 40.0 / 20;
    private static final double RIDING_ON_ICE = 80.0 / 20;
    // What a count of blocks may be off by before a case calls a cheat let through.
    private static final double LOOSE = 1.25;

    private static final int STALLS = 3;
    private static final int STALL_TICKS = 24;

    private static final int TIMER_PACE = 4;
    private static final int TIMER_SECONDS = 6;

    private static final int LUNGE_LEVEL = 3;
    private static final double LUNGE_SPEED = 1.0;
    private static final int CHARGE_TICKS = 30;
    private static final int LUNGES = 4;
    // How soon a wooden spear is ready again. No other spear is as quick.
    private static final int LUNGE_TICKS = 13;

    private static final int DIVE_HEIGHT = 380;
    private static final int DIVE_TICKS = 330;
    private static final int ICE_LENGTH = 240;
    private static final int LEDGE_LENGTH = 24;
    private static final int BARS_AT = 6;
    private static final int HOVER_HEIGHT = 15;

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
            Case.of("Lunge III over and over and then wings draws no setback", Cases::lungesIntoGlide),
            Case.of("a glide on wings with a rocket draws no setback", Cases::glide),
            Case.of("a long dive on wings draws no setback", Cases::dive),
            Case.of("a boat on blue ice draws no setback", run -> ride(run, true, ICE_BOAT)),
            Case.of("a ride at the pace of a fast horse draws no setback", run -> ride(run, false, FAST_HORSE)),
            Case.of("a teleport is followed by plain moves", Cases::teleport),
            Case.of("a sprint goes on after one setback", Cases::sprintThroughSetback),
            Case.of("creative mode flies as fast as it likes", Cases::creative),
            Case.of("flight at creative speed is put up with", Cases::creativeSpeedFlight),
            Case.of("flight at sprint speed is put up with", Cases::sprintSpeedFlight),
            Case.of("a climb at 1.7 times creative speed is put up with", Cases::toleratedClimb),
            Case.of("a run at twice a sprint is put up with", Cases::toleratedRun),
            Case.of("a walk in a game at twice its pace is put up with", Cases::toleratedTimer),
            Case.of("wings nearly twice as fast as a rocket are put up with", Cases::toleratedGlide),
            Case.of("a ride at twice the pace of a fast horse is put up with", run -> ride(run, false, FAST_HORSE * 2)),
            Case.of("flight low over the ground and along it is put up with", Cases::lowFlight),
            Case.of("a descent off a ledge with sneak held is put up with", Cases::sneakOffLedge),
            Case.of("flight whose moves arrive a second late and all at once is put up with", Cases::lateMoves),
            Case.of("bars stop a player with sneak held", Cases::sneakThroughBars),
            Case.of("flight at five times creative speed is stopped", Cases::fastFlight),
            Case.of("flight that answers each setback from further on is stopped", Cases::setbackSurf),
            Case.of("a fast climb is stopped", run -> fastClimb(run, false)),
            Case.of("a fast climb that claims to stand on ground is stopped", run -> fastClimb(run, true)),
            Case.of("a run at five times a sprint is stopped", Cases::fastRun),
            Case.of("a sprint in a game at four times its pace is stopped", Cases::timer),
            Case.of("wings at three times a rocket are stopped", Cases::fastGlide),
            Case.of("a boat on blue ice at twice its speed is stopped",
                run -> fastRide(run, true, ICE_BOAT * 2, RIDING_ON_ICE)),
            Case.of("a ride at five times the pace of a fast horse is stopped",
                run -> fastRide(run, false, FAST_HORSE * 5, RIDING)),
            Case.of("flight is not put up with under flight enforcement", Cases::enforcedFlight),
            Case.of("flight under flight enforcement ends on the ground", Cases::groundedFlight),
            Case.of("a hover under flight enforcement ends on the ground", Cases::groundedHover),
            Case.of("a jump and a fall under flight enforcement draw no setback", Cases::enforcedFall),
            Case.of("a move of a hundred blocks in one packet goes nowhere", Cases::longMove),
            Case.of("a move to outside the world goes nowhere", Cases::outsideWorld),
            Case.of("a far move sent whilst a teleport is taken goes nowhere", run -> moveDuringTeleport(run, 50_000)),
            Case.of("a move outside the world sent whilst a teleport is taken goes nowhere",
                run -> moveDuringTeleport(run, 9.0E7)),
            Case.of("a second position in one tick is left out", Cases::secondPosition)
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
        stab(run);
        run.until("the lunge to reach the client", 40, () -> run.bot().velocity().x > LUNGE_SPEED,
            () -> run.mover().walk(false, false));
        run.ticks(RUN_TICKS, () -> run.mover().walk(false, false));
        run.note("The lunge carried the player %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    // Each lunge adds to what is left of the one before. Wings opened on the last carry the speed on.
    private static void lungesIntoGlide(Run run) {
        run.stage().hold(Material.WOODEN_SPEAR, "lunge", LUNGE_LEVEL);
        run.stage().wearElytra();
        run.ticks(CHARGE_TICKS, run.mover()::stand);
        aloft(run, 150);
        Vec3 start = run.bot().position();
        for (int lunge = 1; lunge < LUNGES; lunge++) {
            stab(run);
            run.ticks(LUNGE_TICKS, () -> run.mover().walk(false, false));
        }
        stab(run);
        run.until("the last lunge to reach the client", 40, () -> run.bot().velocity().x > LUNGE_SPEED,
            () -> run.mover().walk(false, false));
        double fastest = run.bot().velocity().x;
        openWings(run);
        run.ticks(RUN_TICKS, () -> run.mover().glide(false));
        run.note("The lunges and the glide went %.1f blocks and reached %.2f blocks a tick",
            run.bot().position().x - start.x, fastest);
        run.expect(fastest > 1.5, "The lunges only reached %.2f blocks a tick", fastest);
        run.expect(run.stage().gliding(), "The server never opened the wings");
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void stab(Run run) {
        run.bot().send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.STAB, BlockPos.ZERO,
            Direction.DOWN));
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

    // Nothing but the fall drives this glide. It ends up faster than the plugin lets wings go
    // and is still let through because a dive is where the speed came from.
    private static void dive(Run run) {
        takeWing(run, DIVE_HEIGHT);
        Vec3 start = run.bot().position();
        run.bot().look(Stage.EAST, 55);
        run.ticks(DIVE_TICKS, () -> run.mover().glide(false));
        run.bot().look(Stage.EAST, 0);
        double[] fastest = new double[1];
        run.ticks(40, () -> {
            run.mover().glide(false);
            fastest[0] = Math.max(fastest[0], run.bot().velocity().horizontalDistance());
        });
        run.note("The dive went %.1f blocks and reached %.2f blocks a tick", run.bot().position().x - start.x, fastest[0]);
        run.expect(fastest[0] > GLIDING, "The dive only brought the glide to %.2f blocks a tick", fastest[0]);
        run.expectNoSetback();
        run.expectAgreement();
    }

    // A boat stands in for anything a player steers. The plugin does not tell them apart.
    private static void ride(Run run, boolean onIce, double speed) {
        board(run, onIce);
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().ride(speed));
        run.note("The ride went %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void fastRide(Run run, boolean onIce, double speed, double allowed) {
        board(run, onIce);
        Vec3 start = run.serverPosition();
        run.ticks(40, () -> run.mover().ride(speed));
        stopped(run, "across", run.serverPosition().x - start.x, speed * 40, allowed * 40);
        run.expect(run.stage().riding(), "The player was thrown off its boat");

        run.ticks(REST_TICKS, run.mover()::stand);
        run.countFromHere();
        run.ticks(RUN_TICKS, () -> run.mover().ride(FAST_HORSE));
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void board(Run run, boolean onIce) {
        if (onIce) {
            run.stage().layIce(ICE_LENGTH);
        }
        run.board();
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

    private static void toleratedClimb(Run run) {
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().fly(0, FLY_UP * 1.7, 0, false));
        run.note("The climb went %.1f blocks", run.bot().position().y - start.y);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void toleratedRun(Run run) {
        sprinting(run);
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().fly(SPRINT * 2, 0, 0, true));
        run.note("A run at twice a sprint went %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void toleratedGlide(Run run) {
        takeWing(run, 90);
        Vec3 start = run.bot().position();
        run.ticks(40, () -> run.mover().fly(ROCKET * 1.9, 0, 0, false));
        run.note("Wings nearly twice as fast as a rocket went %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    // Flight half a block up and then flight that slides along the ground itself. Neither is a
    // run. The speed on foot is for a player who stands on a block and reports it.
    private static void lowFlight(Run run) {
        run.ticks(1, () -> run.mover().fly(0, 0.5, 0, false));
        Vec3 start = run.bot().position();
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 2, 0, 0, false));
        run.ticks(1, () -> run.mover().fly(0, -0.5, 0, false));
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 2, 0, 0, false));
        run.note("Low flight went %.1f blocks", run.bot().position().x - start.x);
        run.expectNoSetback();
        run.expectAgreement();
    }

    // The server knows nothing of the flight. To it this is a player on foot who sneaks over an edge.
    private static void sneakOffLedge(Run run) {
        run.stage().layLedge(LEDGE_LENGTH);
        run.ticks(4, () -> run.mover().fly(0, 0.35, 0, false));
        run.ticks(LEDGE_LENGTH / 2, () -> run.mover().fly(FLY_ACROSS, 0, 0, false));
        sneak(run);
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 1.7, -0.02, 0, false));
        run.expectNoSetback();
        run.expectAgreement();
    }

    // The bars are thin enough for one step to begin before them and end behind them.
    private static void sneakThroughBars(Run run) {
        run.stage().layBars(BARS_AT);
        Vec3 start = run.serverPosition();
        sneak(run);
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 1.7, 0, 0, false));
        double went = run.serverPosition().x - start.x;
        run.note("The server let the player %.1f blocks along with bars at %d", went, BARS_AT);
        run.expect(went < BARS_AT, "The player got through the bars");
    }

    private static void sneak(Run run) {
        run.bot().send(new ServerboundPlayerInputPacket(new Input(false, false, false, false, false, true, false)));
    }

    // A stall on the server or on the line holds moves up and the server then handles them all
    // in one tick. Its own speed check counts blocks a tick and would throw the player back.
    // That check only counts strictly once it has seen the player hold still.
    private static void lateMoves(Run run) {
        Bot bot = run.bot();
        run.ticks(10, () -> run.mover().fly(0, FLY_UP, 0, false));
        run.ticks(REST_TICKS, () -> run.mover().fly(0, 0, 0, false));
        run.ticks(REST_TICKS, () -> run.mover().fly(FLY_ACROSS * 2, 0, 0, false));
        for (int stall = 0; stall < STALLS; stall++) {
            run.ticks(STALL_TICKS, () -> { });
            synchronized (bot) {
                for (int late = 0; late < STALL_TICKS; late++) {
                    bot.moveTo(bot.position().add(FLY_ACROSS * 2, 0, 0));
                    bot.sendPosition(false);
                    bot.endTick();
                }
            }
            run.ticks(REST_TICKS, () -> run.mover().fly(FLY_ACROSS * 2, 0, 0, false));
        }
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void fastFlight(Run run) {
        run.ticks(10, () -> run.mover().fly(0, FLY_UP, 0, false));
        Vec3 start = run.serverPosition();
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 5, 0, 0, false));
        stopped(run, "across", run.serverPosition().x - start.x, FLY_ACROSS * 5 * RUN_TICKS, FLYING * RUN_TICKS);
    }

    // A game says where it stands as it answers a teleport and the server moves the player there.
    // A cheat that answers every setback from eight blocks further on must not get on that way.
    private static void setbackSurf(Run run) {
        run.ticks(10, () -> run.mover().fly(0, FLY_UP, 0, false));
        Vec3 start = run.serverPosition();
        run.bot().answerTeleportsFrom(new Vec3(8, 0, 0));
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS * 5, 0, 0, false));
        stopped(run, "across", run.serverPosition().x - start.x, FLY_ACROSS * 5 * RUN_TICKS, FLYING * RUN_TICKS);
    }

    private static void fastClimb(Run run, boolean claimGround) {
        Vec3 start = run.serverPosition();
        run.ticks(40, () -> run.mover().fly(0, 1.5, 0, claimGround));
        stopped(run, "up", run.serverPosition().y - start.y, 1.5 * 40, CLIMBING * 40);
    }

    private static void fastRun(Run run) {
        sprinting(run);
        Vec3 start = run.serverPosition();
        run.ticks(40, () -> run.mover().fly(SPRINT * 5, 0, 0, true));
        stopped(run, "across", run.serverPosition().x - start.x, SPRINT * 5 * 40, ON_FOOT * 40);
    }

    // Every move is an honest one. There are only four times as many of them in a second. The
    // timer check gives a second of leeway and is measured once that is spent. Such a game is
    // not held to the honest pace. It is held to the speed the plugin allows on foot.
    private static void timer(Run run) {
        sprinting(run);
        long tick = Run.TICK_NANOS / TIMER_PACE;
        int ticks = 20 * TIMER_SECONDS;
        run.ticks(20 * TIMER_PACE, tick, () -> run.mover().walk(true, false));
        Vec3 start = run.serverPosition();
        run.ticks(ticks * TIMER_PACE, tick, () -> run.mover().walk(true, false));
        stopped(run, "along", run.serverPosition().x - start.x, SPRINT * ticks * TIMER_PACE, ON_FOOT * ticks);
    }

    // A walk at twice the pace of the game covers ground as fast as the plugin lets anyone run.
    // That is put up with like any other cheat below the limits.
    private static void toleratedTimer(Run run) {
        long tick = Run.TICK_NANOS / 2;
        int ticks = 20 * TIMER_SECONDS * 2;
        run.ticks(40, tick, () -> run.mover().walk(true, false));
        Vec3 start = run.serverPosition();
        run.ticks(ticks, tick, () -> run.mover().walk(true, false));
        run.ticks(REST_TICKS, () -> run.mover().walk(false, false));
        double went = run.serverPosition().x - start.x;
        run.note("A walk at twice its pace went %.1f blocks", went);
        run.expect(went > WALK * ticks * 0.9, "The server only let a walk at twice its pace %.1f blocks along", went);
        run.expectNoSetback();
        run.expectAgreement();
    }

    private static void fastGlide(Run run) {
        takeWing(run, 90);
        Vec3 start = run.serverPosition();
        run.ticks(30, () -> run.mover().fly(ROCKET * 3, 0, 0, false));
        stopped(run, "across", run.serverPosition().x - start.x, ROCKET * 3 * 30, GLIDING * 30);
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

    private static void groundedFlight(Run run) {
        double ground = run.serverPosition().y;
        aloft(run, HOVER_HEIGHT);
        run.stage().enforceFlight(true);
        run.ticks(RUN_TICKS, () -> run.mover().fly(FLY_ACROSS, 0, 0, false));
        landed(run, ground);
    }

    private static void groundedHover(Run run) {
        double ground = run.serverPosition().y;
        aloft(run, HOVER_HEIGHT);
        run.stage().enforceFlight(true);
        run.ticks(RUN_TICKS, () -> run.mover().fly(0, 0, 0, false));
        landed(run, ground);
    }

    private static void landed(Run run, double ground) {
        double above = run.serverPosition().y - ground;
        run.note("The flight ended %.1f blocks above the ground", above);
        run.expect(above < 2, "The player was still %.1f blocks up", above);
        run.expectAgreement();
        run.expectConnected();
    }

    private static void enforcedFall(Run run) {
        run.stage().enforceFlight(true);
        sprinting(run);
        run.ticks(RUN_TICKS, () -> run.mover().walk(true, true));
        run.ticks(REST_TICKS, () -> run.mover().walk(false, false));
        run.expectNoSetback();
        fall(run);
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

    // The server kicks a client whose second position comes before its tick has ended. Every
    // tick here sends one a step past the first. The server must take the first and never see
    // the second.
    private static void secondPosition(Run run) {
        Bot bot = run.bot();
        Vec3 start = run.serverPosition();
        run.ticks(RUN_TICKS, () -> {
            synchronized (bot) {
                Vec3 at = bot.position().add(WALK, 0, 0);
                bot.moveTo(at);
                bot.sendPosition(true);
                bot.sendPositionAt(at.x + WALK, at.y, at.z, true);
                bot.endTick();
            }
        });
        double went = run.serverPosition().x - start.x;
        run.note("The server took the player %.1f blocks along", went);
        run.expect(went > 10, "The server only took the player %.1f blocks along", went);
        run.expectConnected();
        run.expectNoSetback();
        run.expectAgreement();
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
        openWings(run);
        run.until("the server to open the wings", 40, run.stage()::gliding, () -> run.mover().walk(false, false));
    }

    private static void openWings(Run run) {
        run.bot().send(new ServerboundPlayerCommandPacket(run.stage().handle(),
            ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
    }

    // A cheat counts as stopped when the server let it no further than the config allows.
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
