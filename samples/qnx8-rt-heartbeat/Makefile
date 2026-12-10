ARCH ?= x86_64
QCC  ?= qcc
TARGET_FLAG := $(if $(filter aarch64le,$(ARCH)),gcc_ntoaarch64le,gcc_ntox86_64)

.PHONY: qnx host ifs clean

qnx:
ifndef QNX_TARGET
	$(error QNX_TARGET is not set. Source qnxsdp-env.sh on your QNX SDP 8.0 host first.)
endif
	mkdir -p build/$(ARCH)
	$(QCC) -V$(TARGET_FLAG) -std=gnu11 -O2 -Wall -Wextra -o build/$(ARCH)/rt_heartbeat rt_heartbeat.c -lslog2

ifs: qnx
	secpolcompile -o build/secpol.bin rt_heartbeat.secpol
	mkifs -v qnx8-qemu.build build/qnx8-qemu.ifs

host:
	mkdir -p build/host
	cc -std=c11 -O2 -Wall -Wextra -o build/host/rt_heartbeat rt_heartbeat.c

clean:
	rm -rf build
