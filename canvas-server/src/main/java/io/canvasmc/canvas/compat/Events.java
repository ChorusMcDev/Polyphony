package io.canvasmc.canvas.compat;

import org.bukkit.event.HandlerList;

/** Whether Paper's synchronous code is needed, so that its events fire. Without legacy plugins the region threaded code stays. */
public final class Events {
    private Events() {}

    public static boolean listened(final HandlerList... events) {
        return MainThread.isActive() && hasListeners(events);
    }

    /** For events that need no synchronous code, so they also fire when every plugin supports Folia. */
    public static boolean hasListeners(final HandlerList... events) {
        for (final HandlerList event : events) {
            if (event.getRegisteredListeners().length != 0) {
                return true;
            }
        }
        return false;
    }
}
