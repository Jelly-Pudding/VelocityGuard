package com.jellypudding.velocityGuard.listeners;

import com.jellypudding.velocityGuard.VelocityGuard;
import io.papermc.paper.event.player.PlayerFailMoveEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

// The server has a speed check of its own that counts the blocks moved in one server tick.
// Moves that pile up behind a stall trip it and the player is thrown back. A move the plugin
// has already passed stands.
public class FailedMoveListener implements Listener {

    // A player who rests against a block touches it and does not collide with it.
    private static final double TOUCHING = 0.001;

    private final VelocityGuard plugin;

    public FailedMoveListener(VelocityGuard plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onFailedMove(PlayerFailMoveEvent event) {
        boolean overruled = switch (event.getFailReason()) {
            case MOVED_TOO_QUICKLY -> true;
            case MOVED_WRONGLY -> heldBackAtEdge(event);
            default -> false;
        };
        if (overruled && plugin.getMovementChecker().hasPassed(event.getPlayer(), event.getTo())) {
            event.setAllowed(true);
        }
    }

    // The server keeps a sneaking player from stepping over an edge. One who flies down holds the
    // same key and is thrown back at every ledge. A block in the way is another matter.
    private static boolean heldBackAtEdge(PlayerFailMoveEvent event) {
        Player player = event.getPlayer();
        Vector step = event.getTo().toVector().subtract(event.getFrom().toVector());
        if (!player.isSneaking() || step.getY() > 0.0) return false;

        // The game moves a player down first and then across.
        BoundingBox start = player.getBoundingBox()
                .shift(event.getFrom().toVector().subtract(player.getLocation().toVector()))
                .expand(-TOUCHING);
        BoundingBox down = start.clone().expandDirectional(0.0, step.getY(), 0.0);
        BoundingBox across = start.clone().shift(0.0, step.getY(), 0.0).expandDirectional(step.getX(), 0.0, step.getZ());
        return !player.getWorld().hasCollisionsIn(down) && !player.getWorld().hasCollisionsIn(across);
    }
}
