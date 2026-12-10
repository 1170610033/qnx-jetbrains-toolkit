package io.github.qnxtoolkit.ifs

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class IfsStartupHeader(
    val offset: Int,
    val signature: Int,
    val version: Int,
    val flags1: Int,
    val machine: Int,
    val startupSize: Int,
    val storedSize: Int,
    val imagefsSize: Int,
    val ramPaddr: Int
) {
    val machineName: String
        get() = when (machine) {
            62 -> "x86_64 (EM_X86_64)"
            183 -> "AArch64 (EM_AARCH64)"
            40 -> "ARM (EM_ARM)"
            3 -> "x86 (EM_386)"
            else -> "Machine($machine)"
        }

    val machineShortName: String
        get() = when (machine) {
            62 -> "x86_64"
            183 -> "AArch64"
            40 -> "ARM"
            3 -> "x86"
            else -> "arch-$machine"
        }
}

data class IfsEntry(
    val type: String,
    val ino: Int,
    val modeOctal: String,
    val uid: Int,
    val gid: Int,
    val size: Int,
    val offset: Int,
    val path: String
)

data class IfsImageReport(
    val fileName: String,
    val totalBytes: Int,
    val endianness: String,
    val startupHeader: IfsStartupHeader?,
    val imagefsOffset: Int,
    val imagefsSize: Int,
    val hdrDirSize: Int,
    val dirOffset: Int,
    val bootIno: Int,
    val scriptIno: Int,
    val checksumValid: Boolean,
    val entries: List<IfsEntry>,
    val bootScriptLines: List<String> = emptyList()
)

enum class IfsDiffStatus { ADDED, REMOVED, MODIFIED }

data class IfsDiffEntry(
    val status: IfsDiffStatus,
    val path: String,
    val baseSize: Int?,
    val targetSize: Int?,
    val detail: String
) {
    val sizeDelta: Int get() = (targetSize ?: 0) - (baseSize ?: 0)
}

/**
 * License-free parser, boot-script decompiler, extractor, and binary diff engine
 * for real QNX Neutrino 8.0 IFS (.ifs) bootable images (matches <sys/startup.h> and <sys/image.h>,
 * verified directly against QNX SDP 8.0 `mkifs` output — no stock `dumpifs` required).
 */
object QnxIfsParser {
    const val STARTUP_SIG_LE: Int = 0x00FF7EEB
    private val IMAGEFS_PREFIX = "imagefs".toByteArray(Charsets.US_ASCII)

    // Standard QNX <sys/image.h> script_cmd types
    private const val SCRIPT_TYPE_EXTERNAL = 0
    private const val SCRIPT_TYPE_WAITFOR = 1
    private const val SCRIPT_TYPE_REOPEN = 2
    private const val SCRIPT_TYPE_DISPLAY_MSG = 3
    private const val SCRIPT_TYPE_PROCMGR_SYMLINK = 4

    fun parse(bytes: ByteArray, fileName: String = "image.ifs"): IfsImageReport {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        // Locate real 4-byte-aligned startup_header (validating version & header_size to avoid false matches in bios.boot)
        val startupOffset = findValidStartupHeader(bytes, buf)
        val startupHeader = if (startupOffset >= 0 && startupOffset + 52 <= bytes.size) {
            IfsStartupHeader(
                offset = startupOffset,
                signature = buf.getInt(startupOffset),
                version = buf.getShort(startupOffset + 4).toInt() and 0xFFFF,
                flags1 = buf.get(startupOffset + 6).toInt() and 0xFF,
                machine = buf.getShort(startupOffset + 10).toInt() and 0xFFFF,
                ramPaddr = buf.getInt(startupOffset + 24),
                startupSize = buf.getInt(startupOffset + 32),
                storedSize = buf.getInt(startupOffset + 36),
                imagefsSize = buf.getInt(startupOffset + 44)
            )
        } else null

        // Prefer exact offset startupOffset + startupSize (skips "imagefs" strings inside startup-x86 .rodata!)
        val imagefsOffset = findImagefsHeader(bytes, startupHeader)
        require(imagefsOffset >= 0) {
            "No QNX 'imagefs' header found in '$fileName' (${bytes.size} bytes). If built with +compress, rebuild without +compress for full inspection."
        }
        require(imagefsOffset + 48 <= bytes.size) { "Truncated QNX imagefs header at offset $imagefsOffset." }

        val imageSize = buf.getInt(imagefsOffset + 8)
        val hdrDirSize = buf.getInt(imagefsOffset + 12)
        val dirOffset = buf.getInt(imagefsOffset + 16)
        val bootIno = buf.getInt(imagefsOffset + 20)
        val scriptIno = buf.getInt(imagefsOffset + 36)

        val entries = parseDirectory(bytes, buf, imagefsOffset + dirOffset, imagefsOffset + hdrDirSize)
        val checksumValid = verify32BitSum(bytes, imagefsOffset, minOf(imageSize, bytes.size - imagefsOffset))
        val bootScriptLines = decodeBootScript(bytes, buf, imagefsOffset, scriptIno, entries)

        return IfsImageReport(
            fileName = fileName,
            totalBytes = bytes.size,
            endianness = "Little-Endian",
            startupHeader = startupHeader,
            imagefsOffset = imagefsOffset,
            imagefsSize = imageSize,
            hdrDirSize = hdrDirSize,
            dirOffset = dirOffset,
            bootIno = bootIno,
            scriptIno = scriptIno,
            checksumValid = checksumValid,
            entries = entries,
            bootScriptLines = bootScriptLines
        )
    }

