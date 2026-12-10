#!/usr/bin/env bash
# QNX 8.0 Toolkit — Cloud Ubuntu x86_64 Verification Script
# Run on a temporary Ubuntu 24.04 x86_64 VM after installing QNX SDP 8.0 to ~/qnx800
set -euo pipefail

QNX_SDP_DIR="${QNX_SDP_DIR:-$HOME/qnx800}"
WORK_DIR="${WORK_DIR:-$HOME/qnx-work}"

echo "=== [1/5] Sourcing QNX SDP 8.0 environment ==="
if [ ! -f "$QNX_SDP_DIR/qnxsdp-env.sh" ]; then
    echo "ERROR: $QNX_SDP_DIR/qnxsdp-env.sh not found. Set QNX_SDP_DIR to your SDP 8.0 install path."
    exit 1
fi
# shellcheck disable=SC1090
source "$QNX_SDP_DIR/qnxsdp-env.sh"
qcc -V
which mkifs

echo "=== [2/5] Cross-compiling rt_heartbeat & qnxide-agent with real qcc (x86_64) ==="
mkdir -p "$WORK_DIR/out"
if [ -d "$WORK_DIR/qnx8-rt-heartbeat" ]; then
    (cd "$WORK_DIR/qnx8-rt-heartbeat" && make qnx ARCH=x86_64)
    cp "$WORK_DIR/qnx8-rt-heartbeat/build/x86_64/rt_heartbeat" "$WORK_DIR/out/" || true
fi
if [ -d "$WORK_DIR/qnxide-agent" ]; then
    (cd "$WORK_DIR/qnxide-agent" && make ARCH=x86_64)
    cp "$WORK_DIR/qnxide-agent/build/x86_64/qnxide-agent" "$WORK_DIR/out/" || true
fi

echo "=== [3/5] Building real bootable QNX 8.0 .ifs image with mkifs ==="
if [ -f "$WORK_DIR/qnx8-rt-heartbeat/qnx8-qemu.build" ]; then
    (cd "$WORK_DIR/qnx8-rt-heartbeat" && mkifs -v qnx8-qemu.build "$WORK_DIR/out/qnx8-real-x86_64.ifs")
    ls -lh "$WORK_DIR/out/qnx8-real-x86_64.ifs"
fi

echo "=== [4/5] Verifying QEMU x86_64 availability ==="
if ! command -v qemu-system-x86_64 >/dev/null 2>&1; then
    echo "Installing qemu-system-x86..."
    sudo apt-get update -qq && sudo apt-get install -y -qq qemu-system-x86
fi

echo "=== [5/5] Ready! ==="
echo "Real artifacts generated in: $WORK_DIR/out/"
echo "  - Copy qnx8-real-x86_64.ifs back to Mac via scp to inspect in IFS Studio."
echo "  - Boot in QEMU (serial console): qemu-system-x86_64 -m 1024 -nographic -kernel $WORK_DIR/out/qnx8-real-x86_64.ifs"
