# QNX 8.0 Toolkit for JetBrains IDEs (CLion / IntelliJ IDEA)

> **QNX Global Hackathon 2026** — Primary Category: **Developer Tooling & Host Tools**
> Bonus Targets: **Best Codelab / Tutorial** (`CODELAB.md`) · **Best Use of QNX-specific Technologies** (`mkifs`, `secpol`, `procnto` `/dev/qnxide` Resource Manager, `tracelogger`)

A native JetBrains IDE plugin + on-target QNX 8.0 C11 Resource Manager (`/dev/qnxide`) that brings **QNX Neutrino RTOS 8.0** migration diagnostics, live remote `qcc`/`secpolcompile`/`mkifs` builds, license-free binary `.ifs` inspection, cross-artifact security policy auditing, and real-time kernel trace profiling directly into **CLion** and **IntelliJ IDEA** — enabling macOS and Windows developers to build for QNX 8.0 with **0 GB of local QNX SDP footprint**.

---

## Verified Against Real QNX SDP 8.0

Every analyzer, binary parser, and sample in this repository was compiled and verified against **QNX SDP 8.0** (`qcc 12.2.0`, `secpolcompile`, `mkifs`):

- `samples/qnx8-rt-heartbeat/rt_heartbeat.c` → compiled with `qcc -Vgcc_ntox86_64 -std=gnu11` (`0 errors, 0 warnings`)
- `target/qnxide-agent/src/qnxide_agent.c` → `/dev/qnxide` C11 Resource Manager compiled with `qcc -Vgcc_ntox86_64` (`0 errors, 0 warnings`)
- `rt_heartbeat.secpol` & `qnxide_agent.secpol` → compiled with `secpolcompile` (`0 errors, 0 warnings`)
- `samples/qnx8-rt-heartbeat/qnx8-real-x86_64.ifs` → real **7.55 MB** bootable `mkifs` image (`procnto-smp-instr`, `libc.so.6`, `slogger2`, `secpolpush`, `io-sock`, `rt_heartbeat`, `secpol.bin`), parsed natively by **IFS Studio** with verified 32-bit checksum (`0x0`) and full `.script` bytecode decompilation.

---

## Visual Tour

### 1. QNX 7 → 8 Buildfile Migration & One-Click Quick-Fixes
Detects removed QNX 7.x daemons (`io-pkt` → `io-sock`, `slogger` → `slogger2`, `aps` removal), missing `waitfor` boot races, blocking foreground daemons, and root `[uid=0 gid=0]` hardening gaps with live readiness scoring and one-click Quick-Fixes.

![QNX 7 to 8 Migration](docs/screenshots/01-qnx7-to-8-migration.png)

### 2. Zero-Footprint Remote QNX SDP 8.0 Builds (`qcc`, `secpolcompile`, `mkifs`)
Configure any remote Linux/cloud QNX SDP 8.0 builder in `.qnx-target.json` and run `Check SDP`, `Sync`, `Build (qcc)`, `Build .ifs`, and `Pull Telemetry` right inside the IDE with clickable `file:line` compiler navigation.

![Live QNX SDP 8.0 Build](docs/screenshots/02-live-sdp8-build.png)

### 3. License-Free IFS Studio & In-IDE Binary Diff
Parses real QNX 8.0 `<sys/startup.h>` and `<sys/image.h>` binary structures without requiring `dumpifs`: verifies 32-bit checksums, inspects all nodes, extracts raw ELF/policy payloads, decompiles tokenized `.script` bytecode, and diffs `.ifs` releases inline.

![IFS Studio Real Image](docs/screenshots/03-ifs-studio-real.png)

### 4. Cross-Artifact Security Policy (`.secpol`) Split Editor & `Cmd+Click` Navigation
Cross-references `.build` (`on -T`), `.secpol` (`type`, `allow self:ability`, `allow_attach`, `channel connect`), and C/C++ syscalls. Explicitly distinguishes **library-implicit rules** (`libslog2` → `/dev/slog2` + `slogger2_t`) so automated auditing never deletes required runtime channels, supports importing `secpolgenerate` logs, and enables `Cmd+Click` straight from `.secpol` abilities to exact C syscall lines.

