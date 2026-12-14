package com.jellypudding.velocityGuard.rig;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import net.minecraft.SharedConstants;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.PacketBundlePacker;
import net.minecraft.network.PacketBundleUnpacker;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.UnconfiguredPipelineHandler;
import net.minecraft.network.protocol.BundlerInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.network.protocol.game.ClientboundAddEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.handshake.ClientIntent;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.EventLoopGroupHolder;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

// A client with no game behind it. It logs in over a real socket with the server's own packet
// classes and from then on does only what a case tells it to. What it holds is what a game
// would hold: where it is and how fast it moves and what the server last told it.
final class Bot {

    private static final String HOST = "127.0.0.1";
    private static final int JOIN_SECONDS = 30;
    // A game is busy loading the world when it is first placed and answers a little later.
    private static final int LOADING_MILLIS = 250;
    private static final float CHUNKS_PER_TICK = 20.0F;
    private static final Object DOOR = new Object();

    private final String name;
    private final Channel channel;
    private final CountDownLatch placed = new CountDownLatch(1);

    private volatile int entityId = -1;
    private volatile String lost;
    private volatile boolean answersPings = true;

    private Vec3 position = Vec3.ZERO;
    private Vec3 velocity = Vec3.ZERO;
    private float yaw;
    private float pitch;
    private int teleports;
    private Vec3 ahead = Vec3.ZERO;
    private ServerboundAcceptTeleportationPacket firstAnswer;

    private Bot(String name, Channel channel) {
        this.name = name;
        this.channel = channel;
    }

    // One client goes in at a time. A crowd at the door makes the server late with the first tick
    // of each of them and vanilla then takes their first answer for a move that is too quick.
    static Bot join(String name, int port) throws InterruptedException {
        synchronized (DOOR) {
            return enter(name, port);
        }
    }

    private static Bot enter(String name, int port) throws InterruptedException {
        EventLoopGroupHolder io = EventLoopGroupHolder.remote(false);
        Bot[] made = new Bot[1];
        Channel channel = new Bootstrap().group(io.eventLoopGroup()).channel(io.channelCls())
            .handler(new ChannelInitializer<Channel>() {
                @Override
                protected void initChannel(Channel ch) {
                    Connection.configureSerialization(ch.pipeline(), PacketFlow.CLIENTBOUND, false, null);
                    made[0] = new Bot(name, ch);
                    ch.pipeline().addLast(HandlerNames.PACKET_HANDLER, made[0].new Inbound());
                }
            }).connect(HOST, port).syncUninterruptibly().channel();
        Bot bot = made[0];

        bot.receive(LoginProtocols.CLIENTBOUND);
        bot.send(new ClientIntentionPacket(SharedConstants.getCurrentVersion().protocolVersion(), HOST, port,
            ClientIntent.LOGIN));
        bot.speak(LoginProtocols.SERVERBOUND);
        bot.send(new ServerboundHelloPacket(name, UUIDUtil.createOfflinePlayerUUID(name)));

        if (!bot.placed.await(JOIN_SECONDS, TimeUnit.SECONDS)) {
            throw new RigFailure(name + " was not let into the world. " + bot.lostReason());
        }
        return bot;
    }

    String name() {
        return name;
    }

    synchronized Vec3 position() {
        return position;
    }

    synchronized Vec3 velocity() {
        return velocity;
    }

    synchronized float yaw() {
        return yaw;
    }

    synchronized float pitch() {
        return pitch;
    }

    synchronized void moveTo(Vec3 to) {
        position = to;
    }

    synchronized void setVelocity(Vec3 to) {
        velocity = to;
    }

    synchronized void look(float yaw, float pitch) {
        this.yaw = yaw;
        this.pitch = pitch;
    }

    // How many times the server has put the client somewhere.
    synchronized int teleports() {
        return teleports;
    }

    boolean connected() {
        return channel.isActive() && lost == null;
    }

    String lostReason() {
        return lost == null ? "The server gave no reason" : lost;
    }

    void answerPings(boolean answer) {
        answersPings = answer;
    }

    // A cheat can take a teleport and say it now stands somewhere else.
    synchronized void answerTeleportsFrom(Vec3 ahead) {
        this.ahead = ahead;
    }

    void send(Packet<?> packet) {
        channel.writeAndFlush(packet).addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
    }

    synchronized void sendPosition(boolean onGround) {
        send(new ServerboundMovePlayerPacket.PosRot(position.x, position.y, position.z, yaw, pitch, onGround, false));
    }

    // A position a game would never hold. The client's own does not change.
    synchronized void sendPositionAt(double x, double y, double z, boolean onGround) {
        send(new ServerboundMovePlayerPacket.PosRot(x, y, z, yaw, pitch, onGround, false));
    }

    // Whoever steers a boat or a mount tells the server where that is and not where they are.
    synchronized void sendVehiclePosition(boolean onGround) {
        send(new ServerboundMoveVehiclePacket(PositionAndRotation.of(position, yaw, 0), onGround));
    }

    // The server takes one position a tick and wants to be told when the tick is over.
    void endTick() {
        send(ServerboundClientTickEndPacket.INSTANCE);
    }

    void leave() {
        channel.close().syncUninterruptibly();
    }