    /**
     * Extracts raw bytes of a file entry from the IFS image if the payload lies within the binary.
     */
    fun extractEntryBytes(rawImage: ByteArray, report: IfsImageReport, entry: IfsEntry): ByteArray? {
        if (entry.type != "FILE" || entry.size <= 0) return null
        val absOffset = report.imagefsOffset + entry.offset
        if (absOffset < 0 || absOffset + entry.size > rawImage.size) return null
        return rawImage.copyOfRange(absOffset, absOffset + entry.size)
    }

    /**
     * Compares two parsed IFS images and returns added, removed, or modified entries.
     */
    fun diff(base: IfsImageReport, target: IfsImageReport): List<IfsDiffEntry> {
        val baseMap = base.entries.associateBy { it.path }
        val targetMap = target.entries.associateBy { it.path }
        val diffs = mutableListOf<IfsDiffEntry>()

        for ((path, tEntry) in targetMap) {
            val bEntry = baseMap[path]
            if (bEntry == null) {
                diffs += IfsDiffEntry(
                    IfsDiffStatus.ADDED, path, null, tEntry.size,
                    "New ${tEntry.type} (${tEntry.modeOctal}, ${tEntry.uid}:${tEntry.gid})"
                )
            } else {
                val changes = mutableListOf<String>()
                if (bEntry.size != tEntry.size) {
                    val delta = tEntry.size - bEntry.size
                    val sign = if (delta >= 0) "+" else ""
                    changes += "size ${bEntry.size} -> ${tEntry.size} ($sign$delta B)"
                }
                if (bEntry.modeOctal != tEntry.modeOctal) {
                    changes += "mode ${bEntry.modeOctal} -> ${tEntry.modeOctal}"
                }
                if (bEntry.uid != tEntry.uid || bEntry.gid != tEntry.gid) {
                    changes += "owner ${bEntry.uid}:${bEntry.gid} -> ${tEntry.uid}:${tEntry.gid}"
                }
                if (changes.isNotEmpty()) {
                    diffs += IfsDiffEntry(IfsDiffStatus.MODIFIED, path, bEntry.size, tEntry.size, changes.joinToString("; "))
                }
            }
        }
        for ((path, bEntry) in baseMap) {
            if (path !in targetMap) {
                diffs += IfsDiffEntry(
                    IfsDiffStatus.REMOVED, path, bEntry.size, null,
                    "Removed ${bEntry.type} (was ${bEntry.size} B)"
                )
            }
        }
        return diffs.sortedWith(compareBy<IfsDiffEntry> { it.status.ordinal }.thenBy { it.path })
    }

    private fun findValidStartupHeader(bytes: ByteArray, buf: ByteBuffer): Int {
        var i = 0
        while (i + 52 <= bytes.size) {
            if (buf.getInt(i) == STARTUP_SIG_LE) {
                val ver = buf.getShort(i + 4).toInt() and 0xFFFF
                val hsz = buf.getShort(i + 8).toInt() and 0xFFFF
                if (ver in 1..4 && hsz in 64..512) return i
            }
            i += 4
        }
        return -1
    }

