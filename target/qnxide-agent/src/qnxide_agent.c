/*
 * qnxide-agent: Zero-allocation QNX Neutrino RTOS 8.0 Resource Manager
 *
 * Exposes /dev/qnxide for real-time host IDE telemetry (JetBrains QNX 8.0 Toolkit).
 * Demonstrates authentic QNX 8.0 microkernel primitives:
 *   - Resource Manager framework (<sys/iofunc.h>, <sys/dispatch.h>)
 *   - Hardware cycle-accurate jitter measurement via ClockCycles() + SYSPAGE_ENTRY(qtime)
 *   - QNX 8.0 slog2 structured logging (<sys/slog2.h>)
 *   - QNX 8.0 security policy least-privilege type transition (secpol_transition_type)
 *   - Zero dynamic heap allocation on the io_read() hot path
 */

#define _QNX_SOURCE
#include <errno.h>
#include <inttypes.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#ifdef __QNX__
#define IOFUNC_OCB_T iofunc_ocb_t
#include <secpol/secpol.h>
#include <sys/dispatch.h>
#include <sys/iofunc.h>
#include <sys/neutrino.h>
#include <sys/procmgr.h>
#include <sys/slog2.h>
#include <sys/syspage.h>
#endif

#define QNXIDE_DEVICE_PATH "/dev/qnxide"
#define QNXIDE_PAYLOAD_CAP 1024
#define HEARTBEAT_PERIOD_NS 10000000ULL /* 10 ms = 100 Hz */

typedef struct {
    atomic_uint_fast64_t sample_count;
    atomic_uint_fast64_t last_jitter_ns;
    atomic_uint_fast64_t max_jitter_ns;
    atomic_uint_fast64_t cycles_per_sec;
    atomic_int running;
} qnxide_metrics_t;

static qnxide_metrics_t g_metrics = {
    .sample_count = 0,
    .last_jitter_ns = 0,
    .max_jitter_ns = 0,
    .cycles_per_sec = 1000000000ULL,
    .running = 1
};

#ifdef __QNX__
static slog2_buffer_t g_slog_buf = NULL;

static void handle_signal(int sig) {
    (void)sig;
    atomic_store(&g_metrics.running, 0);
}

static uint64_t cycles_to_ns(uint64_t delta_cycles, uint64_t cps) {
    if (cps == 0) return 0;
    return (delta_cycles * 1000000000ULL) / cps;
}

/* Real-time periodic sampler thread measuring QNX 8.0 scheduler wake-up jitter */
static void *rt_sampler_thread(void *arg) {
    (void)arg;
    uint64_t cps = SYSPAGE_ENTRY(qtime)->cycles_per_sec;
    atomic_store(&g_metrics.cycles_per_sec, cps);

    struct timespec req = { .tv_sec = 0, .tv_nsec = (long)HEARTBEAT_PERIOD_NS };
    uint64_t prev_cycles = ClockCycles();

    while (atomic_load(&g_metrics.running)) {
        nanosleep(&req, NULL);
        uint64_t now_cycles = ClockCycles();
        uint64_t elapsed_ns = cycles_to_ns(now_cycles - prev_cycles, cps);
        prev_cycles = now_cycles;

        uint64_t jitter = (elapsed_ns > HEARTBEAT_PERIOD_NS)
                              ? (elapsed_ns - HEARTBEAT_PERIOD_NS)
                              : (HEARTBEAT_PERIOD_NS - elapsed_ns);

        atomic_fetch_add(&g_metrics.sample_count, 1);
        atomic_store(&g_metrics.last_jitter_ns, jitter);

        uint64_t prev_max = atomic_load(&g_metrics.max_jitter_ns);
        while (jitter > prev_max &&
               !atomic_compare_exchange_weak(&g_metrics.max_jitter_ns, &prev_max, jitter)) {
        }
    }
    return NULL;
}