    private void receive(ProtocolInfo<?> protocol) {
        UnconfiguredPipelineHandler.InboundConfigurationTask task = UnconfiguredPipelineHandler.setupInboundProtocol(protocol);
        BundlerInfo bundler = protocol.bundlerInfo();
        if (bundler != null) {
            task = task.andThen(ctx -> ctx.pipeline().addAfter(HandlerNames.DECODER, HandlerNames.BUNDLER,
                new PacketBundlePacker(bundler)));
        }
        channel.writeAndFlush(task);
    }

    private void speak(ProtocolInfo<?> protocol) {
        UnconfiguredPipelineHandler.OutboundConfigurationTask task = UnconfiguredPipelineHandler.setupOutboundProtocol(protocol);
        BundlerInfo bundler = protocol.bundlerInfo();
        if (bundler != null) {
            task = task.andThen(ctx -> ctx.pipeline().addAfter(HandlerNames.ENCODER, HandlerNames.UNBUNDLER,
                new PacketBundleUnpacker(bundler)));
        }
        channel.writeAndFlush(task);
    }

    private void handle(Packet<?> packet) {
        switch (packet) {
            case ClientboundLoginFinishedPacket ignored -> {
                receive(ConfigurationProtocols.CLIENTBOUND);
                send(ServerboundLoginAcknowledgedPacket.INSTANCE);
                speak(ConfigurationProtocols.SERVERBOUND);
            }
            case ClientboundSelectKnownPacks packs -> send(new ServerboundSelectKnownPacks(packs.knownPacks()));
            case ClientboundFinishConfigurationPacket ignored -> {
                Function<io.netty.buffer.ByteBuf, RegistryFriendlyByteBuf> registries =
                    RegistryFriendlyByteBuf.decorator(MinecraftServer.getServer().registryAccess());
                receive(GameProtocols.CLIENTBOUND_TEMPLATE.bind(registries));
                send(ServerboundFinishConfigurationPacket.INSTANCE);
                speak(GameProtocols.SERVERBOUND_TEMPLATE.bind(registries, new GameProtocols.Context() {
                    @Override
                    public boolean hasInfiniteMaterials() {
                        return false;
                    }

                    @Override
                    public boolean canUseCommandBlocks() {
                        return false;
                    }
                }));
            }
            case ClientboundLoginPacket login -> entityId = login.playerId();
            case ClientboundKeepAlivePacket alive -> send(new ServerboundKeepAlivePacket(alive.getId()));
            case ClientboundPingPacket ping -> {
                if (answersPings) {
                    send(new ServerboundPongPacket(ping.getId()));
                }
            }
            case ClientboundBundlePacket bundle -> bundle.subPackets().forEach(this::handle);
            case ClientboundPlayerPositionPacket teleport -> take(teleport);
            case ClientboundMoveVehiclePacket correction -> takeVehicle(correction.movingTo().position());
            case ClientboundSetEntityMotionPacket motion -> {
                if (motion.id() == entityId) {
                    setVelocity(motion.movement());
                }
            }
            case ClientboundAddEntityMotionPacket motion -> {
                if (motion.id() == entityId) {
                    setVelocity(velocity().add(motion.impulse()));
                }
            }
            case ClientboundChunkBatchFinishedPacket ignored -> send(new ServerboundChunkBatchReceivedPacket(CHUNKS_PER_TICK));
            case ClientboundLoginDisconnectPacket kick -> lost = kick.reason().getString();
            case ClientboundDisconnectPacket kick -> lost = kick.reason().getString();
            default -> {
            }
        }
    }

    // What a game does with a teleport. It goes where it is told and says that it did.
    private synchronized void take(ClientboundPlayerPositionPacket teleport) {
        PositionMoveRotation now = PositionMoveRotation.calculateAbsolute(
            new PositionMoveRotation(position, velocity, yaw, pitch), teleport.change(), teleport.relatives());
        position = now.position().add(ahead);
        velocity = now.deltaMovement();
        yaw = now.yRot();
        pitch = now.xRot();
        teleports++;
        ServerboundAcceptTeleportationPacket answer =
            new ServerboundAcceptTeleportationPacket(teleport.id(), position.x, position.y, position.z, yaw, pitch);
        if (placed.getCount() == 0) {
            send(answer);
        } else if (firstAnswer == null) {
            firstAnswer = answer;
            channel.eventLoop().schedule(this::finishLoading, LOADING_MILLIS, TimeUnit.MILLISECONDS);
        } else {
            firstAnswer = answer;
        }
    }

    // What a game does when the server puts its boat back. It moves the boat and says where it now is.
    private synchronized void takeVehicle(Vec3 at) {
        position = at;
        teleports++;
        sendVehiclePosition(true);
    }

    private synchronized void finishLoading() {
        send(firstAnswer);
        send(new ServerboundPlayerLoadedPacket());
        placed.countDown();
    }

    private final class Inbound extends SimpleChannelInboundHandler<Packet<?>> {

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Packet<?> packet) {
            handle(packet);
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            if (lost == null) {
                lost = "The line to the server closed";
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            if (lost == null) {
                lost = "The client broke on " + cause;
            }
            ctx.close();
        }
    }
}
