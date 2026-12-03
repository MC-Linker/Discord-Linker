package me.lianecx.discordlinker.spigot.implementation;

import me.lianecx.discordlinker.common.abstraction.*;
import me.lianecx.discordlinker.spigot.util.SpigotCommandCompletionUtil;
import me.lianecx.discordlinker.common.abstraction.core.LinkerLogger;
import me.lianecx.discordlinker.common.util.Log4jCapture;
import me.lianecx.discordlinker.common.util.MinecraftVersionUtil;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.Configuration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import static me.lianecx.discordlinker.common.DiscordLinkerCommon.getLogger;
import static me.lianecx.discordlinker.common.DiscordLinkerCommon.getScheduler;
import static me.lianecx.discordlinker.spigot.util.URLComponent.buildURLComponent;

public class SpigotServer implements LinkerServer {

    private final String dataFolder;

    public SpigotServer(String dataFolder) {
        this.dataFolder = dataFolder;
    }

    @Override
    public String getServerName() {
        return Bukkit.getServer().getName();
    }

    @Override
    public int getMaxPlayers() {
        return Bukkit.getMaxPlayers();
    }

    @Override
    public int getOnlinePlayersCount() {
        return Bukkit.getOnlinePlayers().size();
    }

    @Override
    public List<LinkerPlayer> getOnlinePlayers() {
        return Bukkit.getOnlinePlayers()
            .stream()
            .map(SpigotPlayer::new)
            .collect(Collectors.toList());
    }

    @Override
    public String getDataFolder() {
        return dataFolder;
    }

    @Override
    public @Nullable LinkerPlayer getPlayer(UUID uuid) {
        Player player = Bukkit.getPlayer(uuid);
        return player != null ? new SpigotPlayer(player) : null;
    }

    @Override
    public @Nullable LinkerOfflinePlayer getOfflinePlayer(String username) {
        try {
            // Try to get online player first
            Player onlinePlayer = Bukkit.getPlayerExact(username);
            if(onlinePlayer != null) return new SpigotPlayer(onlinePlayer);

            // If online player exists, return that
            OfflinePlayer player = Bukkit.getOfflinePlayer(username);
            return new LinkerOfflinePlayer(player.getUniqueId().toString(), player.getName());
        }
        catch(Exception e) {
            return null;
        }
    }

    @Override
    public @Nullable LinkerOfflinePlayer getOfflinePlayer(UUID uuid) {
        try {
            // Try to get online player first
            Player onlinePlayer = Bukkit.getPlayer(uuid);
            if(onlinePlayer != null) return new SpigotPlayer(onlinePlayer);

            OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
            return new LinkerOfflinePlayer(player.getUniqueId().toString(), player.getName());
        }
        catch(Exception e) {
            return null;
        }
    }

    @Override
    public void broadcastMessage(String message) {
        Bukkit.broadcastMessage(message);
    }

    @Override
    public void broadcastMessageWithClickableURLs(String message) {
        BaseComponent[] component = buildURLComponent(message);
        Bukkit.getServer().spigot().broadcast(component);
    }

    @Override
    public boolean isPluginOrModEnabled(String pluginOrModName) {
        return Bukkit.getPluginManager().isPluginEnabled(pluginOrModName);
    }

    @Override
    public boolean isOnline() {
        return Bukkit.getServer().getOnlineMode();
    }

    @Override
    public String getMinecraftVersion() {
        return MinecraftVersionUtil.normalize(Bukkit.getServer().getBukkitVersion());
    }

    @Override
    public String getWorldPath() {
        // Resolve the world root from the container + level name instead of World#getWorldFolder():
        // since MC 26.1 the overworld is stored under <root>/dimensions/minecraft/overworld, so
        // getWorldFolder() now points into that dimension folder rather than the world root.
        return new File(Bukkit.getWorldContainer(), Bukkit.getWorlds().get(0).getName()).getAbsolutePath();
    }

    @Override
    public String getWorldContainerPath() {
        return Bukkit.getWorldContainer().getAbsolutePath();
    }

    @Override
    public @Nullable String getFloodgatePrefix() {
        //Load yaml file
        File floodgateConfig = new File("plugins/floodgate/config.yml");
        if(!floodgateConfig.exists()) return null;

        Configuration config = YamlConfiguration.loadConfiguration(floodgateConfig);
        return config.getString("username-prefix");
    }

    @Override
    public CompletableFuture<String> executeCommand(String command) {
        CompletableFuture<String> future = new CompletableFuture<>();
        // Capture before dispatch: the command may shut Discord-Linker down, which would make getLogger() throw
        LinkerLogger logger = getLogger();
        getScheduler().runSync(() -> {
            boolean[] success = { false };
            String output;
            try {
                output = Log4jCapture.captureCommandOutput(() -> success[0] = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
            } catch(Throwable t) {
                logger.warn("Failed to execute command from Discord: /" + command + " (" + t + ")");
                output = "";
            }
            if(output == null || output.isEmpty()) output = success[0] ? COMMAND_NO_OUTPUT_SUCCESS : COMMAND_NO_OUTPUT_FAIL;
            future.complete(output);
        });
        return future;
    }

    @Override
    public CompletableFuture<List<CommandCompletion>> getCommandCompletions(String partialCommand, int limit) {
        return SpigotCommandCompletionUtil.getCommandCompletions(partialCommand, limit);
    }
}
