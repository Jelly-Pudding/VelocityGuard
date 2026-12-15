package com.jellypudding.velocityGuard.api;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

// Fired after a player under flight enforcement was put on the ground for flying.
public class PlayerGroundedEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    public PlayerGroundedEvent(Player player) {
        super(player);
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
