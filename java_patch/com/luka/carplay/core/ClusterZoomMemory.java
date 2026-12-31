/*
 * ClusterZoomMemory - bring the CarPlay cluster map back to the zoom of the last drive.
 *
 * The iPhone owns the zoom. CarPlay only has "one level in" and "one level out"
 * (changeMapZoomLevel); there is no way to read the level or to set one. Nor can the level a
 * connection starts at be relied on: a phone that kept its last zoom would get the remembered
 * steps on top of it, further out on every reconnect. So a restore first goes to the one level
 * that is certain, all the way in, and counts out from there:
 *
 *   SETTLE  the waiting animation is up and the phone's stream is running
 *   HOME    steps in: more than the last zoom or the iPhone's own start level can need
 *   OUT     the remembered number of steps out
 *
 * It starts behind the waiting animation, which hides about the first 3 s. Steps are spaced
 * for the iPhone: it confirms a step that comes while
 * the map still moves, but does not carry it out.
 *
 *   - Only steps the hook reports as sent are counted: it drops some on a fast spin. The
 *     restore also runs on those reports, so a step that got lost is sent again.
 *   - The roller during OUT ends the restore; the driver's zoom is then what gets remembered.
 *     Before that its clicks are undone by HOME and change nothing.
 *   - If HOME cannot be completed the level is unknown: nothing is restored or stored.
 *   - Until the driver first uses the roller nothing is stored and nothing is sent. That first
 *     count takes the iPhone's own start level to be START_GUESS; later ones are exact.
 *
 * Java 1.4 / Foundation 1.1.
 */
package com.luka.carplay.core;

import com.luka.carplay.bus.CarplayBus;
import com.luka.carplay.connectivity.CarPlaySettingsUi;
import com.luka.carplay.framework.Log;

public class ClusterZoomMemory {
    private static final String TAG = "ZoomMemory";

    public static final int UNSET = -1;
    public static final int MAX_LEVEL = 16;
    /** The iPhone starts a connection at its own level, taken to be no further out than this,
     *  or at the one it was left at. */
    static final int START_MAX = 4;
    static final int HOME_SPARE = 2;
    /** Assumed distance of the iPhone's start level from all the way in. */
    static final int START_GUESS = 3;
    static final long SETTLE_MS = 300L;
    /** Maps builds its scene again and only then takes steps. */
    static final long RESET_SETTLE_MS = 1000L;
    /** Added to a stored level that was counted from all the way in. A smaller number comes
     *  from START_GUESS or from an older version whose steps the iPhone did not all carry out:
     *  the phone may then be further out than it says, so HOME goes the whole range once. */
    public static final int CERTAIN = 32;
    /** Just over the hook's own pacing (ALT_ZOOM_INTERVAL_US). */
    static final long STEP_MS = 620L;
    /** Steps sent again when their report never came. */
    static final int MAX_RETRIES = 3;
    /** Every store is a flash write: wait until the roller rests. */
    static final long SAVE_DELAY_MS = 1500L;

    static final int NONE = 0;
    static final int STEP_OUT = 1;
    static final int STEP_IN = 2;
    static final int SAVE = 3;

    private static final int IDLE = 0;    /* no restore, or it is over */
    private static final int SETTLE = 1;
    private static final int HOME = 2;
    private static final int OUT = 3;

    private boolean active;
    private boolean driver;       /* the roller was used since the level is known */
    private boolean known;        /* level means something */
    private int phase;
    private int stored;
    private int target;           /* level the restore is heading for */
    private boolean certain;      /* the count started from all the way in */
    private int level;            /* steps out from all the way in */
    private int homed;            /* steps in reported as sent, less those out */
    private int budget;           /* steps this phase may still send */
    private long stepAtMs;        /* 0: waiting for the map's stream */
    private long saveAtMs;        /* 0: nothing to store */
    private int saveLevel;
    private Thread worker;

    /** A CarPlay session starts. */
    synchronized void start(int storedLevel) {
        /* A change from the last session that is still on its way to the storage wins. */
        stored = storedLevel;
        int from = saveAtMs != 0 ? saveLevel : storedLevel;
        certain = from >= CERTAIN;
        target = certain ? from - CERTAIN : from;
        phase = target == UNSET ? IDLE : SETTLE;
        known = target == UNSET;
        level = known ? START_GUESS : 0;
        homed = 0;
        budget = 0;
        stepAtMs = 0;
        driver = false;
        active = true;
    }

    /** The phone's cluster stream is up, behind the waiting animation or already visible.
     *  Repeats within a session are ignored. */
    synchronized void onMapStream() {
        if (!active || phase != SETTLE || stepAtMs != 0) return;
        stepAtMs = now() + SETTLE_MS;
        Log.w(TAG, "restoring to " + target + " steps out");
        wake();
    }

    /** The map gets another view area. That can cost it its zoom; the hook then reports so.
     *  During a restore the picture changes anyway and tells nothing: start over at once. In a
     *  car the map was otherwise all the way in while level still said 4. */
    synchronized void onViewChange() {
        if (phase != IDLE) restart(RESET_SETTLE_MS);
    }

