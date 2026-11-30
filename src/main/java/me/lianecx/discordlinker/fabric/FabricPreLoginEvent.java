package me.lianecx.discordlinker.fabric;

import me.lianecx.discordlinker.common.abstraction.LinkerOfflinePlayer;
import me.lianecx.discordlinker.common.events.JoinRequirementEvaluator;
import me.lianecx.discordlinker.common.events.JoinRequirementMessages;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
//~ if <1.19 'Component' -> 'TextComponent'
import net.minecraft.network.chat.Component;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static me.lianecx.discordlinker.common.DiscordLinkerCommon.getServer;

public final class FabricPreLoginEvent {

    private static volatile boolean registered = false;

    private FabricPreLoginEvent() {}

    public static void register() {
        if(registered) return;

        ServerLoginConnectionEvents.QUERY_START.register((handler, server, sender, synchronizer) -> onQueryStart(handler, server, synchronizer));

        registered = true;
    }

    private static void onQueryStart(ServerLoginPacketListenerImpl handler, MinecraftServer server, ServerLoginNetworking.LoginSynchronizer synchronizer) {
        // getUserName() is meant for logging and never returns the plain name:
        // <=1.20.1: "<GameProfile toString> (/<ip>:<port>)", >=1.20.2: "<name> (/<ip>:<port>)".
        // The port changes on every connection, so the raw string must never be used as the username
        // (it would produce a different offline UUID for every join).
        String handlerUserName = handler.getUserName();
        String username = extractUsername(handlerUserName);
        if(username == null || username.isEmpty() || username.startsWith("/")) {
            disconnect(handler, JoinRequirementMessages.IDENTITY_CHECK_FAILED);
            return;
        }

        String uuid = extractUUID(handlerUserName);
        if(uuid == null) {
            LinkerOfflinePlayer offlinePlayer = getServer().getOfflinePlayer(username);
            uuid = offlinePlayer != null ? offlinePlayer.getUUID() : LinkerOfflinePlayer.offlineUuid(username);
        }

        CompletableFuture<Void> waitFuture = new CompletableFuture<>();
        synchronizer.waitFor(waitFuture);

        try {
            JoinRequirementEvaluator.evaluate(uuid, username, result -> {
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

    private static String extractUsername(String handlerUserName) {
        if(handlerUserName == null) return null;

        // GameProfile string: "com.mojang.authlib.GameProfile@<hash>[id=<uuid>,name=<username>,...] (/<ip>:<port>)"
        int nameIndex = handlerUserName.indexOf("name=");
        if(nameIndex != -1) {
            int commaIndex = handlerUserName.indexOf(",", nameIndex);
            if(commaIndex == -1) return null;
            return handlerUserName.substring(nameIndex + 5, commaIndex);
        }

        // Plain name: "<username> (/<ip>:<port>)" (usernames cannot contain spaces)
        int spaceIndex = handlerUserName.indexOf(' ');
        return spaceIndex == -1 ? handlerUserName : handlerUserName.substring(0, spaceIndex);
    }

    private static String extractUUID(String handlerUserName) {
        // Only available in the GameProfile string format; id is "null" before the offline profile is created
        int idIndex = handlerUserName.indexOf("[id=");
        if(idIndex == -1) return null;
        int commaIndex = handlerUserName.indexOf(",", idIndex);
        if(commaIndex == -1) return null;
        try {
            return UUID.fromString(handlerUserName.substring(idIndex + 4, commaIndex)).toString();
        }
        catch(IllegalArgumentException e) {
            return null;
        }
    }

    private static void disconnect(ServerLoginPacketListenerImpl handler, String reason) {
        //~ if <1.19 'Component.literal' -> 'new TextComponent'
        handler.disconnect(Component.literal(reason));
    }
}