    private fun isImagefsAt(bytes: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + 8 > bytes.size) return false
        for (j in IMAGEFS_PREFIX.indices) {
            if (bytes[offset + j] != IMAGEFS_PREFIX[j]) return false
        }
        val revByte = bytes[offset + 7].toInt() and 0xFF
        // Real QNX mkifs writes 0x1c (IMAGE_SIGNATURE_REV); allow 0x00 for synthetic/older images
        return revByte == 0x1C || revByte == 0x00
    }

    private fun findImagefsHeader(bytes: ByteArray, sh: IfsStartupHeader?): Int {
        if (sh != null && sh.startupSize > 0) {
            val expected = sh.offset + sh.startupSize
            if (isImagefsAt(bytes, expected)) return expected
        }
        var i = 0
        while (i + 8 <= bytes.size) {
            if (isImagefsAt(bytes, i)) return i
            i += 4
        }
        return -1
    }

    /**
     * Decodes a real QNX 8.0 tokenized boot script (`.script`, <sys/image.h> `union script_cmd`).
     */
    private fun decodeBootScript(
        bytes: ByteArray,
        buf: ByteBuffer,
        imagefsOffset: Int,
        scriptIno: Int,
        entries: List<IfsEntry>
    ): List<String> {
        val scriptEntry = entries.firstOrNull { it.ino == scriptIno && it.type == "FILE" }
            ?: entries.firstOrNull { it.path.endsWith(".script") && it.type == "FILE" }
            ?: return emptyList()

        val start = imagefsOffset + scriptEntry.offset
        val end = minOf(start + scriptEntry.size, bytes.size)
        if (start < 0 || start >= end) return emptyList()

        val lines = mutableListOf<String>()
        var pos = start
        while (pos + 4 <= end) {
            val cmdLen = buf.getShort(pos).toInt() and 0xFFFF
            if (cmdLen < 4 || pos + cmdLen > end) break
            val cmdType = bytes[pos + 2].toInt() and 0xFF
            val payloadEnd = pos + cmdLen

            when (cmdType) {
                SCRIPT_TYPE_DISPLAY_MSG -> {
                    val msg = readCString(bytes, pos + 4, payloadEnd).trimEnd('\n', '\r')
                    lines += "display_msg \"$msg\""
                }
                SCRIPT_TYPE_WAITFOR -> {
                    val checks = buf.getShort(pos + 4).toInt() and 0xFFFF
                    val target = readCString(bytes, pos + 6, payloadEnd)
                    val sec = if (checks > 0) " ${checks / 10}" else ""
                    lines += "waitfor $target$sec"
                }
                SCRIPT_TYPE_REOPEN -> {
                    val target = readCString(bytes, pos + 4, payloadEnd)
                    lines += "reopen $target"
                }
                SCRIPT_TYPE_PROCMGR_SYMLINK -> {
                    val parts = readNullSeparatedStrings(bytes, pos + 4, payloadEnd)
                    if (parts.size >= 2) lines += "procmgr_symlink ${parts[0]} ${parts[1]}"
                }
                SCRIPT_TYPE_EXTERNAL -> {
                    if (pos + 12 < payloadEnd) {
                        val extFlags = bytes[pos + 5].toInt() and 0xFF
                        val isBackground = (extFlags and 0x20) != 0
                        val isSession = (extFlags and 0x02) != 0
                        val parts = readNullSeparatedStrings(bytes, pos + 12, payloadEnd)
                        // QNX stores cmd\0argv[0]\0argv[1]\0...; drop duplicate cmd prefix when argv[0] exists
                        val argv = if (parts.size >= 2) parts.drop(1) else parts
                        val cmdText = argv.joinToString(" ").trim()
                        if (cmdText.isNotEmpty()) {
                            val prefix = if (isSession) "[+session] " else ""
                            val suffix = if (isBackground) " &" else ""
                            lines += "$prefix$cmdText$suffix"
                        }
                    }
                }
            }
            pos += (cmdLen + 3) and 3.inv()
        }
        return lines
    }

    private fun readNullSeparatedStrings(bytes: ByteArray, start: Int, limit: Int): List<String> {
        val out = mutableListOf<String>()
        var p = start
        while (p < limit) {
            var q = p
            while (q < limit && bytes[q] != 0.toByte()) q++
            if (q > p) out += String(bytes, p, q - p, Charsets.UTF_8)
            p = q + 1
        }
        return out
    }

    private fun parseDirectory(bytes: ByteArray, buf: ByteBuffer, start: Int, end: Int): List<IfsEntry> {
        val entries = mutableListOf<IfsEntry>()
        var pos = start
        val limit = minOf(end, bytes.size)

        while (pos + 24 <= limit) {
            val attrSize = buf.getShort(pos).toInt() and 0xFFFF
            if (attrSize == 0 || pos + attrSize > limit) break

            val extAttrSize = buf.getShort(pos + 2).toInt() and 0xFFFF
            val ino = buf.getInt(pos + 4)
            val mode = buf.getInt(pos + 8)
            val uid = buf.getInt(pos + 12)
            val gid = buf.getInt(pos + 16)
            val fileTypeBits = mode and 0xF000
            val permBits = mode and 0x0FFF

            val entryLimit = minOf(pos + attrSize, limit)
            val (typeName, fileOffset, fileSize, path) = when (fileTypeBits) {
                0x8000 -> Quad("FILE", buf.getInt(pos + 24), buf.getInt(pos + 28), readCString(bytes, pos + 32, entryLimit))
                0x4000 -> Quad("DIR", 0, 0, readCString(bytes, pos + 24, entryLimit).ifEmpty { "/" })
                0xA000 -> {
                    val symOff = buf.getShort(pos + 24).toInt() and 0xFFFF
                    val symSize = buf.getShort(pos + 26).toInt() and 0xFFFF
                    val linkPath = readCString(bytes, pos + 28, entryLimit)
                    val target = readCString(bytes, pos + 28 + symOff, entryLimit)
                    val fullPath = if (target.isNotEmpty()) "$linkPath -> $target" else linkPath
                    Quad("SYMLINK", 0, symSize, fullPath)
                }
                else -> Quad("NODE", 0, 0, readCString(bytes, pos + 24, entryLimit))
            }

            entries += IfsEntry(
                type = typeName,
                ino = ino,
                modeOctal = "0" + permBits.toString(8).padStart(3, '0'),
                uid = uid,
                gid = gid,
                size = fileSize,
                offset = fileOffset,
                path = path.ifEmpty { "<unnamed>" }
            )

            val step = (attrSize + extAttrSize + 3) and 3.inv()
            if (step <= 0) break
            pos += step
        }

        return entries
    }

    private fun readCString(bytes: ByteArray, start: Int, limit: Int): String {
        if (start >= limit) return ""
        var p = start
        while (p < limit && bytes[p] != 0.toByte()) p++
        return String(bytes, start, p - start, Charsets.UTF_8)
    }

    private fun verify32BitSum(bytes: ByteArray, start: Int, length: Int): Boolean {
        if (length < 4 || start + length > bytes.size) return false
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0
        var i = 0
        while (i + 4 <= length) {
            sum += buf.getInt(start + i)
            i += 4
        }
        return sum == 0
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun encodeScriptCommands(commands: List<ByteArray>): ByteArray {
        val buf = ByteBuffer.allocate(2048).order(ByteOrder.LITTLE_ENDIAN)
        for (cmd in commands) {
            buf.put(cmd)
        }
        buf.putInt(0) // terminator
        return buf.array().copyOf(buf.position())
    }

    private fun extCmd(cmd: String, background: Boolean, session: Boolean = false): ByteArray {
        val tokens = cmd.split(" ").filter { it.isNotBlank() }
        val payloadStrs = listOf(tokens.first()) + tokens
        val strBytes = payloadStrs.joinToString("\u0000", postfix = "\u0000").toByteArray(Charsets.UTF_8)
        val rawLen = 12 + strBytes.size
        val alignedLen = (rawLen + 3) and 3.inv()
        val buf = ByteBuffer.allocate(alignedLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(alignedLen.toShort())
        buf.put(SCRIPT_TYPE_EXTERNAL.toByte())
        buf.put(0) // flags
        buf.put(0) // policy
        buf.put(((if (background) 0x20 else 0) or (if (session) 0x02 else 0)).toByte())
        buf.putInt(0) // reserved
        buf.put(tokens.size.toByte())
        buf.put(0) // envc
        buf.put(strBytes)
        return buf.array()
    }

    private fun waitforCmd(path: String, seconds: Int): ByteArray {
        val b = (path + "\u0000").toByteArray(Charsets.UTF_8)
        val rawLen = 6 + b.size
        val alignedLen = (rawLen + 3) and 3.inv()
        val buf = ByteBuffer.allocate(alignedLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(alignedLen.toShort())
        buf.put(SCRIPT_TYPE_WAITFOR.toByte())
        buf.put(0)
        buf.putShort((seconds * 10).toShort())
        buf.put(b)
        return buf.array()
    }

    private fun displayMsgCmd(msg: String): ByteArray {
        val b = (msg + "\n\u0000").toByteArray(Charsets.UTF_8)
        val rawLen = 4 + b.size
        val alignedLen = (rawLen + 3) and 3.inv()
        val buf = ByteBuffer.allocate(alignedLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(alignedLen.toShort())
        buf.put(SCRIPT_TYPE_DISPLAY_MSG.toByte())
        buf.put(0)
        buf.put(b)
        return buf.array()
    }

    private fun symlinkCmd(src: String, dst: String): ByteArray {
        val b = "$src\u0000$dst\u0000".toByteArray(Charsets.UTF_8)
        val rawLen = 4 + b.size
        val alignedLen = (rawLen + 3) and 3.inv()
        val buf = ByteBuffer.allocate(alignedLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(alignedLen.toShort())
        buf.put(SCRIPT_TYPE_PROCMGR_SYMLINK.toByte())
        buf.put(0)
        buf.put(b)
        return buf.array()
    }

    /**
     * Generates a valid synthetic QNX 8.0 x86_64 .ifs binary image matching real QNX SDP 8.0
     * <sys/startup.h> and <sys/image.h> layouts with valid 32-bit checksum.
     */
    fun createSyntheticDemoIfs(includeQnxIdeAgent: Boolean = false): ByteArray {
        val scriptBytes = encodeScriptCommands(buildList {
            add(symlinkCmd("../../proc/boot/libc.so.6", "/usr/lib/ldqnx-64.so.2"))
            add(displayMsgCmd("Booting QNX 8.0 RT Image..."))
            add(extCmd("slogger2", true))
            add(waitforCmd("/dev/slog2", 5))
            add(extCmd("secpolpush /proc/boot/secpol.bin", false))
            add(extCmd("io-sock -m pci", true))
            add(waitforCmd("/dev/socket", 5))
            add(extCmd("on -T rt_heartbeat_t /proc/boot/rt_heartbeat", true))
            if (includeQnxIdeAgent) {
                add(extCmd("on -T qnxide_agent_t /proc/boot/qnxide-agent", true))
                add(waitforCmd("/dev/qnxide", 5))
            }
        })

        val secpolText = if (includeQnxIdeAgent) {
            "type rt_heartbeat_t;\ntype qnxide_agent_t;\nallow_attach qnxide_agent_t /dev/qnxide;\n"
        } else {
            "type rt_heartbeat_t;\nallow rt_heartbeat_t self:ability { priority };\n"
        }.toByteArray(Charsets.UTF_8)

        fun elfStub(name: String, totalLen: Int): ByteArray {
            val out = ByteArray(totalLen)
            out[0] = 0x7F; out[1] = 'E'.code.toByte(); out[2] = 'L'.code.toByte(); out[3] = 'F'.code.toByte()
            out[4] = 2; out[5] = 1; out[6] = 1
            val label = "QNX8-ELF:$name\n".toByteArray(Charsets.UTF_8)
            System.arraycopy(label, 0, out, 16, minOf(label.size, totalLen - 16))
            return out
        }

        data class Spec(val mode: Int, val path: String, val payload: ByteArray?)
        val entriesSpec = buildList {
            add(Spec(0x4000 or 0x1ED, "proc/boot", null))
            add(Spec(0x8000 or 0x1ED, "proc/boot/procnto-smp-instr", elfStub("procnto-smp-instr", 2048)))
            add(Spec(0x8000 or 0x1ED, "proc/boot/.script", scriptBytes))
            add(Spec(0x8000 or 0x1ED, "proc/boot/slogger2", elfStub("slogger2", 512)))
            add(Spec(0x8000 or 0x1ED, "proc/boot/io-sock", elfStub("io-sock", 1024)))
            add(Spec(0x8000 or 0x1ED, "proc/boot/rt_heartbeat", elfStub("rt_heartbeat", if (includeQnxIdeAgent) 640 else 512)))
            add(Spec(0x8000 or 0x124, "proc/boot/secpol.bin", secpolText))
            if (includeQnxIdeAgent) {
                add(Spec(0x8000 or 0x1ED, "proc/boot/qnxide-agent", elfStub("qnxide-agent", 768)))
            }
        }

        var dirSize = 0
        for (spec in entriesSpec) {
            val isFile = (spec.mode and 0xF000) == 0x8000
            val baseLen = if (isFile) 32 else 24
            val rawLen = baseLen + spec.path.toByteArray(Charsets.UTF_8).size + 1
            dirSize += (rawLen + 3) and 3.inv()
        }

        val startupSize = 256
        val imgHeaderSize = 92
        var cursorRel = imgHeaderSize + dirSize
        val offsets = mutableMapOf<String, Int>()
        for (spec in entriesSpec) {
            val payload = spec.payload ?: continue
            offsets[spec.path] = cursorRel
            cursorRel += (payload.size + 3) and 3.inv()
        }
        val imagefsSize = cursorRel + 4 // +4 trailer checksum

        val dirBuf = ByteBuffer.allocate(dirSize).order(ByteOrder.LITTLE_ENDIAN)
        var ino = 1
        for (spec in entriesSpec) {
            val isFile = (spec.mode and 0xF000) == 0x8000
            val pathBytes = spec.path.toByteArray(Charsets.UTF_8)
            val baseLen = if (isFile) 32 else 24
            val alignedLen = (baseLen + pathBytes.size + 1 + 3) and 3.inv()
            val entryStart = dirBuf.position()

            dirBuf.putShort(alignedLen.toShort())
            dirBuf.putShort(0)
            dirBuf.putInt(ino++)
            dirBuf.putInt(spec.mode)
            dirBuf.putInt(0)
            dirBuf.putInt(0)
            dirBuf.putInt(0)
            if (isFile) {
                val payload = spec.payload!!
                dirBuf.putInt(offsets[spec.path]!!)
                dirBuf.putInt(payload.size)
            }
            dirBuf.put(pathBytes)
            dirBuf.put(0)
            while (dirBuf.position() < entryStart + alignedLen) dirBuf.put(0)
        }

        val total = ByteArray(startupSize + imagefsSize)
        val out = ByteBuffer.wrap(total).order(ByteOrder.LITTLE_ENDIAN)

        out.putInt(0, STARTUP_SIG_LE)
        out.putShort(4, 1)
        out.put(6, 0x21)
        out.putShort(8, startupSize.toShort())
        out.putShort(10, 62) // EM_X86_64
        out.putInt(24, 0x00400000)
        out.putInt(32, startupSize)
        out.putInt(36, total.size)
        out.putInt(44, imagefsSize)

        System.arraycopy(IMAGEFS_PREFIX, 0, total, startupSize, IMAGEFS_PREFIX.size)
        total[startupSize + 7] = 0x1C
        out.putInt(startupSize + 8, imagefsSize)
        out.putInt(startupSize + 12, imgHeaderSize + dirSize)
        out.putInt(startupSize + 16, imgHeaderSize)
        out.putInt(startupSize + 20, 2) // boot_ino (procnto-smp-instr)
        out.putInt(startupSize + 36, 3) // script_ino (.script)

        System.arraycopy(dirBuf.array(), 0, total, startupSize + imgHeaderSize, dirSize)
        for (spec in entriesSpec) {
            val payload = spec.payload ?: continue
            System.arraycopy(payload, 0, total, startupSize + offsets[spec.path]!!, payload.size)
        }

        var sum = 0
        var p = startupSize
        while (p + 4 < total.size) {
            sum += out.getInt(p)
            p += 4
        }
        out.putInt(total.size - 4, -sum)
        return total
    }
}
