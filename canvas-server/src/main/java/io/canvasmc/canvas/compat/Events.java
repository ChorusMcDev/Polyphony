package io.canvasmc.canvas.compat;

import org.bukkit.event.HandlerList;

/** Whether Paper's synchronous code is needed, so that its events fire. Without legacy plugins the region threaded code stays. */
public final class Events {
    private Events() {}

    public static boolean listened(final HandlerList... events) {
        if (MainThread.isActive()) {
            for (final HandlerList event : events) {
                if (event.getRegisteredListeners().length != 0) {
                    return true;
                }
            }
        }
        return false;
    }
}
