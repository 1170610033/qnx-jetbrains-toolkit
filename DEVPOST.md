# Devpost Submission Copy — QNX 8.0 Toolkit for JetBrains IDEs

## Project Name
QNX 8.0 Toolkit for JetBrains IDEs

## Tagline (max 200 chars)
Native CLion/IntelliJ plugin for QNX 8.0: QNX 7→8 migration Quick-Fixes, zero-footprint remote SDP 8.0 qcc/mkifs builds, license-free .ifs binary Studio, cross-artifact secpol audit & RT Trace Profiler.

## Built With
`kotlin`, `c`, `qnx`, `qnx-8.0`, `jetbrains`, `intellij-platform`, `clion`, `mkifs`, `secpol`, `sarif`, `gradle`

---

## Inspiration
Embedded C/C++ engineers increasingly develop on Apple Silicon macOS and Windows laptops, yet QNX SDP 8.0 requires a multi-gigabyte Linux host toolchain and legacy Eclipse Momentics workflows. Worse, migrating production systems from QNX 7.x to QNX 8.0 breaks silently across three disconnected artifacts: `.build` (`io-pkt` → `io-sock`, `slogger` → `slogger2`, APS removal), `.secpol` (least-privilege abilities and implicit library IPC channels), and C/C++ real-time IPC (`_NTO_CHF_FIXED_PRIORITY` priority inversions and circular `MsgSend` deadlocks). We built **QNX 8.0 Toolkit** so engineers can migrate, build, inspect, and audit QNX 8.0 projects natively inside CLion and IntelliJ IDEA with **0 GB of local SDP installation**.

## What it does
1. **QNX 7 → 8 Static Migration & One-Click Quick-Fixes**: Native `.build` and `.secpol` language support with real-time editor inspections, live readiness scoring, and one-click Quick-Fixes for `io-pkt` → `io-sock`, `slogger` → `slogger2`, APS removal, `waitfor` boot races, and root hardening.
2. **Zero-Footprint Remote QNX SDP 8.0 Builder**: Persists target profiles in `.qnx-target.json` and runs `Check SDP`, `rsync`, `qcc`, `secpolcompile`, `mkifs`, and live target telemetry directly from the IDE Tool Window with clickable `file:line` error navigation.
3. **License-Free IFS Studio & In-IDE Binary Diff**: Decodes real QNX 8.0 `<sys/startup.h>` and `<sys/image.h>` `.ifs` binaries natively in Kotlin (no `dumpifs` required)—verifying 32-bit checksums, listing all nodes, extracting payloads, decompiling tokenized `.script` bytecode, and diffing `.ifs` images inline.
4. **Cross-Artifact Secpol Split Editor & `Cmd+Click` Navigation**: Links `.build` (`on -T`), `.secpol`, and C syscalls in a live 4-status graph (`OK`, `LIB-IMPLICIT`, `MISSING`, `REVIEW`). Explicitly preserves library-implicit rules (`libslog2` → `/dev/slog2` + `slogger2_t`), imports `secpolgenerate` runtime logs, and supports `Cmd+Click` from `.secpol` abilities straight to C syscall lines.
5. **RT Trace Profiler, Tarjan IPC Deadlock Analyzer & SARIF 2.1.0**: Visualizes QNX `traceprinter` timelines with P50/P95/P99 latency and priority-inversion jump-to-source, detects circular `MsgSend` deadlocks via Tarjan SCC, and exports OASIS SARIF 2.1.0 reports for CI/CD.
6. **On-Target `/dev/qnxide` C11 Resource Manager & 6-Lab Codelab**: Includes a real QNX 8.0 C11 Resource Manager (`target/qnxide-agent`) and a complete 6-lab tutorial (`CODELAB.md`) for the Best Codelab bonus track.

## How we built it
- **Plugin Core (Kotlin / IntelliJ Platform SDK 2024.3+)**: Custom lexers/highlighters, `ExternalAnnotator` inspections, `GotoDeclarationHandler`, JetBrains New UI `ActionToolbar` Workbench, custom full-screen `IFS Studio` (`AbstractTableModel`) and `Secpol Split Editor` (`JBSplitter`).
- **Real QNX SDP 8.0 Verification**: Deployed QNX SDP 8.0 (`qcc 12.2.0`, `secpolcompile`, `mkifs`) on an x86_64 Ubuntu Linux host, cross-compiled both `rt_heartbeat` and `/dev/qnxide` (`0 errors, 0 warnings`), compiled authentic QNX 8.0 `.secpol` policies, and assembled a real 7.55 MB `qnx8-real-x86_64.ifs` bootable image verified by automated JUnit 5 tests.

## Challenges we ran into
- **Real `mkifs` Binary Format Surprises**: Testing against a real QNX SDP 8.0 `mkifs` image revealed that `startup-x86`'s `.rodata` contains literal `"imagefs"` strings before the actual `imagefs\x1c` header, `boot_ino` carries high flag bits (`0xA0000002`), and `.script` commands use 16-bit aligned QNX `<sys/image.h>` records. Fixing these against real binary ground truth made IFS Studio 100% authentic.
- **Authentic QNX 8.0 `secpolcompile` Syntax**: Real `secpolcompile` enforces lowercase ability names (`priority`, `rlimit`) and `allow <src> <dst>:channel connect;` syntax rather than legacy macro names. We aligned both our parser and policy generator to real QNX 8.0 syntax while preserving backward-compatible normalization.

## Accomplishments that we're proud of
- **Zero-error end-to-end verification on real QNX SDP 8.0** from a macOS laptop with 0 GB of local SDP installed.
- **Native JetBrains New UI craftsmanship**: Single-row borderless toolbars, reconciled status-bar counts, live cross-artifact graphs, and 10 passing JUnit 5 tests including direct verification on a real 7.55 MB QNX 8.0 `.ifs` image.
- **Complete 6-lab hands-on Codelab (`CODELAB.md`)** that any QNX developer can follow in under 30 minutes.

## What's next
- Adding UCL/LZO decompression support to `QnxIfsParser` for `+compress` IFS images.
- Publishing QNX 8.0 Toolkit to the JetBrains Marketplace and expanding live `/dev/qnxide` streaming over `io-sock` TCP for real-time trace capture directly into the IDE Gantt timeline.
