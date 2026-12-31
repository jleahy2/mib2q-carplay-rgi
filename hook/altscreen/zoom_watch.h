#ifndef ALTSCREEN_ZOOM_WATCH_H
#define ALTSCREEN_ZOOM_WATCH_H
#include <stdint.h>
/* Did a view-area change make Maps drop its zoom? CarPlay does not say, but the video does: a
 * map all the way in is a nearly empty picture. In a car the frames then shrank from 13..40 kB
 * to 3..8 kB (levels 3 and 4, driving). Compares the average P-frame of about the last second
 * before the change with those from 0.7 to 1.3 s after it, when the change itself is drawn. */
#define ZOOM_WATCH_FROM_US UINT64_C(700000)
#define ZOOM_WATCH_UNTIL_US UINT64_C(1300000)
#define ZOOM_WATCH_MIN_FRAMES 4u

enum { ZOOM_WATCH_NONE = 0, ZOOM_WATCH_KEPT = 1, ZOOM_WATCH_RESET = 2 };

typedef struct {
    int armed;                 /* set by zoom_watch_arm on any thread */
    /* The rest belongs to the video receiver. */
    uint32_t average;          /* bytes per P-frame, about the last 32 */
    uint32_t before, after;    /* what the last verdict compared */
    uint64_t start_us;         /* 0: not watching */
    uint64_t bytes;
    uint32_t frames;
} zoom_watch_t;

static inline void zoom_watch_arm(zoom_watch_t *w) {
    __atomic_store_n(&w->armed, 1, __ATOMIC_RELEASE);
}

/* A new stream: nothing from the old one counts. */
static inline void zoom_watch_begin(zoom_watch_t *w) {
    __atomic_store_n(&w->armed, 0, __ATOMIC_RELEASE);
    w->average = 0;
    w->start_us = 0;
}

/* One P-frame arrived. */
static inline int zoom_watch_frame(zoom_watch_t *w, uint64_t now, uint32_t size) {
    int verdict = ZOOM_WATCH_NONE;
    if (__atomic_exchange_n(&w->armed, 0, __ATOMIC_ACQ_REL)) {
        /* A second change while watching: the picture before the first one still counts. */
        if (!w->start_us) w->before = w->average;
        w->start_us = now ? now : 1u;
        w->bytes = 0;
        w->frames = 0;
    }
    if (w->start_us) {
        uint64_t age = now - w->start_us;
        if (age >= ZOOM_WATCH_FROM_US) {
            w->bytes += size;
            ++w->frames;
        }
        if (age >= ZOOM_WATCH_UNTIL_US && w->frames >= ZOOM_WATCH_MIN_FRAMES) {
            w->after = (uint32_t)(w->bytes / w->frames);
            w->start_us = 0;
            verdict = (uint64_t)w->after * 2u < w->before ? ZOOM_WATCH_RESET : ZOOM_WATCH_KEPT;
        }
    }
    w->average = w->average ? (uint32_t)(((uint64_t)w->average * 31u + size) / 32u) : size;
    return verdict;
}
#endif
