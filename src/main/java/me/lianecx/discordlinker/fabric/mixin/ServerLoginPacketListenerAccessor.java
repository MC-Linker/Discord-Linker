package me.lianecx.discordlinker.fabric.mixin;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ServerLoginPacketListenerImpl.class)
public interface ServerLoginPacketListenerAccessor {

    // The profile the player logs in with. In online mode it is the authenticated profile (real UUID).
    // In offline mode the UUID may still be null on <1.20.2 (the offline profile is created later).
    //? if >=1.20.2 {
    /*@Accessor("authenticatedProfile")
    GameProfile discordlinker$getProfile();
    *///? } else {
    @Accessor("gameProfile")
    GameProfile discordlinker$getProfile();
    //? }
}
