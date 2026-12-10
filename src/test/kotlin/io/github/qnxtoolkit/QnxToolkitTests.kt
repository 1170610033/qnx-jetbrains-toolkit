package io.github.qnxtoolkit

import io.github.qnxtoolkit.analysis.*
import io.github.qnxtoolkit.ifs.QnxIfsParser
import io.github.qnxtoolkit.trace.QnxTraceEngine
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.file.Files

class QnxToolkitTests {

    @Test
    fun `buildfile analyzer flags QNX 7 to 8 breaking changes and provides quick-fixes`() {
        val broken = """
            [+script] .script = {
                slogger &
                devc-ser8250 -b115200
                io-pkt-v6-hc -d e1000 &
            }
            # comment mentioning secpolpush should not suppress root warning
            [uid=0 gid=0 perms=0777] /proc/boot/app=app
        """.trimIndent()

        val diags = QnxBuildAnalyzer.analyze(broken, "broken.build")
        val ruleIds = diags.map { it.ruleId }.toSet()

        assertTrue("QNX8-BF-001" in ruleIds)
        assertTrue("QNX8-BF-002" in ruleIds)
        assertTrue("QNX8-BF-003" in ruleIds)
        assertTrue("QNX8-BF-005" in ruleIds)
        assertTrue("QNX8-BF-006" in ruleIds)

        val ioPktDiag = diags.first { it.ruleId == "QNX8-BF-001" }
        assertEquals("io-sock", ioPktDiag.quickFix!!.replacement)
    }

    @Test
    fun `clean QNX 8 buildfile produces zero errors`() {
        val clean = """
            [virtual=x86_64,bios +compress] .bootstrap = {
                startup-x86
                procnto-smp-instr
            }
            [+script] .script = {
                slogger2 &
                waitfor /dev/slog2 5
                secpolpush /proc/boot/secpol.bin
                io-sock -m pci &
                waitfor /dev/socket 5
            }
            [perms=0755] /proc/boot/app=app
        """.trimIndent()

        assertTrue(QnxBuildAnalyzer.analyze(clean, "clean.build").isEmpty())
    }

    @Test
    fun `secpol analyzer flags allow_all, dangerous abilities, and undefined types`() {
        val secpol = """
            type my_app_t;
            allow_all my_app_t;
            allow ghost_t self:ability {
                PROCMGR_AID_ROOT
            };
        """.trimIndent()

        val ruleIds = QnxSecpolAnalyzer.analyze(secpol, "bad.secpol").map { it.ruleId }.toSet()
        assertTrue("QNX8-SP-002" in ruleIds)
        assertTrue("QNX8-SP-003" in ruleIds)
        assertTrue("QNX8-SP-004" in ruleIds)
    }

    @Test
    fun `c cpp analyzer flags APS removal, fixed priority, unbounded MsgSend, and epoll`() {
        val code = """
            #include <sys/epoll.h>
            void init() {
                int chid = ChannelCreate(_NTO_CHF_FIXED_PRIORITY);
                sched_aps_create_partition();
                MsgSend(1, NULL, 0, NULL, 0);
            }
        """.trimIndent()

        val diags = QnxCCppAnalyzer.analyze(code, "bad.c")
        val ruleIds = diags.map { it.ruleId }.toSet()

        assertTrue("QNX8-C-001" in ruleIds)
        assertTrue("QNX8-C-002" in ruleIds)
        assertTrue("QNX8-C-003" in ruleIds)
        assertTrue("QNX8-PORT-001" in ruleIds)
    }

    @Test
    fun `buildfile blocking daemon squiggle excludes leading whitespace`() {
        val text = "[+script] .script = {\n    devc-ser8250 -e -b115200\n}\n"
        val diag = QnxBuildAnalyzer.analyze(text, "test.build").first { it.ruleId == "QNX8-BF-003" }
        assertEquals("devc-ser8250 -e -b115200", text.substring(diag.startOffset, diag.endOffset))
    }

    @Test
    fun `license-free IFS parser decodes synthetic QNX 8 image with valid checksum and supports diff`() {
        val v1Bytes = QnxIfsParser.createSyntheticDemoIfs(includeQnxIdeAgent = false)
        val v2Bytes = QnxIfsParser.createSyntheticDemoIfs(includeQnxIdeAgent = true)
        val r1 = QnxIfsParser.parse(v1Bytes, "v1.ifs")
        val r2 = QnxIfsParser.parse(v2Bytes, "v2.ifs")

        assertTrue(r1.checksumValid)
        assertTrue(r2.checksumValid)
        assertEquals("x86_64", r1.startupHeader!!.machineShortName)
        assertTrue(r2.entries.any { it.path == "proc/boot/qnxide-agent" })

        val diffs = QnxIfsParser.diff(r1, r2)
        assertTrue(diffs.any { it.path == "proc/boot/qnxide-agent" })
    }