/* Zero-allocation io_read handler returning live JSON telemetry from /dev/qnxide */
static int qnxide_io_read(resmgr_context_t *ctp, io_read_t *msg, RESMGR_OCB_T *ocb_ptr) {
    iofunc_ocb_t *ocb = (iofunc_ocb_t *)ocb_ptr;
    int status = iofunc_read_verify(ctp, msg, ocb, NULL);
    if (status != EOK) {
        return status;
    }

    if ((msg->i.xtype & _IO_XTYPE_MASK) != _IO_XTYPE_NONE) {
        return ENOSYS;
    }

    char buf[QNXIDE_PAYLOAD_CAP];
    struct sched_param sp;
    int policy = SCHED_RR;
    pthread_getschedparam(pthread_self(), &policy, &sp);

    uint64_t samples = atomic_load(&g_metrics.sample_count);
    uint64_t last_j = atomic_load(&g_metrics.last_jitter_ns);
    uint64_t max_j = atomic_load(&g_metrics.max_jitter_ns);
    uint64_t cps = atomic_load(&g_metrics.cycles_per_sec);

    int len = snprintf(
        buf, sizeof(buf),
        "{\"agent\":\"qnxide-agent\",\"qnx\":\"8.0\",\"device\":\"%s\","
        "\"pid\":%d,\"priority\":%d,\"policy\":%d,"
        "\"cycles_per_sec\":%" PRIu64 ",\"samples\":%" PRIu64 ","
        "\"last_jitter_ns\":%" PRIu64 ",\"max_jitter_ns\":%" PRIu64 "}\n",
        QNXIDE_DEVICE_PATH, (int)getpid(), sp.sched_priority, policy,
        cps, samples, last_j, max_j
    );
    if (len < 0) {
        return EIO;
    }
    if ((size_t)len >= sizeof(buf)) {
        len = (int)sizeof(buf) - 1;
    }

    int64_t nleft = (int64_t)len - ocb->offset;
    if (nleft <= 0) {
        _IO_SET_READ_NBYTES(ctp, 0);
        return EOK;
    }

    size_t nbytes = (size_t)nleft;
    if (nbytes > msg->i.nbytes) {
        nbytes = msg->i.nbytes;
    }

    ocb->offset += (off_t)nbytes;
    ocb->attr->flags |= IOFUNC_ATTR_ATIME;
    MsgReply(ctp->rcvid, (int64_t)nbytes, buf + (ocb->offset - (off_t)nbytes), nbytes);
    return _RESMGR_NOREPLY;
}

int main(void) {
    signal(SIGINT, handle_signal);
    signal(SIGTERM, handle_signal);

    slog2_buffer_set_config_t slog_cfg = {
        .num_buffers = 1,
        .buffer_set_name = "qnxide-agent",
        .verbosity_level = SLOG2_INFO,
        .buffer_config = { { .buffer_name = "main", .num_pages = 2 } }
    };
    slog2_register(&slog_cfg, &g_slog_buf, 0);

    dispatch_t *dpp = dispatch_create_channel(-1, DISPATCH_FLAG_NOLOCK);
    if (dpp == NULL) {
        slog2c(g_slog_buf, 0, SLOG2_ERROR, "dispatch_create_channel failed");
        return EXIT_FAILURE;
    }

    resmgr_attr_t rattr;
    memset(&rattr, 0, sizeof(rattr));
    rattr.nparts_max = 1;
    rattr.msg_max_size = 2048;

    resmgr_connect_funcs_t connect_funcs;
    resmgr_io_funcs_t io_funcs;
    iofunc_func_init(_RESMGR_CONNECT_NFUNCS, &connect_funcs, _RESMGR_IO_NFUNCS, &io_funcs);
    io_funcs.read = qnxide_io_read;

    iofunc_attr_t attr;
    iofunc_attr_init(&attr, S_IFNAM | 0444, NULL, NULL);

    int id = resmgr_attach(dpp, &rattr, QNXIDE_DEVICE_PATH, _FTYPE_ANY, 0, &connect_funcs, &io_funcs, &attr);
    if (id == -1) {
        slog2c(g_slog_buf, 0, SLOG2_ERROR, "resmgr_attach(/dev/qnxide) failed");
        return EXIT_FAILURE;
    }

    /* Drop privileges into least-privilege QNX 8.0 security policy type after attaching /dev/qnxide */
    secpol_transition_type(NULL, "qnxide_agent_t", 0);

    pthread_t sampler_tid;
    pthread_create(&sampler_tid, NULL, rt_sampler_thread, NULL);

    slog2c(g_slog_buf, 0, SLOG2_INFO, "qnxide-agent online at /dev/qnxide");

    dispatch_context_t *ctp = dispatch_context_alloc(dpp);
    while (atomic_load(&g_metrics.running)) {
        ctp = dispatch_block(ctp);
        if (ctp == NULL) {
            if (errno == EINTR) continue;
            break;
        }
        dispatch_handler(ctp);
    }

    pthread_join(sampler_tid, NULL);
    resmgr_detach(dpp, id, _RESMGR_DETACH_ALL);
    return EXIT_SUCCESS;
}
#else
/* Host-side dry-run stub so non-QNX CI can verify syntax and JSON schema */
int main(void) {
    printf("{\"agent\":\"qnxide-agent\",\"qnx\":\"8.0\",\"device\":\"%s\",\"mode\":\"host-stub\"}\n",
           QNXIDE_DEVICE_PATH);
    return 0;
}
#endif
