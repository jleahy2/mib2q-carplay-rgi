/*
 * ServiceMenuGuard - keeps CarPlay off the MMI screen while the Green Engineering Menu is open.
 *
 * M.I.B. runs its scripts (installer, logging card) from that menu.  When the iPhone connected
 * meanwhile, it took the screen in the middle of a script (car log: menu 0:36.7, CarPlay 0:46.6).
 * HighPriorityResourceTracker turns isOpen() into the restriction it uses for the reversing camera:
 * the iPhone may not take the screen until the menu is closed.  Music and calls are not affected.
 *
 * The menu lives in its own bundle, without an event for us, so its screen id is polled.  Any
 * failure counts as "not open": a wrong "open" would lock CarPlay out.
 * Java 1.4 / Foundation 1.1.
 */
package com.luka.carplay.core;

import de.audi.atip.base.IFrameworkAccess;

public final class ServiceMenuGuard {
    public static final long POLL_MS = 300L;
    /** A screen id is module * 100000 + n; 16 is the HMI module "Development", the menu 1600001. */
    private static final int MODULE_DEVELOPMENT = 16;

    private ServiceMenuGuard() {}

    static boolean isMenuScreen(int screenId) { return screenId / 100000 == MODULE_DEVELOPMENT; }

    /** The menu is what the MMI shows now. */
    public static boolean isOpen(IFrameworkAccess fw) {
        try {
            return isMenuScreen(fw.getHMIService().getScreenManager(0).getCurrentScreenId());
        } catch (Throwable t) { return false; }
    }

    /** Whether to keep the iPhone off the screen.  CarPlay hands the screen over by itself when the
     *  driver opens the menu over it; restricting it before that would suppress the hand-over. */
    public static boolean shouldBlock(boolean blocked, boolean open, boolean screenOwnedByDevice) {
        return open && (blocked || !screenOwnedByDevice);
    }
}