![Secpol Split Editor](docs/screenshots/04-secpol-split-editor.png)

### 5. Real-Time Trace Profiler, IPC Deadlock Detection & SARIF 2.1.0 Export
- **RT Trace Profiler**: Parses QNX `traceprinter` logs, computes P50/P95/P99 latency & max jitter, flags `_NTO_CHF_FIXED_PRIORITY` priority inversions, and jumps directly to offending C IPC calls.
- **IPC Deadlock Analyzer**: Runs Tarjan's strongly connected components algorithm over `name_attach` / `name_open` / `MsgSend` call graphs to detect circular wait-for deadlocks at edit time.
- **Workspace Audit & SARIF 2.1.0**: Reconciles all Buildfile, Secpol, and C/C++ diagnostics in a unified table and exports OASIS **SARIF 2.1.0** JSON for CI/CD pipelines.

---

## Architecture

```mermaid
flowchart LR
    IDE["JetBrains IDE (CLion / IntelliJ)"] --> Lang["Native .build & .secpol Languages"]
    IDE --> Audit["Cross-Artifact Auditor (C/C++ + Secpol + Tarjan IPC)"]
    IDE --> IFS["License-Free IFS Studio (.ifs Parser & Decompiler)"]
    IDE --> Trace["RT Trace Profiler (traceprinter & P99 Latency)"]
    IDE --> SSH["Zero-Footprint Remote SSH Runner"]
    SSH -->|"qcc / secpolcompile / mkifs"| Host["Remote Linux QNX SDP 8.0 Host"]
    Host -->|".ifs & ELF"| Target["QNX Neutrino 8.0 Target (/dev/qnxide)"]
    Target -->|"pidin / slog2info / /dev/qnxide"| IDE
```

---

## Project Structure

- `src/main/kotlin/io/github/qnxtoolkit/` — JetBrains plugin source (languages, analyzers, `QnxIfsParser`, `SecpolInferenceEngine`, `IpcDeadlockAnalyzer`, `QnxTraceEngine`, `SarifExporter`, `QnxGotoDeclarationHandler`, JetBrains New UI Tool Window & custom editors)
- `src/test/kotlin/io/github/qnxtoolkit/QnxToolkitTests.kt` — 10 JUnit 5 tests covering `.build`/`.secpol`/C analyzers, real QNX SDP 8.0 `.ifs` decoding, Tarjan IPC deadlock detection, trace inversion metrics, and SARIF 2.1.0 export
- `samples/qnx8-rt-heartbeat/` — Real QNX 8.0 C11 real-time heartbeat service (`ChannelCreate`, `TimerCreate`, `MsgReceivePulse`, `SCHED_FIFO`, `libslog2`, `.build`, `.secpol`, `Makefile`, and real `qnx8-real-x86_64.ifs`)
- `target/qnxide-agent/` — Lightweight QNX 8.0 C11 Resource Manager (`/dev/qnxide`) exposing live target telemetry + least-privilege `qnxide_agent.secpol`
- `CODELAB.md` — 6-lab hands-on QNX 8.0 migration & hardening tutorial (**Best Codelab / Tutorial** bonus submission)

---

## Build, Test & Install

```bash
# Run all 10 unit tests (including real QNX SDP 8.0 .ifs binary verification)
./gradlew test

# Launch CLion / IntelliJ sandbox with QNX 8.0 Toolkit pre-installed
./gradlew runIde

# Build installable JetBrains plugin archive (build/distributions/qnx-jetbrains-toolkit-*.zip)
./gradlew buildPlugin
```

To install manually in **CLion** or **IntelliJ IDEA**: `Settings → Plugins → ⚙️ → Install Plugin from Disk...` → select `build/distributions/qnx-jetbrains-toolkit-*.zip`.

## Hands-On Codelab

Follow the complete 6-lab tutorial in [`CODELAB.md`](CODELAB.md) to migrate a broken QNX 7.1 buildfile to QNX 8.0, build a real x86_64 `.ifs` image remotely, inspect it in IFS Studio, harden its `.secpol` policy, and diagnose priority inversion.

## License

MIT License — see [LICENSE](LICENSE).
