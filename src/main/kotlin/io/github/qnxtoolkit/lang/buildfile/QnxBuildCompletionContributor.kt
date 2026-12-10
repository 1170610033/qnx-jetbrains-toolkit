package io.github.qnxtoolkit.lang.buildfile

import com.intellij.codeInsight.completion.*
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext

class QnxBuildCompletionContributor : CompletionContributor() {
    private data class QnxCompletionItem(
        val text: String,
        val tail: String,
        val typeText: String
    )

    private val items = listOf(
        QnxCompletionItem("[virtual=x86_64,bios +compress]", " .bootstrap", "QNX 8.0 x86_64 QEMU bootstrap"),
        QnxCompletionItem("[virtual=aarch64le,raw +compress]", " .bootstrap", "QNX 8.0 ARM64 bootstrap"),
        QnxCompletionItem("[+script]", " .script = { ... }", "Boot script section"),
        QnxCompletionItem("[+session]", " sh &", "Start interactive session"),
        QnxCompletionItem("[perms=0755]", " /proc/boot/app", "Set file permissions"),
        QnxCompletionItem("[type=link]", " /bin/sh=/proc/boot/ksh", "Symbolic link entry"),
        QnxCompletionItem("[data=c]", "", "Copy subsequent binaries into IFS"),
        QnxCompletionItem("procnto-smp-instr", "", "QNX 8.0 instrumented SMP microkernel"),
        QnxCompletionItem("slogger2", " &", "QNX 8.0 system logger (replaces slogger)"),
        QnxCompletionItem("io-sock", " -m pci &", "QNX 8.0 FreeBSD-based network stack (replaces io-pkt)"),
        QnxCompletionItem("secpolpush", " /proc/boot/secpol.bin", "Load compiled QNX 8.0 security policy"),
        QnxCompletionItem("waitfor", " /dev/slog2 5", "Wait for device path before continuing boot"),
        QnxCompletionItem("on -T", " <type_t> /proc/boot/<bin> &", "Launch process under QNX security policy type"),
        QnxCompletionItem("devc-ser8250", " -e -b115200 &", "Serial UART driver"),
        QnxCompletionItem("display_msg", " \"Booting QNX 8.0...\"", "Print boot console message"),
        QnxCompletionItem("procmgr_symlink", " ../../proc/boot/libc.so.6 /usr/lib/ldqnx-64.so.2", "Create dynamic linker symlink"),
        QnxCompletionItem("if_up", " -p vtnet0", "Wait for io-sock network interface readiness")
    )

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement(),
            object : CompletionProvider<CompletionParameters>() {
                override fun addCompletions(
                    parameters: CompletionParameters,
                    context: ProcessingContext,
                    result: CompletionResultSet
                ) {
                    for (item in items) {
                        result.addElement(
                            LookupElementBuilder.create(item.text)
                                .withTailText(item.tail, true)
                                .withTypeText(item.typeText, true)
                                .bold()
                        )
                    }
                }
            }
        )
    }
}
