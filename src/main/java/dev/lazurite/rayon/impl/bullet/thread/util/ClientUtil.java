package dev.lazurite.rayon.impl.bullet.thread.util;

import java.util.function.BooleanSupplier;

/** Optional client hooks whose defaults are safe for a physical dedicated server. */
public final class ClientUtil {
    private static BooleanSupplier paused = () -> false;
    private static BooleanSupplier connected = () -> false;
    private static boolean client;

    private ClientUtil() {}

    public static void initialize(BooleanSupplier paused, BooleanSupplier connected) {
        ClientUtil.paused = paused;
        ClientUtil.connected = connected;
        client = true;
    }

    public static boolean isClient() {
        return client;
    }

    public static boolean isPaused() {
        return paused.getAsBoolean();
    }

    public static boolean isConnectedToServer() {
        return connected.getAsBoolean();
    }
}