    @Test
    fun `license-free IFS parser decodes real QNX SDP 8_0 mkifs image and boot script`() {
        val realIfs = java.io.File("samples/qnx8-rt-heartbeat/qnx8-real-x86_64.ifs")
        if (!realIfs.exists()) return
        val report = QnxIfsParser.parse(realIfs.readBytes(), realIfs.name)

        assertTrue(report.checksumValid, "Real QNX 8.0 mkifs 32-bit checksum must be valid")
        assertEquals("x86_64", report.startupHeader!!.machineShortName)
        assertTrue(report.entries.any { it.path == "proc/boot/procnto-smp-instr" })
        assertTrue(report.entries.any { it.path == "proc/boot/rt_heartbeat" })
        assertTrue(report.entries.any { it.path == "proc/boot/secpol.bin" })
        assertTrue(report.entries.any { it.path == "proc/boot/io-sock" })
        assertTrue(report.bootScriptLines.any { it.contains("slogger2 &") })
        assertTrue(report.bootScriptLines.any { it.contains("secpolpush /proc/boot/secpol.bin") })
        assertTrue(report.bootScriptLines.any { it.contains("on -T rt_heartbeat_t /proc/boot/rt_heartbeat &") })
    }

    @Test
    fun `secpol inference preserves library-implicit libslog2 rules and imports secpolgenerate`() {
        val tmpDir = Files.createTempDirectory("qnx-drift-test").toFile()
        try {
            tmpDir.resolve("app.c").writeText(
                """
                #include <sys/slog2.h>
                int main() {
                    sched_setscheduler(0, SCHED_FIFO, &p);
                    InterruptAttach(10, handler, NULL, 0, 0);
                }
                """.trimIndent()
            )
            tmpDir.resolve("app.build").writeText("on -T sensor_t /proc/boot/app &\n")
            tmpDir.resolve("app.secpol").writeText(
                """
                type sensor_t;
                type slogger2_t;
                allow_attach sensor_t {
                    /dev/slog2
                };
                allow sensor_t self:ability {
                    priority
                    mem_phys
                };
                allow sensor_t slogger2_t:channel connect;
                """.trimIndent()
            )

            val res = SecpolInferenceEngine.auditWorkspace(tmpDir)
            val ruleIds = res.diagnostics.map { it.ruleId }.toSet()

            // /dev/slog2 and slogger2_t must be LIB_IMPLICIT (NOT flagged for deletion!)
            val slogPath = res.items.first { it.target == "/dev/slog2" }
            val slogLink = res.items.first { it.target == "slogger2_t" }
            assertEquals(CapabilityStatus.LIB_IMPLICIT, slogPath.status)
            assertEquals(CapabilityStatus.LIB_IMPLICIT, slogLink.status)
            assertTrue(res.generatedSecpol.contains("/dev/slog2"))
            assertTrue(res.generatedSecpol.contains("allow sensor_t slogger2_t:channel connect;"))

            // Missing InterruptAttach and unseen mem_phys still caught
            assertTrue("QNX8-DRIFT-001" in ruleIds)
            assertTrue("QNX8-DRIFT-003" in ruleIds)

            // Importing secpolgenerate output promotes runtime-observed abilities to VERIFIED (supports both legacy & QNX 8.0 lowercase)
            val rtRes = SecpolInferenceEngine.auditWorkspace(
                tmpDir,
                runtimeSecpolGenerateText = "allow sensor_t self:ability { mem_phys };"
            )
            val memPhys = rtRes.items.first { it.target == "mem_phys" }
            assertEquals(CapabilityStatus.VERIFIED, memPhys.status)
            assertTrue(rtRes.runtimeLogImported)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `tarjan IPC deadlock analyzer detects circular MsgSend wait-for cycle`() {
        val svcA = """
            name_attach(NULL, "brake_srv", 0);
            int fd = name_open("steer_srv", 0);
            MsgSend(fd, &req, sizeof(req), &rep, sizeof(rep));
        """.trimIndent()
        val svcB = """
            name_attach(NULL, "steer_srv", 0);
            int fd = name_open("brake_srv", 0);
            MsgSend(fd, &req, sizeof(req), &rep, sizeof(rep));
        """.trimIndent()

        val report = IpcDeadlockAnalyzer.analyzeFiles(listOf("brake.c" to svcA, "steer.c" to svcB))
        assertEquals(1, report.cycles.size)
        assertTrue(report.diagnostics.any { it.ruleId == "QNX8-IPC-DEADLOCK" })
    }

    @Test
    fun `trace engine distinguishes broken priority inversion from native priority inheritance`() {
        val broken = QnxTraceEngine.createDemoTrace(withPriorityInversion = true)
        val fixed = QnxTraceEngine.createDemoTrace(withPriorityInversion = false)

        assertTrue(broken.inversionCount >= 2)
        assertEquals(0, fixed.inversionCount)
        assertTrue(broken.p99LatencyUs > fixed.p99LatencyUs * 5)
    }

    @Test
    fun `sarif exporter produces valid OASIS SARIF 2_1_0 JSON`() {
        val diags = listOf(
            QnxDiagnostic("QNX8-BF-001", QnxSeverity.ERROR, "Use io-sock", 12, 0, 6, "/repo/app.build")
        )
        val json = SarifExporter.toSarifJson(diags, "/repo")
        assertTrue(json.contains("\"version\": \"2.1.0\""))
        assertTrue(json.contains("\"ruleId\": \"QNX8-BF-001\""))
        assertTrue(json.contains("\"uri\": \"app.build\""))
    }
}
