# Hands-On Codelab: Migrating, Hardening & Profiling a QNX Neutrino 8.0 Real-Time Service in JetBrains CLion

**Estimated Time:** 30 minutes  
**Level:** Intermediate (Embedded C / RTOS Engineers)  
**Target Stack:** QNX Neutrino RTOS 8.0 (SDP 8.0), JetBrains CLion / IntelliJ IDEA, QNX 8.0 Toolkit Plugin  

---

## What You Will Build & Learn

By the end of this codelab, you will have:
1. **Migrated a legacy QNX 7.x `.build` file to QNX 8.0** using real-time IDE inspections and one-click Quick-Fixes (`io-pkt` → `io-sock`, `slogger` → `slogger2`, blocking foreground daemons, removed APS rules, and least-privilege permissions).
2. **Audited and hardened a QNX 8.0 Security Policy (`.secpol`)** using cross-artifact static + runtime (`secpolgenerate`) capability analysis that preserves library-implicit QNX resources (`libslog2` → `/dev/slog2` & `slogger2_t`).
3. **Built and inspected a bootable QNX 8.0 ImageFS (`.ifs`) binary** directly inside the IDE with zero local QNX SDP footprint on macOS/Windows via remote SSH `qcc` + `mkifs`.
4. **Deployed a zero-allocation QNX 8.0 C11 Resource Manager (`/dev/qnxide`)** using native `<sys/iofunc.h>`, `<sys/dispatch.h>`, `ClockCycles()`, and `secpol_transition_type()`.
5. **Diagnosed and eliminated a real-time Priority Inversion** caused by `_NTO_CHF_FIXED_PRIORITY` using `RT Trace Profiler` with one-click jump back to C source and `Alt+Enter` Quick-Fix.

---

## Prerequisites

