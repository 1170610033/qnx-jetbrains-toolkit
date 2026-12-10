ARCH ?= x86_64
QCC_TARGET := $(if $(filter aarch64le,$(ARCH)),gcc_ntoaarch64le,gcc_ntox86_64)
OUT_DIR := build/$(ARCH)

.PHONY: qnx ifs host-check clean

qnx:
	mkdir -p $(OUT_DIR)
	qcc -V$(QCC_TARGET) -std=gnu11 -O2 -Wall -Wextra -o $(OUT_DIR)/qnxide-agent src/qnxide_agent.c -lslog2 -lsecpol
	secpolcompile -o $(OUT_DIR)/secpol.bin qnxide_agent.secpol

ifs: qnx
	mkifs -v qnx8-qnxide.build $(OUT_DIR)/qnx8-qnxide.ifs

host-check:
	mkdir -p build/host
	cc -std=c11 -Wall -Wextra -o build/host/qnxide-agent-stub src/qnxide_agent.c
	./build/host/qnxide-agent-stub

clean:
	rm -rf build
