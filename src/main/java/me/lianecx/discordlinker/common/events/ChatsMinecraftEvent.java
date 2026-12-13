package me.lianecx.discordlinker.common.events;

import me.lianecx.discordlinker.common.ConnJson;
import me.lianecx.discordlinker.common.DiscordLinkerCommon;
import me.lianecx.discordlinker.common.abstraction.core.LinkerScheduler;
import me.lianecx.discordlinker.common.events.data.*;
import me.lianecx.discordlinker.common.util.MinecraftChatColor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static me.lianecx.discordlinker.common.DiscordLinkerCommon.*;

public class ChatsMinecraftEvent {

    private static final String CONSOLE_SENDER_NAME = "Server";
    private static final String COMMAND_BLOCK_SENDER_NAME = "CommandBlock";

    private static final Object CHAT_CONSOLE_LOCK = new Object();

    private static final StringBuilder chatConsoleBuffer = new StringBuilder();
    private static LinkerScheduler.LinkerSchedulerRepeatingTask chatConsoleFlushTask;
    private static int chatConsoleMaxChars = 2000;

    public static void handleServerStart(ServerStartEventData event) {
        sendChatAsync("", ConnJson.ChatChannel.ChatChannelType.START, null);
        sendStatsAsync(ConnJson.StatsChannel.StatsChannelEvent.ONLINE);
    }

    public static void handleServerStop(ServerStopEventData event) {
        // Wait briefly wait for acks so stop packets are not dropped before disconnect
        CompletableFuture<Void> closeChat = getClientManager().chatAwaitAck("", ConnJson.ChatChannel.ChatChannelType.CLOSE, null);
        CompletableFuture<Void> statsOffline = getClientManager().updateStatsChannelAwaitAck(ConnJson.StatsChannel.StatsChannelEvent.OFFLINE, 0);
        CompletableFuture<Void> statsMembers = getClientManager().updateStatsChannelAwaitAck(ConnJson.StatsChannel.StatsChannelEvent.MEMBERS, 0);

        try {
            CompletableFuture.allOf(closeChat, statsOffline, statsMembers).get(3, TimeUnit.SECONDS);
        }
        catch(Exception ignored) {}
    }

    public static void handleChat(ChatEventData event) {
        //Remove color codes
        String replacedMessage = MinecraftChatColor.stripColorCodes(event.message);
        sendChatAsync(replacedMessage, ConnJson.ChatChannel.ChatChannelType.CHAT, event.player.getName(), event.player.getUUID());
    }

    public static void handleJoin(PlayerJoinEventData event) {
        sendChatAsync(event.joinMessage, ConnJson.ChatChannel.ChatChannelType.JOIN, event.player.getName(), event.player.getUUID());
        sendMemberStats(null);
    }

    public static void handleQuit(PlayerQuitEventData event) {
        sendChatAsync(event.quitMessage, ConnJson.ChatChannel.ChatChannelType.QUIT, event.player.getName(), event.player.getUUID());
        sendMemberStats(event.player.getUUID());
    }

    public static void handleAdvancement(AdvancementEventData event) {
        //Dont process recipes
        if(event.advancementKey.startsWith("minecraft:recipes/")) return;
        sendChatAsync(event.advancementKey, ConnJson.ChatChannel.ChatChannelType.ADVANCEMENT, event.player.getName(), event.player.getUUID());
    }

    public static void handlePlayerDeath(PlayerDeathEventData event) {
        sendChatAsync(event.deathMessage, ConnJson.ChatChannel.ChatChannelType.DEATH, event.player.getName(), event.player.getUUID());
    }

    public static void handlePlayerCommand(PlayerCommandEventData event) {
        sendChatAsync(event.command, ConnJson.ChatChannel.ChatChannelType.PLAYER_COMMAND, event.player.getName(), event.player.getUUID());
    }

    public static void handleConsoleCommand(ConsoleCommandEventData event) {
        //TODO name of console?
        sendChatAsync(event.command, ConnJson.ChatChannel.ChatChannelType.CONSOLE_COMMAND, CONSOLE_SENDER_NAME);
    }

    public static void handleBlockCommand(BlockCommandEventData event) {
        //TODO name of command block?
        sendChatAsync(event.command, ConnJson.ChatChannel.ChatChannelType.BLOCK_COMMAND, COMMAND_BLOCK_SENDER_NAME);
    }

    public static void startChatConsoleForwarding() {
        synchronized(CHAT_CONSOLE_LOCK) {
            if(chatConsoleFlushTask != null) return;

            // Clamp max chars between 100 and 2000
            chatConsoleMaxChars = Math.min(Math.max(getConfig().getChatConsoleMaxChars(), 100), 2000);

            int flushSeconds = Math.max(getConfig().getChatConsoleFlushSeconds(), 1);
            int flushTicks = flushSeconds * 20;
            chatConsoleFlushTask = getScheduler().runRepeatingAsync(ChatsMinecraftEvent::flushChatConsoleBuffer, flushTicks, flushTicks);
        }
    }

