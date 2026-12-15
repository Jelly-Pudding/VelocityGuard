package com.jellypudding.velocityGuard.listeners;

import com.jellypudding.velocityGuard.VelocityGuard;
import io.papermc.paper.event.player.PlayerFailMoveEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

// The server has a speed check of its own that counts the blocks moved in one server tick.
// Moves that pile up behind a stall trip it and the player is thrown back. A move the plugin
// has already passed stands.
public class FailedMoveListener implements Listener {

    private final VelocityGuard plugin;

    public FailedMoveListener(VelocityGuard plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onFailedMove(PlayerFailMoveEvent event) {
        if (event.getFailReason() == PlayerFailMoveEvent.FailReason.MOVED_TOO_QUICKLY
                && plugin.getMovementChecker().hasPassed(event.getPlayer(), event.getTo())) {
            event.setAllowed(true);
        }
    }
}
