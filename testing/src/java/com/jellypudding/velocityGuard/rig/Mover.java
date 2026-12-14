package com.jellypudding.velocityGuard.rig;

import net.minecraft.world.phys.Vec3;

// Moves a bot one tick at a time and sends where it ended up. The honest moves follow the
// game's own movement code on flat ground. The numbers are the ones LivingEntity uses.
final class Mover {

    private static final double GRAVITY = 0.08;
    private static final double VERTICAL_DRAG = 0.98F;
    private static final double AIR_DRAG = 0.91F;
    private static final double GROUND_DRAG = 0.6F * 0.91F;
    private static final double WALK_SPEED = 0.1F;
    private static final double SPRINT_FACTOR = 1.3;
    private static final double AIR_SPEED = 0.02F;
    private static final double AIR_SPEED_SPRINTING = 0.025999999F;
    private static final double INPUT = 0.98F;
    private static final double JUMP = 0.42F;
    private static final double SPRINT_JUMP_PUSH = 0.2;
    private static final int JUMP_DELAY = 10;
    private static final double REST = 0.003;

    private static final double GLIDE_DRAG = 0.99F;
    private static final double ROCKET_PULL = 1.5;

    private final Bot bot;
    private final double floor;
    private boolean onGround;
    private boolean sprinting;
    private boolean riding;
    private double speedFactor = 1;
    private int jumpDelay;

    Mover(Bot bot, double floor) {
        this.bot = bot;
        this.floor = floor;
        this.onGround = bot.position().y <= floor;
    }

    void sprinting(boolean sprinting) {
        this.sprinting = sprinting;
    }

    // What a Speed effect does to the walking speed.
    void speedFactor(double factor) {
        this.speedFactor = factor;
    }

    boolean onGround() {
        return onGround;
    }

    // One tick of a player on foot. The same code carries a jump and a fall and a shove.
    void walk(boolean forward, boolean jump) {
        synchronized (bot) {
            Vec3 velocity = bot.velocity();
            double vx = rested(velocity.x);
            double vy = rested(velocity.y);
            double vz = rested(velocity.z);
            double sin = Math.sin(Math.toRadians(bot.yaw()));
            double cos = Math.cos(Math.toRadians(bot.yaw()));

            if (jumpDelay > 0) {
                jumpDelay--;
            }
            if (jump && onGround && jumpDelay == 0) {
                vy = JUMP;
                if (sprinting) {
                    vx -= sin * SPRINT_JUMP_PUSH;
                    vz += cos * SPRINT_JUMP_PUSH;
                }
                jumpDelay = JUMP_DELAY;
            }

            // The drag of a tick is that of the ground the tick began on.
            double drag = onGround ? GROUND_DRAG : AIR_DRAG;
            if (forward) {
                double push = INPUT * (onGround ? WALK_SPEED * speedFactor * (sprinting ? SPRINT_FACTOR : 1)
                    : sprinting ? AIR_SPEED_SPRINTING : AIR_SPEED);
                vx -= sin * push;
                vz += cos * push;
            }

            Vec3 at = bot.position();
            double y = at.y + vy;
            onGround = y <= floor;
            if (onGround) {
                y = floor;
                vy = 0;
            }
            bot.moveTo(new Vec3(at.x + vx, y, at.z + vz));
            bot.setVelocity(new Vec3(vx * drag, (vy - GRAVITY) * VERTICAL_DRAG, vz * drag));
            send();
        }
    }

    // One tick of a cheat. The step is taken whatever the game would allow.
    void fly(double dx, double dy, double dz, boolean claimGround) {
        synchronized (bot) {
            Vec3 at = bot.position();
            bot.moveTo(new Vec3(at.x + dx, Math.max(floor, at.y + dy), at.z + dz));
            bot.setVelocity(Vec3.ZERO);
            onGround = claimGround;
            send();
        }
    }

    // One tick on wings. A rocket pulls the player along the way it looks.
    void glide(boolean rocket) {
        synchronized (bot) {
            double lean = Math.toRadians(bot.pitch());
            double turn = Math.toRadians(bot.yaw());
            Vec3 look = new Vec3(-Math.sin(turn) * Math.cos(lean), -Math.sin(lean), Math.cos(turn) * Math.cos(lean));
            Vec3 movement = bot.velocity();
            if (rocket) {
                movement = movement.add(
                    look.x * 0.1 + (look.x * ROCKET_PULL - movement.x) * 0.5,
                    look.y * 0.1 + (look.y * ROCKET_PULL - movement.y) * 0.5,
                    look.z * 0.1 + (look.z * ROCKET_PULL - movement.z) * 0.5);
            }

            double lookAcross = Math.sqrt(look.x * look.x + look.z * look.z);
            double moveAcross = movement.horizontalDistance();
            double lift = Math.cos(lean) * Math.cos(lean);
            movement = movement.add(0, GRAVITY * (-1 + lift * 0.75), 0);
            if (movement.y < 0 && lookAcross > 0) {
                double convert = movement.y * -0.1 * lift;
                movement = movement.add(look.x * convert / lookAcross, convert, look.z * convert / lookAcross);
            }
            if (lean < 0 && lookAcross > 0) {
                double convert = moveAcross * -Math.sin(lean) * 0.04;
                movement = movement.add(-look.x * convert / lookAcross, convert * 3.2, -look.z * convert / lookAcross);
            }
            if (lookAcross > 0) {
                movement = movement.add((look.x / lookAcross * moveAcross - movement.x) * 0.1, 0,
                    (look.z / lookAcross * moveAcross - movement.z) * 0.1);
            }
            movement = movement.multiply(GLIDE_DRAG, VERTICAL_DRAG, GLIDE_DRAG);

            Vec3 at = bot.position();
            onGround = at.y + movement.y <= floor;
            bot.moveTo(new Vec3(at.x + movement.x, Math.max(floor, at.y + movement.y), at.z + movement.z));
            bot.setVelocity(movement);
            send();
        }
    }

    // From here on the bot steers a boat and the position it holds is the boat's.
    void board() {
        riding = true;
    }

    // One tick at the helm. The boat goes where it is steered whatever a real one could do.
    void ride(double dx) {
        synchronized (bot) {
            bot.moveTo(bot.position().add(dx, 0, 0));
            bot.sendVehiclePosition(true);
            bot.endTick();
        }
    }

    // A tick in which nothing moves. A game at the helm still says where its boat is.
    void stand() {
        if (riding) {
            ride(0);
        } else {
            bot.endTick();
        }
    }

    private void send() {
        bot.sendPosition(onGround);
        bot.endTick();
    }

    private static double rested(double speed) {
        return Math.abs(speed) < REST ? 0 : speed;
    }
}
