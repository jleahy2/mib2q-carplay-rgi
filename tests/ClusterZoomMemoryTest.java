package com.luka.carplay.core;

import com.luka.carplay.framework.Log;

public final class ClusterZoomMemoryTest {
    private static long clock = 1000000L;
    private static int saved;
    private static int saves;

    private static final class Mem extends ClusterZoomMemory {
        long now() { return clock; }
        void wake() { }
    }
    /** The phone's map: its zoom has limits and is never told to us. */
    private static int phone;
    private static final int PHONE_MAX = 15;
    private static int out, in, lose;
    private static long phoneAt;
    private static final int C = ClusterZoomMemory.CERTAIN;
    private static boolean certain;

    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }
    private static void phoneStep(Mem m, int step) {
        if (lose > 0) { lose--; return; }
        /* Like the car: a step that comes too soon is confirmed but not carried out. */
        if (clock - phoneAt < 600) { m.onStepSent(step, true); return; }
        phoneAt = clock;
        phone = Math.max(0, Math.min(PHONE_MAX, phone + step));
        m.onStepSent(step, true);
    }
    private static void run(Mem m, long ms) {
        out = in = 0;
        for (long end = clock + ms; clock < end; clock += 10) {
            int a = m.poll();
            if (a == ClusterZoomMemory.STEP_OUT) { out++; phoneStep(m, 1); }
            if (a == ClusterZoomMemory.STEP_IN) { in++; phoneStep(m, -1); }
            if (a == ClusterZoomMemory.SAVE) { saved = m.storedLevel() & (C - 1); certain = m.storedLevel() >= C; saves++; }
        }
    }
    private static void roll(Mem m, int clicks) {
        for (int i = 0; i < Math.abs(clicks); i++) {
            m.onDriverInput();
            clock += 600;    /* the hook's pacing */
            phoneStep(m, clicks > 0 ? 1 : -1);
        }
    }
    private static Mem session(int stored, int phoneLevel) {
        saved = stored; saves = 0; phone = phoneLevel; lose = 0;
        Mem m = new Mem();
        m.start(stored == ClusterZoomMemory.UNSET ? stored : stored + C);
        return m;
    }

    public static void main(String[] args) throws Exception {
        Log.setLevel(-1);
        final long home = ClusterZoomMemory.SETTLE_MS
            + ClusterZoomMemory.homeSteps(0) * ClusterZoomMemory.STEP_MS;

        /* Roller never used: nothing is sent. Five clicks are one write. */
        Mem m = session(ClusterZoomMemory.UNSET, 0);
        m.onMapStream();
        run(m, 30000);
        check(out + in == 0 && saves == 0, "moved the map without a stored zoom");
        roll(m, 2);
        run(m, 5000);
        check(saved == ClusterZoomMemory.START_GUESS + 2 && saves == 1, "stored " + saved + " in " + saves + " writes");
        check(!certain, "a guessed start counted as certain");

        /* The same zoom comes back from any start level, reconnect after reconnect. */
        for (int start = 0; start <= ClusterZoomMemory.START_MAX; start++) {
            m = session(3, start);
            for (int i = 0; i < 4; i++) {
                run(m, 5000);
                check(out + in == 0, "sent before the map was visible");
                m.onMapStream();
                run(m, ClusterZoomMemory.SETTLE_MS - 10);
                check(out + in == 0, "sent before the map settled");
                m.onMapStream();
                run(m, 30000);
                check(phone == 3 && out == 3, "start " + start + " reconnect " + i + ": " + phone);
                m.onMapStream();
                run(m, 30000);
                check(out + in == 0, "restored twice");
                m.stop();
                m.start(3 + C);
            }
            check(saves == 0, "stored its own restore");
        }
        /* Four steps out end before the waiting animation does: 2000 ms settle + 4500 ms hold. */
        m = session(4, 4);
        m.onMapStream();
        run(m, 6500);
        check(phone == 4 && out == 4, "map visible before the restore ended: " + phone);

        /* A level that was not counted from all the way in: go the whole range once, then keep it. */
        m = new Mem();
        phone = PHONE_MAX; saves = 0;
        m.start(4);
        m.onMapStream();
        run(m, 30000);
        check(phone == 4 && in == ClusterZoomMemory.MAX_LEVEL + 2 && saves == 1 && saved == 4 && certain,
            "old level ended at " + phone + " after " + in + " in, " + saves + " saves");
        m.stop();
        m.start(m.storedLevel());
        m.onMapStream();
        run(m, 30000);
        check(phone == 4 && in == ClusterZoomMemory.homeSteps(4) && saves == 1, "went the whole range again");

        /* Maps drops the zoom when its view area changes: before, during and after the restore. */
        for (int at = 0; at <= 12000; at += 250) {
            m = session(4, 3);
            if (at == 0) m.onMapReset();    /* the restore has not begun: nothing to repeat */
            m.onMapStream();
            run(m, at);
            if (at != 0) { m.onMapReset(); phone = 0; }
            run(m, 30000);
            check(phone == 4 && saves == 0, "reset after " + at + " ms ended at " + phone);
        }
        /* A view change alone moves nothing once the map has settled ... */
        m = session(4, 3);
        m.onMapStream();
        run(m, 30000);
        m.onViewChange();
        run(m, 5000);
        check(out + in == 0 && phone == 4, "view change moved a settled map");
        /* ... but starts a running restore over; the hook's report then adds nothing. */
        for (int at = 250; at <= 5000; at += 250) {
            m = session(4, 3);
            m.onMapStream();
            run(m, at);
            m.onViewChange();
            phone = 0;
            run(m, 1300);
            m.onMapReset();
            run(m, 30000);
            check(phone == 4, "view change after " + at + " ms ended at " + phone);
            check(out + in <= 10, "restarted again after " + at + " ms");
        }
        m = session(4, 3);
        m.onMapStream();
        run(m, 30000);
        /* The driver's newer zoom is the one that comes back, and stays the stored one. */
        roll(m, 2);
        m.onMapReset();
        phone = 0;
        run(m, 30000);
        check(phone == 6 && saved == 6 && saves == 1, "reset lost the driver's zoom: " + phone + ", " + saved);
        /* Never set: the iPhone's own zoom is left alone. */
        m = session(ClusterZoomMemory.UNSET, 0);
        m.onMapStream();
        run(m, 1000);
        m.onMapReset();
        run(m, 30000);
        check(out + in == 0 && saves == 0, "moved the map without a stored zoom after a reset");

        /* A phone that kept a far zoom is still brought back to it. */
        m = session(12, 12);
        m.onMapStream();
        run(m, 30000);
        check(phone == 12, "far zoom ended at " + phone);

        m = session(0, 5);
        m.onMapStream();
        run(m, 30000);
        check(phone == 0, "all the way in not restored");

        /* A correction moves the stored zoom by as much. */
        m = session(5, 0);
        m.onMapStream();
        run(m, 30000);
        roll(m, -2);
        run(m, 5000);
        check(saved == 3 && phone == 3, "correction stored as " + saved);

        /* The roller ends the way out; that zoom is stored. */
        m = session(8, 0);
        m.onMapStream();
        run(m, ClusterZoomMemory.SETTLE_MS
            + (ClusterZoomMemory.homeSteps(8) + 1) * ClusterZoomMemory.STEP_MS + 50);
        check(out == 2, "way out not under way: " + out);
        roll(m, -1);
        run(m, 30000);
        check(out == 0 && saved == 1 && phone == 1, "interrupted restore stored " + saved);

        /* Clicks before the map, while it settles and on the way in change nothing. */
        m = session(4, 0);
        m.onDriverInput();
        m.onMapStream();
        run(m, 500);
        roll(m, 3);
        run(m, ClusterZoomMemory.SETTLE_MS);
        check(in > 0 && out == 0, "way in not under way");
        roll(m, -2);
        roll(m, 1);
        run(m, 30000);
        check(phone == 4 && saves == 0, "early clicks ended at " + phone);

        /* Lost steps are sent again; without any reports the level stays unknown. */
        m = session(4, 5);
        m.onMapStream();
        lose = 2;
        run(m, home + 1000);
        lose = 1;
        run(m, 30000);
        check(phone == 4, "lost steps ended at " + phone);
        m = session(4, 0);
        m.onMapStream();
        lose = 1000;
        run(m, 30000);
        check(out == 0 && in == ClusterZoomMemory.homeSteps(4) + ClusterZoomMemory.MAX_RETRIES,
            "unbounded retry " + in);
        lose = 0;
        roll(m, 2);
        run(m, 5000);
        check(saves == 0, "stored an unknown level");

        /* Failed steps do not count; the level is bounded. */
        m = session(ClusterZoomMemory.UNSET, 0);
        m.onDriverInput();
        m.onStepSent(1, false);
        run(m, 5000);
        check(saves == 0, "counted a failed step");
        roll(m, -ClusterZoomMemory.START_GUESS - 4);
        roll(m, 2);
        run(m, 5000);
        check(saved == 2, "went below all the way in");
        roll(m, 100);
        run(m, 5000);
        check(saved == ClusterZoomMemory.MAX_LEVEL, "unbounded level " + saved);

        /* Switching off right after a click stores it; late reports are ignored. */
        m = session(ClusterZoomMemory.UNSET, 0);
        roll(m, 3);
        m.stop();
        m.onStepSent(1, true);
        run(m, 10);
        check(saved == ClusterZoomMemory.START_GUESS + 3, "change lost at disconnect");

        /* Reconnect before the last click reached the storage. */
        m = session(2, 0);
        m.onMapStream();
        run(m, 30000);
        roll(m, 3);
        m.stop();
        m.start(2 + C);
        m.onMapStream();
        run(m, 30000);
        check(phone == 5 && saved == 5, "quick reconnect lost the last clicks");

        /* A disconnect on the way in or out leaves the stored zoom alone. */
        for (int k = 0; k < 2; k++) {
            m = session(6, 0);
            m.onMapStream();
            run(m, k == 0 ? ClusterZoomMemory.SETTLE_MS + 300 : home + 1000);
            m.stop();
            run(m, 30000);
            check(out + in == 0 && saves == 0, "restore outlived the session");
        }

        /* The real worker thread. */
        final int[] sent = new int[2];
        final int[] stored = new int[]{ -1 };
        final long base = System.currentTimeMillis();
        ClusterZoomMemory live = new ClusterZoomMemory() {
            long now() { return base + (System.currentTimeMillis() - base) * 20; }
            void sendStep(int step) {
                synchronized (sent) { sent[step > 0 ? 1 : 0]++; }
                onStepSent(step, true);
            }
            void save(int value) { synchronized (sent) { stored[0] = value; } }
        };
        live.start(4 + C);
        live.onMapStream();
        for (int i = 0; i < 1500; i++) { synchronized (sent) { if (sent[1] == 4) break; } Thread.sleep(10); }
        Thread.sleep(100);
        synchronized (sent) {
            check(sent[1] == 4 && sent[0] == ClusterZoomMemory.homeSteps(4) && stored[0] == -1,
                "worker sent " + sent[0] + " in, " + sent[1] + " out");
        }
        live.onDriverInput();
        live.onStepSent(1, true);
        for (int i = 0; i < 500; i++) { synchronized (sent) { if (stored[0] >= 0) break; } Thread.sleep(10); }
        synchronized (sent) { check(stored[0] == 5 + C, "worker stored " + stored[0]); }
        System.out.println("ClusterZoomMemoryTest: PASS");
    }
}
