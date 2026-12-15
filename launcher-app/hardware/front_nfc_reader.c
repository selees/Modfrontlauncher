/*
 * UID-only NFC/ICC reader for Toss Front 1.5.
 * Talks to the payment MCU through the stock libbase card detect/activate path.
 * Does not exchange APDUs, and does not read payment data, PIN, or transaction data.
 */
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

typedef int (*base_start_fn)(const char *model, int flags);
typedef int (*sys_init_fn)(void);
typedef int (*poll_fn)(const char *card_type);
typedef int (*status_fn)(const char *card_type);
typedef int (*active_fn)(const char *card_type, unsigned char *out, int out_len);
typedef int (*removal_fn)(const char *card_type, int mode);
typedef int (*base_state_fn)(void);

static void write_status(const char *path, const char *text) {
    if (!path || !path[0]) return;
    FILE *f = fopen(path, "w");
    if (!f) return;
    fputs(text, f);
    fclose(f);
}

static void hex_of(const unsigned char *in, int n, char *out, int out_sz) {
    static const char *H = "0123456789ABCDEF";
    int i;
    int p = 0;
    if (n < 0) n = 0;
    for (i = 0; i < n && p + 2 < out_sz; i++) {
        out[p++] = H[(in[i] >> 4) & 0xF];
        out[p++] = H[in[i] & 0xF];
    }
    out[p] = 0;
}

static int payload_len(const unsigned char *buf, int ret, int cap) {
    int i;
    int last = -1;
    if (ret > 0 && ret <= cap) return ret;
    /* libbase SmartCardActive returns 0 with length-prefixed payload in buf[0] */
    if (ret == 0 && buf[0] > 0 && buf[0] <= 32 && (int)buf[0] + 1 <= cap) {
        return (int)buf[0] + 1;
    }
    for (i = 0; i < cap; i++) {
        if (buf[i] != 0) last = i;
    }
    return last + 1;
}

static void make_uid(const unsigned char *buf, int n, char *uid, int uid_sz) {
    /* Prefer leading length byte (4/7/8/10 for NFC UID, or ATR length for SCC0 IC card). */
    if (n >= 2 && buf[0] > 0 && buf[0] <= 32 && (int)buf[0] + 1 <= n) {
        int take = (int)buf[0];
        if (take > 16) take = 16;
        hex_of(buf + 1, take, uid, uid_sz);
        return;
    }
    if (n > 16) n = 16;
    hex_of(buf, n, uid, uid_sz);
}

static void emit_event(const char *path, const char *uid, const char *type, const char *raw) {
    char tmp[512];
    FILE *f;
    if (!path || !uid || !uid[0]) return;
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    f = fopen(tmp, "w");
    if (!f) return;
    fprintf(f, "uid=%s\ntype=%s\nraw=%s\nts=%ld\n", uid, type, raw ? raw : "", (long)time(NULL));
    fclose(f);
    rename(tmp, path);
}

static char pending_uid[80];
static int pending_hits;

static int try_card(poll_fn poll, status_fn get_status, active_fn active, removal_fn removal,
                    const char *type, const char *event_path, char *last_uid, size_t last_sz) {
    unsigned char buf[256];
    char raw[80];
    char uid[80];
    int pr;
    int ar;
    int n;
    int is_ic = (strcmp(type, "SCC0") == 0);

    /* For inserted contact IC card (SCC0), once detected, stay quiet while it remains inserted */
    if (is_ic && last_uid[0] != 0 && get_status) {
        if (get_status(type) == 0) {
            return 1;
        }
        /* Card was pulled out of the IC slot */
        last_uid[0] = 0;
        pending_uid[0] = 0;
        pending_hits = 0;
        return 0;
    }

    pr = poll(type);
    if (pr < 0) return 0;

    memset(buf, 0, sizeof(buf));
    ar = active(type, buf, (int)sizeof(buf));
    if (ar < 0) {
        if (removal) removal(type, 0);
        return -1;
    }
    n = payload_len(buf, ar, (int)sizeof(buf));
    /* A poll hit without a stable UID/ATR is not a card. */
    if (n <= 0) {
        if (removal) removal(type, 0);
        return -1;
    }
    make_uid(buf, n, uid, (int)sizeof(uid));
    hex_of(buf, n > 24 ? 24 : n, raw, (int)sizeof(raw));
    if (!uid[0] || strncmp(uid, "POLL", 4) == 0) {
        if (removal) removal(type, 0);
        return -1;
    }
    if (strcmp(uid, last_uid) == 0) {
        if (removal) removal(type, 0);
        return 1;
    }
    if (strcmp(uid, pending_uid) != 0) {
        snprintf(pending_uid, sizeof(pending_uid), "%s", uid);
        pending_hits = 1;
        if (removal) removal(type, 0);
        return 1;
    }
    pending_hits++;
    if (pending_hits < 2) {
        if (removal) removal(type, 0);
        return 1;
    }
    snprintf(last_uid, last_sz, "%s", uid);
    pending_uid[0] = 0;
    pending_hits = 0;
    emit_event(event_path, uid, is_ic ? "IC" : type, raw);
    if (removal) removal(type, 0);
    return 1;
}