    /**
     * Stops forwarding and sends what is left in the buffer right away on the calling thread.
     * This also runs from {@link DiscordLinkerCommon#shutdown()}, where the platform no longer accepts new tasks
     * (Bukkit throws IllegalPluginAccessException once the plugin is disabled), so the last chunks must not be scheduled.
     */
    public static void stopChatConsoleForwarding() {
        List<String> chunksToSend;
        synchronized(CHAT_CONSOLE_LOCK) {
            if(chatConsoleFlushTask != null) {
                chatConsoleFlushTask.cancel();
                chatConsoleFlushTask = null;
            }
            if(chatConsoleBuffer.length() == 0) return;
            chunksToSend = drainChunks(chatConsoleBuffer, chatConsoleMaxChars, false);
        }

        DiscordLinkerCommon linker = DiscordLinkerCommon.getInstanceOrNull();
        if(linker == null) return;
        // Also runs when the last console channel was removed: then the leftover lines have nowhere to go
        ConnJson conn = linker.connJson();
        if(conn == null || !conn.hasChatChannelType(ConnJson.ChatChannel.ChatChannelType.CONSOLE)) return;
        for(String chunk : chunksToSend)
            linker.clientManager().chat(MinecraftChatColor.stripColorCodes(chunk), ConnJson.ChatChannel.ChatChannelType.CONSOLE, CONSOLE_SENDER_NAME);
    }

    public static void handleChatConsoleLine(String line) {
        if(line == null || line.isEmpty()) return;

        List<String> chunksToSend = null;
        synchronized(CHAT_CONSOLE_LOCK) {
            if(chatConsoleFlushTask == null) return;
            chatConsoleBuffer.append(line);
            if(chatConsoleBuffer.length() >= chatConsoleMaxChars)
                chunksToSend = drainChunks(chatConsoleBuffer, chatConsoleMaxChars, true);
        }

        // If exceeds max size, send immediately, otherwise wait for flush task to send
        sendChatConsoleChunks(chunksToSend);
    }

    private static void flushChatConsoleBuffer() {
        List<String> chunksToSend;
        synchronized(CHAT_CONSOLE_LOCK) {
            if(chatConsoleBuffer.length() == 0) return;
            chunksToSend = drainChunks(chatConsoleBuffer, chatConsoleMaxChars, false);
        }

        sendChatConsoleChunks(chunksToSend);
    }

    /**
     * Drains the source StringBuilder into a list of chunks of at most chunkSize characters.
     * @param allowPartialLastChunk If true, if the last chunk is less than chunkSize, it will not be drained.
     */
    private static List<String> drainChunks(StringBuilder source, int chunkSize, boolean allowPartialLastChunk) {
        List<String> chunks = new ArrayList<>();
        while(source.length() > 0) {
            int end = Math.min(source.length(), chunkSize);
            String chunk = source.substring(0, end);

            // Try to split by newlines if possible
            int lastNewline = chunk.lastIndexOf("\n");
            if(lastNewline != -1) {
                end = lastNewline + 1; // Include newline in chunk
                chunk = source.substring(0, end);
            }

            if(allowPartialLastChunk && end != chunkSize) return chunks; // Last chunk is less than chunkSize, keep it in buffer until next flush
            chunks.add(chunk);
            source.delete(0, end);
        }
        return chunks;
    }

    private static void sendChatConsoleChunks(List<String> chunks) {
        if(chunks == null || chunks.isEmpty()) return;
        for(String chunk : chunks)
            sendChatAsync(chunk, ConnJson.ChatChannel.ChatChannelType.CONSOLE, CONSOLE_SENDER_NAME);
    }

    public static void sendChatAsync(String message, ConnJson.ChatChannel.ChatChannelType type, String sender) {
        sendChatAsync(message, type, sender, null);
    }

    public static void sendChatAsync(String message, ConnJson.ChatChannel.ChatChannelType type, String sender, String uuid) {
        DiscordLinkerCommon linker = DiscordLinkerCommon.getInstanceOrNull();
        if(linker == null) return;

        ConnJson conn = linker.connJson();
        // Only send types that some chat channel shows, the bot would drop the rest anyway
        if(conn == null || !conn.hasChatChannelType(type)) return;
        linker.scheduler().runAsync(() -> linker.clientManager().chat(MinecraftChatColor.stripColorCodes(message), type, sender, uuid));
    }

    /**
     * Counts online players and sends the member count right away. Call it on the server thread from a join or quit
     * handler: the count is read there, and the socket emit does not block, so updates reach the bot in event order.
     * @param leavingUuid The UUID of a player who is quitting, or null on join. The joining player is already in the
     *                    online list on every platform. A quitting player still is (Bukkit's quit event and Fabric's
     *                    LEAVE fire before removal, which can finish well after a tick on Fabric/NeoForge), so they
     *                    are left out of the count.
     */
    private static void sendMemberStats(String leavingUuid) {
        DiscordLinkerCommon linker = DiscordLinkerCommon.getInstanceOrNull();
        if(linker == null) return;

        ConnJson conn = linker.connJson();
        if(conn == null || conn.getStatsChannels().isEmpty()) return;

        int members = (int) linker.server().getOnlinePlayers().stream()
                .filter(player -> leavingUuid == null || !leavingUuid.equals(player.getUUID()))
                .count();
        linker.clientManager().updateStatsChannel(ConnJson.StatsChannel.StatsChannelEvent.MEMBERS, members);
    }

    public static void sendStatsAsync(ConnJson.StatsChannel.StatsChannelEvent type) {
        DiscordLinkerCommon linker = DiscordLinkerCommon.getInstanceOrNull();
        if(linker == null) return;

        ConnJson conn = linker.connJson();
        if(conn == null || conn.getStatsChannels().isEmpty()) return;
        linker.scheduler().runDelayedAsync(() -> linker.clientManager().updateStatsChannel(type), 1);
    }
}
