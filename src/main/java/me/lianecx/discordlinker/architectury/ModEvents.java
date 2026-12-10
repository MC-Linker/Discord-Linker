package me.lianecx.discordlinker.architectury;

import me.lianecx.discordlinker.architectury.implementation.ModPlayer;
import me.lianecx.discordlinker.common.DiscordLinkerCommon;
import me.lianecx.discordlinker.common.events.data.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
//? if <=1.16.5 {
/*import dev.architectury.event.events.*;
import net.minecraft.world.InteractionResult;
*///? } else {
import dev.architectury.event.events.common.*;
import dev.architectury.event.EventResult;
//? }
import net.minecraft.network.chat.*;
//? if <=1.16.5
//import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;

import me.lianecx.discordlinker.architectury.hybrid.BukkitEventBridge;

public class ModEvents {

    //? if <=1.16.5 {
    /*private static final InteractionResultHolder<Component> PASS_HOLDER = InteractionResultHolder.pass(null);
    *///? } else if <1.19
    //private static final EventResult PASS_HOLDER = EventResult.pass();

    //? if <=1.16.5 {
    /*private static final InteractionResult PASS = InteractionResult.PASS;
    *///? } else
    private static final EventResult PASS = EventResult.pass();

    public static void registerEvents() {
        // On hybrid servers (Mohist, Magma, etc.), Architectury chat events don't fire.
        // Chat is handled by BukkitEventBridge instead, registered on server start.
        if (!BukkitEventBridge.isHybridServer()) {
            //? if <1.19 {
            /*ChatEvent.SERVER.register((player, message, component) -> {
                if(player == null || component == null) return PASS_HOLDER;
                String finalMessage = /^? if <=1.16.5 {^/ /^message ^//^? } else {^/ message.getFiltered() /^? }^/;
                emit(new ChatEventData(finalMessage, new ModPlayer(player)));
                return PASS_HOLDER;
            });
            *///? } else {
            ChatEvent.RECEIVED.register((player, component) -> {
                if(player == null || component == null) return PASS;
                emit(new ChatEventData(component.getString(), new ModPlayer(player)));
                return PASS;
            });
            //?}
        }
        PlayerEvent.PLAYER_ADVANCEMENT.register((player, advancement) -> {
            String id = /*? if >=1.21 {*/ /*advancement.id().toString() *//*? } else {*/ advancement.getId().toString() /*? }*/;
            // Don't process recipes
            if(id.startsWith("minecraft:recipes/")) return;
            emit(new AdvancementEventData(new ModPlayer(player), id));
        });
        EntityEvent.LIVING_DEATH.register((entity, source) -> {
            if(!(entity instanceof Player)) return PASS;

            String deathMessage = source.getLocalizedDeathMessage(entity).getString();
            emit(new PlayerDeathEventData(new ModPlayer((ServerPlayer) entity), deathMessage));
            return PASS;
        });
        PlayerEvent.PLAYER_JOIN.register(player -> {
            //? if <1.19 {
            /*String joinMessage = new TranslatableComponent("multiplayer.player.joined", player.getDisplayName()).getString();
            *///? } else
            String joinMessage = Component.translatable("multiplayer.player.joined", player.getDisplayName()).getString();
            emit(new PlayerJoinEventData(new ModPlayer(player), joinMessage));
        });
        PlayerEvent.PLAYER_QUIT.register(player -> {
            //? if <1.19 {
            /*String quitMessage = new TranslatableComponent("multiplayer.player.left", player.getDisplayName()).getString();
            *///? } else
            String quitMessage = Component.translatable("multiplayer.player.left", player.getDisplayName()).getString();
            emit(new PlayerQuitEventData(new ModPlayer(player), quitMessage));
        });
        CommandPerformEvent.EVENT.register((event) -> {
            CommandSourceStack source = event.getResults().getContext().getSource();
            String command = "/" + event.getResults().getReader().getString();

            // Player command
            if(source.getEntity() instanceof ServerPlayer) {
                emit(new PlayerCommandEventData(command, new ModPlayer((ServerPlayer) source.getEntity())));
                return PASS;
            }

            // Console command
            if(source.getEntity() == null && "Server".equals(source.getTextName())) {
                emit(new ConsoleCommandEventData(command));
                return PASS;
            }

            // Command block command
            if(source.getEntity() == null && "CommandBlock".equals(source.getTextName())) {
                emit(new BlockCommandEventData(command));
                return PASS;
            }

            return PASS;
        });
    }

    private static void emit(MinecraftEventData data) {
        // Listeners stay registered after Discord-Linker has shut down (e.g. players quitting while the server stops)
        DiscordLinkerCommon linker = DiscordLinkerCommon.getInstanceOrNull();
        if(linker != null) linker.minecraftEventBus().emit(data);
    }
}
