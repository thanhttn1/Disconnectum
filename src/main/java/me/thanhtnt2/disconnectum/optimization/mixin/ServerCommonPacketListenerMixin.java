package me.thanhtnt2.disconnectum.optimization.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import me.thanhtnt2.disconnectum.optimization.network.KeepAliveChallengeRing;
import me.thanhtnt2.disconnectum.optimization.network.KeepAliveGuard;
import me.thanhtnt2.disconnectum.optimization.network.StallHeartbeatService;
import net.minecraft.Util;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;

@Mixin(value = ServerCommonPacketListenerImpl.class, priority = 1100)
public abstract class ServerCommonPacketListenerMixin implements StallHeartbeatService.ManagedListener {

    @Shadow
    @Final
    protected MinecraftServer server;

    @Shadow
    @Final
    protected Connection connection;

    @Shadow
    private long keepAliveTime;

    @Shadow
    private boolean keepAlivePending;

    @Shadow
    private long keepAliveChallenge;

    @Shadow
    private long closedListenerTime;

    @Shadow
    private boolean closed;

    @Shadow
    private int latency;

    @Shadow
    protected abstract boolean isSingleplayerOwner();

    @Unique
    private KeepAliveChallengeRing disconnectum$ring;

    @Unique
    private volatile boolean disconnectum$closed;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void disconnectum$init(MinecraftServer server, Connection connection,
                                   CommonListenerCookie cookie, CallbackInfo ci) {
        int initialLatency = cookie != null ? cookie.latency() : 0;
        this.disconnectum$ring = new KeepAliveChallengeRing(Util.getMillis(), initialLatency);
        // do not call isSingleplayerOwner() here; subclass player/profile fields are still null in super()
        StallHeartbeatService.register(connection, (ServerCommonPacketListenerImpl) (Object) this);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void disconnectum$onClose(CallbackInfo ci) {
        this.disconnectum$closed = true;
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void disconnectum$onDisconnect(DisconnectionDetails details, CallbackInfo ci) {
        this.disconnectum$closed = true;
        StallHeartbeatService.unregister(this.connection, (ServerCommonPacketListenerImpl) (Object) this);
    }

    // runs on netty io thread without server lock; ring synchronizes access and keeps rtt separate from grace
    @Inject(method = "handleKeepAlive", at = @At("HEAD"), cancellable = true)
    private void disconnectum$handleKeepAlive(ServerboundKeepAlivePacket packet, CallbackInfo ci) {
        KeepAliveChallengeRing ring = this.disconnectum$ring;
        if (ring == null) {
            return;
        }
        long now = Util.getMillis();
        KeepAliveChallengeRing.MatchResult result = ring.matchReply(packet.getId(), now);
        if (result.matched()) {
            this.latency = result.updatedLatencyMillis();
            this.keepAlivePending = result.vanillaStillPending();
            ci.cancel();
            return;
        }
        if (ring.consumeEvictedHeartbeatReply(packet.getId(), now)) {
            ci.cancel();
        }
    }

    @Inject(method = "handlePong", at = @At("HEAD"))
    private void disconnectum$handlePong(ServerboundPongPacket packet, CallbackInfo ci) {
        KeepAliveChallengeRing ring = this.disconnectum$ring;
        if (ring != null && packet.getId() == StallHeartbeatService.HEARTBEAT_PING_ID) {
            ring.recordInboundActivity(Util.getMillis());
        }
    }

    @Inject(method = "keepConnectionAlive", at = @At("HEAD"))
    private void disconnectum$syncPendingBeforeCheck(CallbackInfo ci) {
        KeepAliveGuard.recordHookCall();
        KeepAliveChallengeRing ring = this.disconnectum$ring;
        // heal stale non-volatile keepAlivePending cleared by netty io thread before vanilla inspects it
        if (ring != null && this.keepAlivePending && ring.hasTrackedChallenge() && !ring.hasVanillaPending()) {
            this.keepAlivePending = false;
            this.latency = ring.latencyMillis();
        }
    }

    @Inject(
            method = "keepConnectionAlive",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/network/ServerCommonPacketListenerImpl;send(Lnet/minecraft/network/protocol/Packet;)V"
            )
    )
    private void disconnectum$recordChallengeBeforeSend(CallbackInfo ci) {
        KeepAliveChallengeRing ring = this.disconnectum$ring;
        if (ring != null) {
            ring.recordChallenge(this.keepAliveChallenge, this.keepAliveTime);
        }
    }

    @Inject(
            method = "keepConnectionAlive",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/network/ServerCommonPacketListenerImpl;disconnect(Lnet/minecraft/network/chat/Component;)V"
            ),
            cancellable = true
    )
    private void disconnectum$guardTimeoutDisconnect(CallbackInfo ci) {
        KeepAliveChallengeRing ring = this.disconnectum$ring;
        if (ring == null) {
            return;
        }
        if (ring.hasTrackedChallenge() && !ring.hasVanillaPending()) {
            this.keepAlivePending = false;
            this.latency = ring.latencyMillis();
            this.server.getProfiler().pop();
            ci.cancel();
            return;
        }
        long now = Util.getMillis();
        long waitMillis = Math.max(0L, now - ring.lastChallengeSentMillis());
        if (KeepAliveGuard.shouldForgiveKeepAlive(this.isSingleplayerOwner(), waitMillis, ring, now)) {
            // vanilla pushed "keepAlive" before the timeout branch; pop before cancelling
            this.server.getProfiler().pop();
            ci.cancel();
        }
    }

    @Inject(
            method = "checkIfClosed",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/network/ServerCommonPacketListenerImpl;disconnect(Lnet/minecraft/network/chat/Component;)V"
            ),
            cancellable = true
    )
    private void disconnectum$guardClosedTimeout(long time, CallbackInfoReturnable<Boolean> cir) {
        KeepAliveChallengeRing ring = this.disconnectum$ring;
        if (ring == null) {
            return;
        }
        long waitMillis = Math.max(0L, time - this.closedListenerTime);
        if (KeepAliveGuard.shouldForgiveClosedTimeout(this.isSingleplayerOwner(), waitMillis, ring, time)) {
            cir.setReturnValue(false);
        }
    }

    @Override
    public KeepAliveChallengeRing disconnectum$challengeRing() {
        return this.disconnectum$ring;
    }

    @Override
    public boolean disconnectum$isListenerClosed() {
        return this.disconnectum$closed || this.closed;
    }

    @Override
    public boolean disconnectum$isSingleplayerOwnerSafe() {
        try {
            return this.isSingleplayerOwner();
        } catch (NullPointerException ignored) {
            return false;
        }
    }

    @Override
    public Connection disconnectum$connection() {
        return this.connection;
    }
}
