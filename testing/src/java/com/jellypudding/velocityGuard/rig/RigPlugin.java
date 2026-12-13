package com.jellypudding.velocityGuard.rig;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Level;

// Plays every case against the server it is loaded on and then stops that server. Each case gets
// a client and a strip of ground of its own and they all play at once.
public final class RigPlugin extends JavaPlugin {

    private static final int START_TICKS = 40;
    private static final int AT_ONCE = 16;
    private static final int NAME_LIMIT = 16;

    @Override
    public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Thread rig = new Thread(this::play, "Rig");
            rig.setDaemon(true);
            rig.start();
        }, START_TICKS);
    }

    private void play() {
        Path out = Path.of(System.getProperty("rig.out", "rig-results"));
        List<Report.Outcome> outcomes = new ArrayList<>();
        String broke = null;
        try {
            outcomes.addAll(playAll(wanted(System.getProperty("rig.filter", ""))));
        } catch (Exception | LinkageError e) {
            getLogger().log(Level.SEVERE, "The rig broke", e);
            broke = "The rig broke. " + e;
        }
        try {
            Report.write(out, outcomes, broke);
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "The results could not be written to " + out, e);
        }
        Bukkit.getScheduler().runTask(this, Bukkit::shutdown);
    }

    // A filter is a list of words split by commas. A case is wanted when its name holds one.
    private static List<Case> wanted(String filter) {
        List<String> words = Arrays.stream(filter.toLowerCase(Locale.ROOT).split(","))
            .map(String::trim).filter(word -> !word.isEmpty()).toList();
        return Cases.all().stream()
            .filter(each -> words.isEmpty() || words.stream().anyMatch(each.name().toLowerCase(Locale.ROOT)::contains))
            .toList();
    }

    private List<Report.Outcome> playAll(List<Case> cases) throws Exception {
        int port = Integer.getInteger("rig.port", Bukkit.getPort());
        ExecutorService players = Executors.newFixedThreadPool(AT_ONCE, work -> {
            Thread thread = new Thread(work, "Rig case");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Future<Report.Outcome>> playing = new ArrayList<>();
            for (int index = 0; index < cases.size(); index++) {
                Case each = cases.get(index);
                int lane = index + 1;
                playing.add(players.submit(() -> playOne(each, lane, port)));
            }
            List<Report.Outcome> outcomes = new ArrayList<>();
            for (Future<Report.Outcome> each : playing) {
                outcomes.add(each.get());
            }
            return outcomes;
        } finally {
            players.shutdownNow();
        }
    }

    private Report.Outcome playOne(Case each, int lane, int port) {
        long began = System.nanoTime();
        List<String> notes = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        Bot bot = null;
        try {
            String name = "Rig" + lane;
            bot = Bot.join(name.substring(0, Math.min(name.length(), NAME_LIMIT)), port);
            Stage stage = new Stage(this, bot.name(), lane);
            Run run = new Run(bot, stage);
            notes = run.notes();
            failures = run.failures();
            run.place(stage.home());
            each.body().play(run);
        } catch (Exception | LinkageError e) {
            getLogger().log(Level.WARNING, "The case " + each.name() + " broke", e);
            failures.add(e instanceof RigFailure ? e.getMessage() : "The case broke. " + e);
            if (bot != null && !bot.connected()) {
                failures.add("The client lost the server. " + bot.lostReason());
            }
        } finally {
            if (bot != null) {
                bot.leave();
            }
        }
        double seconds = (System.nanoTime() - began) / 1.0E9;
        getLogger().info((failures.isEmpty() ? "PASSED  " : "FAILED  ") + each.name());
        return new Report.Outcome(each.name(), seconds, notes, failures);
    }
}
