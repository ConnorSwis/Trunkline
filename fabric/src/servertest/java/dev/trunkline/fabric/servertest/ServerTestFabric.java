package dev.trunkline.fabric.servertest;

import dev.trunkline.servertest.ServerTestMod;
import java.lang.reflect.Method;
import java.util.List;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/** Registers the server test helper's commands on Fabric. */
public final class ServerTestFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> ServerTestMod.register(dispatcher));
        ServerTestMod.announceWith(ServerTestFabric::announce);
    }

    /** Fabric has no public way to register channels for a connection; its implementation is asked by name. */
    private static String announce(ServerPlayer player, Connection connection, List<ResourceLocation> ids)
            throws ReflectiveOperationException {
        var impl = Class.forName("net.fabricmc.fabric.impl.networking.server.ServerNetworkingImpl");
        Method addonOf = null;
        for (var method : impl.getMethods()) {
            // One overload each for login, configuration and play.
            if (method.getName().equals("getAddon") && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isInstance(player.connection)) addonOf = method;
        }
        var addon = addonOf.invoke(null, player.connection);
        for (Class<?> type = addon.getClass(); type != null; type = type.getSuperclass()) {
            for (var method : type.getDeclaredMethods()) {
                if (method.getName().equals("register") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == List.class) {
                    method.setAccessible(true);
                    method.invoke(addon, ids);
                    return "fabric";
                }
            }
        }
        return "failed: no register method";
    }
}
