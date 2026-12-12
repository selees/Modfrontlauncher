#include <dlfcn.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

typedef int (*base_start_fn)(const char *model, int flags);
typedef int (*sys_init_fn)(void);
typedef int (*poll_fn)(const char *card_type);
typedef int (*status_fn)(const char *card_type);
typedef int (*ioctl_fn)(const char *card_type, int cmd, unsigned char *out, int *out_len);

int main(void) {
    void *h = dlopen("/data/local/tmp/front-hw/libbase.so", RTLD_NOW);
    if (!h) {
        printf("dlopen %s\n", dlerror());
        return 2;
    }
    base_start_fn base_start = (base_start_fn)dlsym(h, "BaseStart");
    sys_init_fn sys_init = (sys_init_fn)dlsym(h, "SysInit");
    poll_fn poll = (poll_fn)dlsym(h, "SmartCardPoll");
    status_fn status = (status_fn)dlsym(h, "SmartCardGetCardStatus");
    printf("baseStart=%d sysInit=%d\n", base_start("P2", 0), sys_init());
    const char *types[] = {"NFC", "RF", "ICC", "IC", "A", "B", "M", "M1", "PICC", "ISO14443", "TYPEA", "Felica", "FELICA", "V", NULL};
    for (int i = 0; types[i]; i++) {
        int p = poll(types[i]);
        int s = status ? status(types[i]) : -9999;
        printf("type=%s poll=%d status=%d\n", types[i], p, s);
        usleep(80000);
    }
    return 0;
}
