package me.lianecx.discordlinker.spigot.util;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static me.lianecx.discordlinker.common.DiscordLinkerCommon.getLogger;

/**
 * Serializes a player's NMS data to SNBT via reflection. Supports three server layouts:
 * <ul>
 *     <li>Legacy (≤ 1.16): {@code net.minecraft.server.<version>.NBTTagCompound} and {@code Entity#save(NBTTagCompound)},
 *     or the void {@code Entity#e(NBTTagCompound)} on 1.8</li>
 *     <li>1.17 – 1.21.5: {@code net.minecraft.nbt.CompoundTag} (Mojang / Paper) or {@code net.minecraft.nbt.NBTTagCompound} (Spigot)
 *     and {@code Entity#saveWithoutId(CompoundTag)}</li>
 *     <li>1.21.6+: {@code Entity#saveWithoutId(ValueOutput)} with a {@code TagValueOutput} whose result is a {@code CompoundTag}</li>
 * </ul>
 * Methods are matched by signature as well as by name, so obfuscated Spigot-mapped servers work too.
 */
public class NBTParser {

    private static final Object LOCK = new Object();
    private static volatile @Nullable Serializer serializer;

    public static @Nullable String parsePlayerNBT(Player player) {
        try {
            // CraftPlayer -> NMS player
            Object nmsPlayer = player.getClass().getMethod("getHandle").invoke(player);

            Serializer s = serializer;
            if(s == null) {
                synchronized(LOCK) {
                    s = serializer;
                    if(s == null) serializer = s = createSerializer(nmsPlayer.getClass());
                }
            }

            Object tag = s.serialize(nmsPlayer);
            return tag == null ? null : tag.toString();
        }
        catch(Throwable t) {
            getLogger().debug("Failed to parse player NBT data: " + t);
            return null;
        }
    }

    private interface Serializer {
        Object serialize(Object nmsEntity) throws Exception;
    }

    private static Serializer createSerializer(Class<?> entityClass) throws Exception {
        Class<?> nbtClass = findNbtClass();

        // 1.21.6+: Entity#saveWithoutId(ValueOutput)
        Class<?> valueOutputClass = findClass("net.minecraft.world.level.storage.ValueOutput");
        Class<?> tagValueOutputClass = findClass("net.minecraft.world.level.storage.TagValueOutput");
        Class<?> problemReporterClass = findClass("net.minecraft.util.ProblemReporter");
        if(valueOutputClass != null && tagValueOutputClass != null && problemReporterClass != null) {
            Method save = findEntityMethod(entityClass, valueOutputClass, void.class, "saveWithoutId");
            if(save != null) return createValueOutputSerializer(entityClass, nbtClass, save, tagValueOutputClass, problemReporterClass);
        }

        // ≤ 1.21.5: Entity#saveWithoutId(CompoundTag) / Entity#save(NBTTagCompound), both return the tag
        Method save = findEntityMethod(entityClass, nbtClass, nbtClass, "saveWithoutId", "save");
        // 1.8 to 1.9.2 (v1_9_R1): the writers return void. Entity#e(NBTTagCompound) is the full writer, Entity#f is the loader, so pick it by name only
        String nmsVersion = getNmsVersion();
        if(save == null && (nmsVersion.startsWith("v1_8_") || nmsVersion.equals("v1_9_R1")))
            save = findLegacyEntityWriter(entityClass, nbtClass);
        if(save == null) throw new NoSuchMethodException("Could not find player NBT save method taking " + nbtClass.getName());
        Method finalSave = save;
        return nmsEntity -> {
            Object tag = nbtClass.getConstructor().newInstance();
            finalSave.invoke(nmsEntity, tag);
            return tag;
        };
    }

    /**
     * Finds the 1.8 to 1.9.2 {@code public void e(NBTTagCompound)} writer declared on the NMS {@code Entity} class.
     * Only the exact name is accepted, since {@code f(NBTTagCompound)} has the same signature and loads the tag instead.
     */
    private static @Nullable Method findLegacyEntityWriter(Class<?> entityClass, Class<?> nbtClass) {
        Class<?> entityBase = entityClass;
        while(entityBase.getSuperclass() != null && entityBase.getSuperclass() != Object.class) entityBase = entityBase.getSuperclass();
        try {
            Method method = entityBase.getDeclaredMethod("e", nbtClass);
            if(!Modifier.isPublic(method.getModifiers()) || method.getReturnType() != void.class) return null;
            method.setAccessible(true);
            return method;
        }
        catch(NoSuchMethodException e) {
            return null;
        }
    }