    /** The hook saw the map drop its zoom, more than a second after the view change. */
    synchronized void onMapReset() {
        if (phase != SETTLE && phase != HOME) restart(0);
    }

    /* Caller holds the monitor. */
    private void restart(long settleMs) {
        if (!active || (phase == SETTLE && homed == 0 && stepAtMs == 0)) return;
        int to = phase == IDLE && known && (driver || target != UNSET) ? level : target;
        if (to == UNSET) return;
        target = to;
        phase = SETTLE;
        known = false;
        level = 0;
        homed = 0;
        budget = 0;
        driver = false;
        stepAtMs = now() + settleMs;
        Log.w(TAG, "map was reset, restoring to " + target + " steps out");
        wake();
    }

    /** The driver turned the roller. */
    synchronized void onDriverInput() {
        if (!active || phase == SETTLE || phase == HOME) return;
        driver = true;
        if (phase != OUT) return;
        phase = IDLE;
        Log.w(TAG, "restore ended by roller at " + level + " of " + target);
    }

    /** The hook handed one step to the phone (step: +1 out, -1 in). */
    synchronized void onStepSent(int step, boolean ok) {
        if (!active || !ok) return;
        if (phase == SETTLE || phase == HOME) {
            /* A click out by the driver is one more step to go in. */
            homed += step < 0 ? 1 : -1;
            if (step > 0) budget++;
            return;
        }
        if (!known) return;
        level = Math.max(0, Math.min(MAX_LEVEL, level + (step > 0 ? 1 : -1)));
        if (!driver) return;
        saveLater();
        wake();
    }

    private void saveLater() {
        saveLevel = level + (certain ? CERTAIN : 0);
        saveAtMs = now() + SAVE_DELAY_MS;
    }

    /** The session ended: store an open change now, the MMI may be shutting down. */
    synchronized void stop() {
        active = false;
        phase = IDLE;
        if (saveAtMs == 0) return;
        saveAtMs = now();
        wake();
    }

    /** Next due action; the caller performs it. */
    synchronized int poll() {
        long t = now();
        if (saveAtMs != 0 && t >= saveAtMs) {
            saveAtMs = 0;
            if (saveLevel == stored) return NONE;
            stored = saveLevel;
            return SAVE;
        }
        if (phase == IDLE || stepAtMs == 0 || t < stepAtMs) return NONE;
        if (phase == SETTLE) {
            phase = HOME;
            budget += homeSteps() + MAX_RETRIES;
        }
        if (phase == HOME) {
            if (homed < homeSteps()) {
                if (budget-- == 0) return giveUp("all the way in not reached, " + homed + " steps sent");
                stepAtMs = t + STEP_MS;
                return STEP_IN;
            }
            phase = OUT;
            known = true;
            certain = true;
            budget = target + MAX_RETRIES;
        }
        if (level >= target) {
            phase = IDLE;
            Log.w(TAG, "restored to " + level + " steps out");
            if (stored != level + CERTAIN) saveLater();
            return NONE;
        }
        if (budget-- == 0) return giveUp("stuck at " + level + " of " + target);
        stepAtMs = t + STEP_MS;
        return STEP_OUT;
    }

    /** certain changes only once HOME is over. */
    private int homeSteps() { return homeSteps(certain ? target : MAX_LEVEL); }

    static int homeSteps(int level) { return Math.max(level, START_MAX) + HOME_SPARE; }

    private int giveUp(String why) {
        phase = IDLE;
        known = false;
        Log.w(TAG, "restore gave up: " + why);
        return NONE;
    }

    synchronized int storedLevel() { return stored; }

    /* ---- seams for the test ---- */

    long now() { return System.currentTimeMillis(); }

    void sendStep(int step) {
        CarplayBus.getInstance().sendBinary(CarplayBus.CMD_ALT_ZOOM, new byte[]{ (byte) step, 1 });
    }

    void save(int value) {
        CarPlaySettingsUi.storeClusterZoom(value);
        Log.w(TAG, "stored " + (value & (CERTAIN - 1)) + " steps out" + (value < CERTAIN ? ", start guessed" : ""));
    }

    /** Caller holds the monitor. */
    void wake() {
        if (worker == null || !worker.isAlive()) {
            Thread w = new Thread(new Runnable() { public void run() { loop(); } },
                "carplay-zoom-memory");
            w.setDaemon(true);
            w.start();
            worker = w;
        }
        notifyAll();
    }

    /* Storage and bus calls run outside the monitor. */
    private void loop() {
        while (true) {
            try {
                int action = poll();
                if (action == STEP_OUT) sendStep(1);
                else if (action == STEP_IN) sendStep(-1);
                else if (action == SAVE) save(storedLevel());
                synchronized (this) {
                    long due = saveAtMs;
                    if (phase != IDLE && stepAtMs != 0 && (due == 0 || stepAtMs < due)) due = stepAtMs;
                    if (due == 0) wait();
                    else {
                        long left = due - now();
                        /* A backwards clock set at boot must not stretch the wait. */
                        if (left > 0) wait(Math.min(left, 1000L));
                    }
                }
            } catch (InterruptedException e) {
                /* persistent worker */
            } catch (Throwable t) {
                Log.w(TAG, "step failed: " + t);
            }
        }
    }
}