- **JetBrains CLion** or **IntelliJ IDEA** (2024.3+ / 2025.x / 2026.x)
- **QNX 8.0 Toolkit** plugin installed (from release `.zip` or built via `./gradlew buildPlugin`)
- **Free QNX SDP 8.0 Non-Commercial License** from [QNX Everywhere](https://qnx.software/en/developers/get-started/qnx-everywhere)
- **Optional (for Labs 3–5 live target execution):** A Linux x86_64 host or temporary Ubuntu 24.04 cloud VM with QNX SDP 8.0 and `qemu-system-x86` installed (0 GB SDP footprint on your macOS/Windows laptop).

---

## Lab 1: Migrating a Legacy QNX 7.x Buildfile to QNX 8.0 (5 min)

QNX Neutrino 8.0 introduced major architectural shifts: `io-pkt` was replaced by the FreeBSD-based `io-sock` stack, legacy `slogger`/`sloginfo` were removed in favor of `slogger2`/`slog2info`, and QNX 7.x Adaptive Partitioning (`aps`) was removed.

1. Open `samples/qnx8-rt-heartbeat/` in CLion or IntelliJ IDEA.
2. Double-click **`legacy-qnx7-broken.build`**. Notice the native **Split Editor** showing syntax-highlighted `.build` code on the left and the live **QNX 8.0 Readiness Score & Boot Pipeline** on the right.
3. Inspect the inline red/amber diagnostics:
   - `QNX8-BF-002`: `slogger` and `sloginfo` removed in QNX 8.0 → Quick-Fix replaces with `slogger2` / `slog2info`.
   - `QNX8-BF-003`: `devc-ser8250 -e -b115200` inside `[+script]` lacks a trailing `&`, which blocks the QNX boot sequence → Quick-Fix appends ` &`.
   - `QNX8-BF-001`: `io-pkt-v6-hc` removed in QNX 8.0 → Quick-Fix migrates to `io-sock`.
   - `QNX8-BF-007`: Legacy `aps` scheduler removed in QNX 8.0.
   - `QNX8-BF-005` & `QNX8-BF-006`: World-writable `perms=0777` and `uid=0` without `secpolpush`.
4. Place your cursor on `io-pkt-v6-hc`, press **`Alt+Enter`**, and apply the Quick-Fix — or click **`Migrate to QNX 8.0`** in the right preview header to apply all safe migration fixes atomically.
5. Watch the Readiness Score climb and compare with the clean reference file `qnx8-qemu.build`.

---

## Lab 2: Cross-Artifact Least-Privilege `.secpol` Hardening (7 min)

Writing QNX 8.0 security policies manually often leads to either **runtime `EPERM` crashes** (missing required abilities) or **over-privileged types** (violating ISO 26262 / least-privilege principles).

1. Open **`rt_heartbeat.secpol`**. The Split Editor displays your policy on the left and the live **Capability Drift Graph** on the right.
2. Observe the 4 capability classifications:
   - **`OK` (Green):** `PROCMGR_AID_PRIORITY` — verified directly against `sched_setscheduler()` in `rt_heartbeat.c`.
   - **`LIB` (Blue — Library-Implicit):** `/dev/slog2` and `link -> slogger2_t` — automatically recognized as implicit requirements of `libslog2` (`#include <sys/slog2.h>`), so the engine **preserves** them instead of breaking logging at runtime.
   - **`REVIEW` (Amber):** `PROCMGR_AID_RLIMIT` — granted in `.secpol` but unseen in static C analysis.
   - **`MISSING` (Red):** Any ability called in C (such as `InterruptAttach` → `PROCMGR_AID_INTERRUPT`) that is absent from `.secpol`.
3. **Try bidirectional PSI navigation:**
   - `Cmd+Click` (or `Ctrl+Click`) on `PROCMGR_AID_PRIORITY` in `.secpol` → jumps directly to `sched_setscheduler()` in `rt_heartbeat.c`.
   - `Cmd+Click` on `rt_heartbeat_t` → jumps directly to `on -T rt_heartbeat_t` in `qnx8-qemu.build`.
4. **(Optional with target `secpolgenerate`):** Click **`Import secpolgenerate...`** in the top-right header to merge real runtime-observed capabilities from your QNX 8.0 target into the graph.
5. Click **`Review Diff...`** to inspect the side-by-side policy diff before applying minimal least-privilege hardening.

---

## Lab 3: Zero-Footprint Remote `qcc` Build & Binary `.ifs` Inspection (8 min)

Because QNX SDP 8.0 targets Linux/Windows hosts, macOS developers (or teams with standardized Linux build servers) can compile and assemble `.ifs` images remotely without installing SDP locally.

1. Open the bottom **`QNX 8.0 Workbench`** tool window on the **`Target & Build`** tab.
2. Click the Target Profile pill (**`● qnx8-build-vm · x86_64 ▾`**) to open **Configure QNX 8.0 Target Profile**:
   - Enter your Ubuntu x86_64 SSH host (e.g., `root@<vm-ip>`), SDP script path (`~/qnx800/qnxsdp-env.sh`), and target architecture (`x86_64` or `aarch64le`).
   - Keep **Persist to project `.qnx-target.json`** checked so your team can version-control target profiles.
3. Click **`Check SDP`** (checkmark icon) to verify `qcc -V` and `mkifs`, then click **`Sync`**, **`Build (qcc)`**, and **`Build .ifs`**.
   - If `qcc` emits any compiler error (`rt_heartbeat.c:42:12`), click the line directly in the console to jump to the exact source line.
4. Double-click **`qnx8-v2-hardened.ifs`** (or your freshly built real `.ifs`) in the Project tree to open **IFS Studio**:
   - Verify **Architecture**, **32-bit Startup Checksum (`VALID`)**, **Image Size**, **Entries**, and **Boot Kernel Inode**.
   - Inspect the **Decompiled Boot Script (`.script`)** on the right pane.
   - Select any embedded binary (e.g. `proc/boot/rt_heartbeat`) and click **`Extract File`** to dump its raw bytes.
   - Click **`Compare with .ifs...`** and pick `qnx8-v1-baseline.ifs` to see an instant structural binary diff (added `qnxide-agent`, updated `secpol.bin`, modified offsets/sizes).

---

## Lab 4: Zero-Allocation QNX 8.0 Resource Manager (`/dev/qnxide`) (5 min)

Inspect `target/qnxide-agent/src/qnxide_agent.c` to see how QNX-native microkernel resource managers expose live telemetry without external agents or dynamic heap churn:

- Uses **`<sys/iofunc.h>`** and **`<sys/dispatch.h>`** (`dispatch_create()`, `resmgr_attach()`, `dispatch_block()`) to mount `/dev/qnxide` in the QNX pathname space.
- Uses **`ClockCycles()`** + `SYSPAGE_ENTRY(qtime)->cycles_per_sec` for nanosecond-resolution uptime and jitter telemetry.
- Transitions cleanly into its confined `qnxide_agent_t` security type via **`secpol_transition_type()`** and emits structured logs via **`slog2c()`**.
- From **`Target & Build`**, click **`Pull Telemetry`** (download icon) to read live `/dev/qnxide`, `pidin`, and `slog2info` snapshots directly into your IDE.

---

## Lab 5: Diagnosing Priority Inversion with `RT Trace Profiler` (5 min)

QNX Neutrino's native Priority Inheritance automatically boosts a lower-priority IPC server when a high-priority client blocks in `MsgSend()`. Passing `_NTO_CHF_FIXED_PRIORITY` to `ChannelCreate()` disables this protection and causes bounded or unbounded priority inversion.

1. Switch to the **`RT Trace Profiler`** tab in `QNX 8.0 Workbench`.
2. Click **`Open traceprinter file...`** to load a real QNX `tracelogger` / `traceprinter` capture (or click **`Load Sample: Priority Inversion`** to explore immediately).
3. Inspect the KPI bar (**P50 / P95 / P99 Latency**, **Max Jitter**, **Priority Inversions**) and the rounded millisecond multi-core timeline (`0ms`, `3ms`, `6ms`, ...).
4. Click any red **`PRIORITY INVERSION`** span:
   - Read the root-cause diagnosis in the footer showing how medium-priority `bg_logger_hog (P30)` preempted `ipc_server (P10)` while high-priority `rt_heartbeat (P63)` was `REPLY_BLOCKED`.
   - Click **`Jump to C Source →`** to jump straight to `ChannelCreate()` in `rt_heartbeat.c`.
5. If `_NTO_CHF_FIXED_PRIORITY` is present, press **`Alt+Enter`** on the highlighted flag to remove it and restore native QNX 8.0 Priority Inheritance.

---

## Lab 6: Exporting CI/CD Security Gates (SARIF 2.1.0)

1. Switch to the **`Workspace Audit`** tab (or click **`QNX 8.0 (x86_64) · Workspace ...`** in the bottom-right status bar).
2. Filter diagnostics across `.build`, `.secpol`, and `.c/.cpp` files — every count matches the status bar 1-to-1.
3. Click **`Export SARIF 2.1.0`** to generate `qnx8-audit.sarif.json`, ready for GitHub Code Scanning or GitLab Security Dashboards.