int main(int argc, char **argv) {
    const char *lib_path = argc > 1 ? argv[1] : "/data/local/tmp/front-hw/libbase.so";
    const char *event_path = argc > 2 ? argv[2] : "/data/local/tmp/front-hw/nfc.event";
    const char *status_path = argc > 3 ? argv[3] : "/data/local/tmp/front-hw/nfc.status";
    const char *model = argc > 4 ? argv[4] : "P2";
    void *h;
    base_start_fn base_start;
    sys_init_fn sys_init;
    poll_fn poll;
    status_fn get_status;
    active_fn active;
    removal_fn removal;
    base_state_fn base_state;
    int rc;
    int idle_rounds = 0;
    char last_uid[80];
    char status[256];
    /* Actual Toss Front 1.5 libbase.so card types: SCCL0/Mifare/Felica/Desfire (NFC) + SCC0 (IC slot) */
    const char *types[] = {"SCCL0", "Mifare", "Felica", "Desfire", "SCC0", NULL};
    int t;

    last_uid[0] = 0;
    pending_uid[0] = 0;
    pending_hits = 0;
    write_status(status_path, "state=starting\n");

    h = dlopen(lib_path, RTLD_NOW);
    if (!h) {
        snprintf(status, sizeof(status), "state=error\nerror=dlopen %s\n", dlerror());
        write_status(status_path, status);
        return 2;
    }
    base_start = (base_start_fn)dlsym(h, "BaseStart");
    sys_init = (sys_init_fn)dlsym(h, "SysInit");
    poll = (poll_fn)dlsym(h, "SmartCardPoll");
    get_status = (status_fn)dlsym(h, "SmartCardGetCardStatus");
    active = (active_fn)dlsym(h, "SmartCardActive");
    removal = (removal_fn)dlsym(h, "SmartCardRemoval");
    base_state = (base_state_fn)dlsym(h, "BaseState");
    if (!base_start || !sys_init || !poll || !active) {
        write_status(status_path, "state=error\nerror=missing libbase symbols\n");
        return 3;
    }

    rc = base_start(model, 0);
    {
        int waited = 0;
        int st = base_state ? base_state() : -1;
        while (base_state && st != 4 && waited < 80) {
            usleep(100000);
            st = base_state();
            waited++;
        }
        int init_rc = sys_init();
        snprintf(status, sizeof(status),
                 "state=starting\nbaseStart=%d\nsysInit=%d\nmodel=%s\nbaseState=%d\nwaited=%d\n",
                 rc, init_rc, model, base_state ? base_state() : -1, waited);
        write_status(status_path, status);
        fprintf(stderr, "baseStart=%d sysInit=%d model=%s baseState=%d waited=%d\n",
                rc, init_rc, model, base_state ? base_state() : -1, waited);
    }

    write_status(status_path, "state=waiting\n");

    for (;;) {
        int hit = 0;
        int noisy = 0;
        for (t = 0; types[t]; t++) {
            int card_rc = try_card(poll, get_status, active, removal, types[t], event_path, last_uid, sizeof(last_uid));
            if (card_rc > 0) {
                hit = 1;
                idle_rounds = 0;
                write_status(status_path, "state=detected\n");
                sleep(1);
                break;
            }
            if (card_rc < 0) noisy = 1;
        }
        if (!hit) {
            idle_rounds++;
            if (idle_rounds > 8) {
                last_uid[0] = 0;
                pending_uid[0] = 0;
                pending_hits = 0;
            }
            if ((idle_rounds % 8) == 1) {
                write_status(status_path, "state=waiting\n");
            }
            /* No extra SmartCardPoll just to refresh status. That poll is what
               clicked the payment MCU while the LED card showed bridge status. */
            if (noisy) sleep(1);
            else usleep(400000);
        }
    }
    return 0;
}