    private static Serializer createValueOutputSerializer(Class<?> entityClass, Class<?> nbtClass, Method save, Class<?> tagValueOutputClass, Class<?> problemReporterClass) throws Exception {
        // ProblemReporter.DISCARDING
        Object reporter = null;
        for(Field field : problemReporterClass.getDeclaredFields()) {
            if(Modifier.isStatic(field.getModifiers()) && problemReporterClass.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                reporter = field.get(null);
                if(reporter != null) break;
            }
        }
        if(reporter == null) throw new NoSuchFieldException("Could not find ProblemReporter.DISCARDING");

        // TagValueOutput.createWithContext(ProblemReporter, HolderLookup.Provider) / createWithoutContext(ProblemReporter)
        Method createWithContext = null;
        Method createWithoutContext = null;
        for(Method method : tagValueOutputClass.getDeclaredMethods()) {
            if(!Modifier.isStatic(method.getModifiers()) || !tagValueOutputClass.isAssignableFrom(method.getReturnType())) continue;
            Class<?>[] params = method.getParameterTypes();
            if(params.length == 0 || !params[0].equals(problemReporterClass)) continue;
            // Skip createWrappingGlobal(ProblemReporter, CompoundTag), which shares the shape on 1.21.11
            if(params.length == 2 && !params[1].equals(nbtClass)) createWithContext = method;
            else if(params.length == 1) createWithoutContext = method;
        }

        // Entity#registryAccess(), needed so item components can be encoded
        Method registryAccess = null;
        if(createWithContext != null) {
            Class<?> providerClass = createWithContext.getParameterTypes()[1];
            registryAccess = findNoArgMethod(entityClass, providerClass, "registryAccess");
        }

        // TagValueOutput#buildResult()
        Method buildResult = null;
        for(Method method : tagValueOutputClass.getMethods()) {
            if(method.getParameterCount() == 0 && method.getReturnType().equals(nbtClass)) {
                buildResult = method;
                if(method.getName().equals("buildResult")) break;
            }
        }
        if(buildResult == null) throw new NoSuchMethodException("Could not find TagValueOutput#buildResult");

        Object finalReporter = reporter;
        Method finalCreateWithContext = createWithContext;
        Method finalCreateWithoutContext = createWithoutContext;
        Method finalRegistryAccess = registryAccess;
        Method finalBuildResult = buildResult;
        if(finalRegistryAccess == null && finalCreateWithoutContext == null)
            throw new NoSuchMethodException("Could not find a way to create a TagValueOutput");

        finalBuildResult.setAccessible(true);
        if(finalCreateWithContext != null) finalCreateWithContext.setAccessible(true);
        if(finalCreateWithoutContext != null) finalCreateWithoutContext.setAccessible(true);

        return nmsEntity -> {
            Object output = finalRegistryAccess != null
                    ? finalCreateWithContext.invoke(null, finalReporter, finalRegistryAccess.invoke(nmsEntity))
                    : finalCreateWithoutContext.invoke(null, finalReporter);
            save.invoke(nmsEntity, output);
            return finalBuildResult.invoke(output);
        };
    }

    /**
     * Finds a public method on the NMS {@code Entity} class taking a single {@code paramType} and returning {@code returnType}.
     * Prefers the given names, otherwise falls back to the signature alone (for obfuscated Spigot mappings).
     * The topmost class in the hierarchy that declares a match is used, which is {@code Entity} itself.
     */
    private static @Nullable Method findEntityMethod(Class<?> entityClass, Class<?> paramType, Class<?> returnType, String... preferredNames) {
        List<Class<?>> hierarchy = new ArrayList<>();
        for(Class<?> c = entityClass; c != null && c != Object.class; c = c.getSuperclass()) hierarchy.add(0, c);

        for(Class<?> c : hierarchy) {
            List<Method> candidates = new ArrayList<>();
            for(Method method : c.getDeclaredMethods()) {
                if(!Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())) continue;
                if(method.getParameterCount() != 1 || !method.getParameterTypes()[0].equals(paramType)) continue;
                if(!method.getReturnType().equals(returnType)) continue;
                candidates.add(method);
            }
            if(candidates.isEmpty()) continue;

            Method chosen = candidates.stream()
                    .filter(m -> Arrays.asList(preferredNames).contains(m.getName()))
                    .findFirst()
                    .orElse(candidates.size() == 1 ? candidates.get(0) : null);
            if(chosen != null) {
                chosen.setAccessible(true);
                return chosen;
            }
        }
        return null;
    }

    private static @Nullable Method findNoArgMethod(Class<?> clazz, Class<?> returnType, String preferredName) {
        Method fallback = null;
        int matches = 0;
        for(Method method : clazz.getMethods()) {
            if(method.getParameterCount() != 0 || !returnType.isAssignableFrom(method.getReturnType())) continue;
            if(method.getName().equals(preferredName)) return method;
            fallback = method;
            matches++;
        }
        return matches == 1 ? fallback : null;
    }

    private static Class<?> findNbtClass() throws ClassNotFoundException {
        // Mojang mappings (Paper 1.20.5+)
        Class<?> clazz = findClass("net.minecraft.nbt.CompoundTag");
        // Spigot mappings 1.17+
        if(clazz == null) clazz = findClass("net.minecraft.nbt.NBTTagCompound");
        // Legacy versioned packages (<= 1.16)
        if(clazz == null) clazz = findClass("net.minecraft.server." + getNmsVersion() + ".NBTTagCompound");
        if(clazz == null) throw new ClassNotFoundException("Could not find NBT compound class");
        return clazz;
    }

    private static @Nullable Class<?> findClass(String name) {
        try {
            return Class.forName(name);
        }
        catch(ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static String getNmsVersion() {
        String name = Bukkit.getServer().getClass().getPackage().getName();
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
