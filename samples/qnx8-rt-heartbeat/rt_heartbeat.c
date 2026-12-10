/*
 * QNX 8.0 Real-Time Pulse Heartbeat Sample
 * Uses native QNX Neutrino IPC: ChannelCreate, ConnectAttach, TimerCreate,
 * MsgReceivePulse, SCHED_FIFO, and ClockCycles() jitter measurement.
 */
#define _QNX_SOURCE
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef __QNX__
#include <sched.h>
#include <sys/neutrino.h>
#include <sys/netmgr.h>
#include <sys/siginfo.h>
#include <sys/slog2.h>
#include <sys/syspage.h>
#endif

#define HEARTBEAT_PULSE_CODE (_PULSE_CODE_MINAVAIL + 1)
#define PERIOD_NS            10000000LL /* 10 ms */
#define TOTAL_TICKS          100

int main(void) {
#ifdef __QNX__
    struct sched_param param;
    memset(&param, 0, sizeof(param));
    param.sched_priority = 21;
    if (sched_setscheduler(0, SCHED_FIFO, &param) == -1) {
        perror("sched_setscheduler(SCHED_FIFO)");
    }

    int chid = ChannelCreate(_NTO_CHF_UNBLOCK);
    if (chid == -1) {
        perror("ChannelCreate");
        return EXIT_FAILURE;
    }

    int coid = ConnectAttach(ND_LOCAL_NODE, 0, chid, _NTO_SIDE_CHANNEL, 0);
    if (coid == -1) {
        perror("ConnectAttach");
        ChannelDestroy(chid);
        return EXIT_FAILURE;
    }

    struct sigevent ev;
    SIGEV_PULSE_INIT(&ev, coid, param.sched_priority, HEARTBEAT_PULSE_CODE, 0);

    timer_t tid;
    if (timer_create(CLOCK_MONOTONIC, &ev, &tid) == -1) {
        perror("timer_create");
        ConnectDetach(coid);
        ChannelDestroy(chid);
        return EXIT_FAILURE;
    }

    struct itimerspec its;
    its.it_value.tv_sec = 0;
    its.it_value.tv_nsec = PERIOD_NS;
    its.it_interval.tv_sec = 0;
    its.it_interval.tv_nsec = PERIOD_NS;
    if (timer_settime(tid, 0, &its, NULL) == -1) {
        perror("timer_settime");
        timer_delete(tid);
        ConnectDetach(coid);
        ChannelDestroy(chid);
        return EXIT_FAILURE;
    }

    uint64_t cps = SYSPAGE_ENTRY(qtime)->cycles_per_sec;
    uint64_t prev = ClockCycles();
    int64_t max_jitter_us = 0;

    printf("QNX 8.0 RT Heartbeat started (period=10ms, prio=21, SCHED_FIFO)\n");
    for (int i = 0; i < TOTAL_TICKS; ++i) {
        struct _pulse pulse;
        int rcvid = MsgReceivePulse(chid, &pulse, sizeof(pulse), NULL);
        if (rcvid == -1) {
            perror("MsgReceivePulse");
            break;
        }
        uint64_t now = ClockCycles();
        int64_t dt_us = (int64_t)(((double)(now - prev) / (double)cps) * 1e6);
        int64_t jitter_us = dt_us - 10000;
        if (jitter_us < 0) jitter_us = -jitter_us;
        if (i > 0 && jitter_us > max_jitter_us) {
            max_jitter_us = jitter_us;
        }
        prev = now;
    }

    printf("Completed %d ticks. Max jitter: %lld us\n", TOTAL_TICKS, (long long)max_jitter_us);

    timer_delete(tid);
    ConnectDetach(coid);
    ChannelDestroy(chid);
    return EXIT_SUCCESS;
#else
    printf("Host smoke test mode: build with qcc on QNX SDP 8.0 for native Neutrino pulse timing.\n");
    return EXIT_SUCCESS;
#endif
}
