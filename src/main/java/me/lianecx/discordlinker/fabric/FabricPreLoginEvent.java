package me.lianecx.discordlinker.fabric;

import com.mojang.authlib.GameProfile;
import me.lianecx.discordlinker.common.abstraction.LinkerOfflinePlayer;
import me.lianecx.discordlinker.common.events.JoinRequirementEvaluator;
import me.lianecx.discordlinker.common.events.JoinRequirementMessages;
import me.lianecx.discordlinker.fabric.mixin.ServerLoginPacketListenerAccessor;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
//~ if <1.19 'Component' -> 'TextComponent'
import net.minecraft.network.chat.Component;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class FabricPreLoginEvent {

    private static volatile boolean registered = false;

    private FabricPreLoginEvent() {}

    public static void register() {
        if(registered) return;

        ServerLoginConnectionEvents.QUERY_START.register((handler, server, sender, synchronizer) -> onQueryStart(handler, server, synchronizer));

        registered = true;
    }

    private static void onQueryStart(ServerLoginPacketListenerImpl handler, MinecraftServer server, ServerLoginNetworking.LoginSynchronizer synchronizer) {
        GameProfile profile = ((ServerLoginPacketListenerAccessor) handler).discordlinker$getProfile();
        if(profile == null) {
            disconnect(handler, JoinRequirementMessages.IDENTITY_CHECK_FAILED);
            return;
        }

        //~ if >1.21.1 '.getName()' -> '.name()' {
        String username = profile.getName();
        //~ if >1.21.1 'getId()' -> 'id()'
        UUID rawUuid = profile.getId();
        //~ }
        if(username == null || username.isEmpty()) {
            disconnect(handler, JoinRequirementMessages.IDENTITY_CHECK_FAILED);
            return;
        }
        // Offline mode on <1.20.2: the offline profile (same UUID derivation) is only created after this event
        String uuid = rawUuid != null ? rawUuid.toString() : LinkerOfflinePlayer.offlineUuid(username);

        CompletableFuture<Void> waitFuture = new CompletableFuture<>();
        synchronizer.waitFor(waitFuture);

        try {
            JoinRequirementEvaluator.evaluateAtLogin(uuid, username, result -> {
                try {
                    if(!result.isAllowed()) disconnect(handler, result.getDenyReason());
                }
                finally {
                    waitFuture.complete(null);
                }
            });
        }
        catch(Exception e) {
            disconnect(handler, JoinRequirementMessages.ROLE_CHECK_ERROR);
            waitFuture.complete(null);
        }
    }

    private static void disconnect(ServerLoginPacketListenerImpl handler, String reason) {
        //~ if <1.19 'Component.literal' -> 'new TextComponent'
        handler.disconnect(Component.literal(reason));
    }
}
