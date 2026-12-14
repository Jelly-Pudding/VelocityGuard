package com.jellypudding.velocityGuard.rig;

import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

// One case in play. It keeps the pace of a game and counts what the server did to the client.
final class Run {

    static final long TICK_NANOS = 50_000_000L;
    private static final int SETTLE_TICKS = 10;
    private static final int TELEPORT_TICKS = 100;
    private static final double AGREED = 0.1;

    private final Bot bot;
    private final Stage stage;
    private Mover mover;
    private final List<String> notes = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private int mark;

    Run(Bot bot, Stage stage) {
        this.bot = bot;
        this.stage = stage;
        this.mover = new Mover(bot, stage.floor());
    }

    Bot bot() {
        return bot;
    }

    Stage stage() {
        return stage;
    }

    Mover mover() {
        return mover;
    }

    List<String> notes() {
        return notes;
    }

    List<String> failures() {
        return failures;
    }

    void ticks(int count, Runnable each) {
        ticks(count, TICK_NANOS, each);
    }

    // A game that runs too fast has a shorter tick.
    void ticks(int count, long tickNanos, Runnable each) {
        long next = System.nanoTime();
        for (int tick = 0; tick < count; tick++) {
            each.run();
            next += tickNanos;
            LockSupport.parkNanos(next - System.nanoTime());
        }
    }

    // Plays ticks until something holds and fails with what it waited for.
    void until(String what, int limit, BooleanSupplier holds, Runnable each) {
        long next = System.nanoTime();
        for (int tick = 0; tick < limit; tick++) {
            if (holds.getAsBoolean()) {
                return;
            }
            each.run();
            next += TICK_NANOS;
            LockSupport.parkNanos(next - System.nanoTime());
        }
        if (!holds.getAsBoolean()) {
            throw new RigFailure("Waited " + limit + " ticks for " + what);
        }
    }

    // Has the server put the player somewhere and waits until both sides have taken it. Setbacks
    // are counted from here on.
    void place(Location at) {
        int before = bot.teleports();
        stage.place(at);
        until("the teleport to reach the client", TELEPORT_TICKS, () -> bot.teleports() > before, mover::stand);
        bot.look(Stage.EAST, 0);
        // The player may now stand somewhere else or hang in the air.
        mover = new Mover(bot, stage.floor());
        ticks(SETTLE_TICKS, mover::stand);
        countFromHere();
    }

    // Puts the player in a boat. The server teleports a player to its seat and the boat's place
    // is only taken once that has come in. From here on the mover steers the boat.
    void board() {
        int before = bot.teleports();
        Location boat = stage.board();
        until("the seat to reach the client", TELEPORT_TICKS, () -> bot.teleports() > before, mover::stand);
        bot.moveTo(new Vec3(boat.getX(), boat.getY(), boat.getZ()));
        mover.board();
        ticks(SETTLE_TICKS, mover::stand);
        countFromHere();
    }

    void countFromHere() {
        mark = bot.teleports();
    }

    int setbacks() {
        return bot.teleports() - mark;
    }

    Vec3 serverPosition() {
        Location at = stage.where();
        return new Vec3(at.getX(), at.getY(), at.getZ());
    }

    void note(String format, Object... values) {
        notes.add(String.format(Locale.ROOT, format, values));
    }

    void expect(boolean held, String otherwise, Object... values) {
        if (!held) {
            failures.add(String.format(Locale.ROOT, otherwise, values));
        }
    }

    void expectNoSetback() {
        expect(setbacks() == 0, "The player was set back %d times", setbacks());
    }

    void expectSetback() {
        expect(setbacks() > 0, "The player was never set back");
    }

    // The client and the server must hold the player in the same place once all is still.
    void expectAgreement() {
        ticks(SETTLE_TICKS, mover::stand);
        double apart = bot.position().distanceTo(serverPosition());
        expect(apart < AGREED, "The client and the server hold the player %.2f blocks apart", apart);
    }

    void expectConnected() {
        expect(bot.connected(), "The client lost the server. %s", bot.lostReason());
    }
}
