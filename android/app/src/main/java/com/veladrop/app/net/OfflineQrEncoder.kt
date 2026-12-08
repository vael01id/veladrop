package com.veladrop.app.net

import java.io.ByteArrayOutputStream

enum class QrEccLevel(val formatBits: Int) {
    L(0b01),
    M(0b00),
}

data class QrMatrix(
    val version: Int,
    val size: Int,
    val modules: BooleanArray,
) {
    operator fun get(row: Int, col: Int): Boolean = modules[row * size + col]

    fun isDark(x: Int, y: Int): Boolean = modules[y * size + x]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrMatrix) return false
        return version == other.version && size == other.size && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int {
        var r = version
        r = 31 * r + size
        r = 31 * r + modules.contentHashCode()
        return r
    }
}

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L/M, Versions 1–6).
 * 100% offline with zero external dependencies (no ZXing, no CDN).
 */
object OfflineQrEncoder {
    private data class VersionSpec(
        val version: Int,
        val totalDataCodewords: Int,
        val numBlocks: Int,
        val ecPerBlock: Int,
    ) {
        val dataPerBlock: Int get() = totalDataCodewords / numBlocks
        val byteCapacity: Int get() = totalDataCodewords - 2
    }

    private val LEVEL_M_SPECS = listOf(
        VersionSpec(1, 16, 1, 10),
        VersionSpec(2, 28, 1, 16),
        VersionSpec(3, 44, 1, 26),
        VersionSpec(4, 64, 2, 18),
        VersionSpec(5, 86, 2, 24),
        VersionSpec(6, 108, 4, 16),
    )

    private val LEVEL_L_SPECS = listOf(
        VersionSpec(1, 19, 1, 7),
        VersionSpec(2, 34, 1, 10),
        VersionSpec(3, 55, 1, 15),
        VersionSpec(4, 80, 1, 20),
        VersionSpec(5, 108, 1, 26),
        VersionSpec(6, 136, 2, 18),
    )

    private val ALIGNMENT_COORDS = arrayOf(
        intArrayOf(),
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
    )

    private val gfExp = IntArray(512)
    private val gfLog = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            gfExp[i] = x
            gfLog[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            gfExp[i] = gfExp[i - 255]
        }
    }

    fun encode(text: String, eccLevel: QrEccLevel = QrEccLevel.M): QrMatrix {
        val data = text.toByteArray(Charsets.UTF_8)
        val specs = if (eccLevel == QrEccLevel.M) LEVEL_M_SPECS else LEVEL_L_SPECS
        val spec = specs.firstOrNull { data.size <= it.byteCapacity }
            ?: if (eccLevel == QrEccLevel.M) {
                return encode(text, QrEccLevel.L)
            } else {
                throw IllegalArgumentException("Payload too long for QR v1-6 (${data.size} bytes)")
            }

        val dataCodewords = buildDataCodewords(data, spec.totalDataCodewords)
        val interleaved = buildInterleavedCodewords(dataCodewords, spec)
        val size = 17 + 4 * spec.version

        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)
        placeFunctionPatterns(spec.version, size, baseModules, isFunction)
        placeDataBits(size, interleaved, baseModules, isFunction)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = baseModules
        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(size, mask, candidate, isFunction)
            placeFormatInfo(size, eccLevel, mask, candidate)
            val penalty = computePenalty(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }
        // Keep bestMask referenced cleanly
        if (bestMask < 0) bestModules = baseModules
        return QrMatrix(version = spec.version, size = size, modules = bestModules)
    }

    private fun buildDataCodewords(payload: ByteArray, totalDataCw: Int): ByteArray {
        val bits = ArrayList<Boolean>(totalDataCw * 8)
        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bits += ((value ushr i) and 1) != 0
            }
        }
        // Byte mode indicator (0100) + 8-bit char count (versions 1..9)
        appendBits(0b0100, 4)
        appendBits(payload.size, 8)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        val capacityBits = totalDataCw * 8
        val terminator = minOf(4, capacityBits - bits.size)
        appendBits(0, terminator)
        while (bits.size % 8 != 0) bits += false

        val out = ByteArrayOutputStream(totalDataCw)
        var idx = 0
        while (idx < bits.size) {
            var byteVal = 0
            for (b in 0 until 8) {
                byteVal = (byteVal shl 1) or (if (bits[idx + b]) 1 else 0)
            }
            out.write(byteVal)
            idx += 8
        }
        var padToggle = true
        while (out.size() < totalDataCw) {
            out.write(if (padToggle) 0xEC else 0x11)
            padToggle = !padToggle
        }
        return out.toByteArray()
    }

    private fun buildInterleavedCodewords(dataCw: ByteArray, spec: VersionSpec): ByteArray {
        val dataBlocks = Array(spec.numBlocks) { b ->
            val start = b * spec.dataPerBlock
            dataCw.copyOfRange(start, start + spec.dataPerBlock)
        }
        val gen = rsGeneratorPoly(spec.ecPerBlock)
        val ecBlocks = Array(spec.numBlocks) { b ->
            rsRemainder(dataBlocks[b], gen, spec.ecPerBlock)
        }
        val out = ByteArrayOutputStream(spec.totalDataCodewords + spec.numBlocks * spec.ecPerBlock)
        for (i in 0 until spec.dataPerBlock) {
            for (b in 0 until spec.numBlocks) out.write(dataBlocks[b][i].toInt() and 0xFF)
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until spec.numBlocks) out.write(ecBlocks[b][i].toInt() and 0xFF)
        }
        return out.toByteArray()
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else gfExp[gfLog[a] + gfLog[b]]

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val factor = gfExp[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], factor)
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: ByteArray, gen: IntArray, ecLen: Int): ByteArray {
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            for (i in 0 until ecLen) {
                rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
            }
        }
        return ByteArray(ecLen) { rem[it].toByte() }
    }

    private fun placeFunctionPatterns(
        version: Int,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        fun setFn(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                val idx = r * size + c
                modules[idx] = dark
                isFunction[idx] = true
            }
        }

        // Finder patterns + separators
        fun drawFinder(topR: Int, topC: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = topR + dr
                    val c = topC + dc
                    if (r !in 0 until size || c !in 0 until size) continue
                    val dark = dr in 0..6 && dc in 0..6 && (
                        dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4)
                        )
                    setFn(r, c, dark)
                }
            }
        }
        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        // Timing patterns
        for (i in 8 until size - 8) {
            val dark = (i % 2 == 0)
            setFn(6, i, dark)
            setFn(i, 6, dark)
        }

        // Alignment patterns (v2..v6)
        val coords = ALIGNMENT_COORDS[version]
        for (rCenter in coords) {
            for (cCenter in coords) {
                if (isFunction[rCenter * size + cCenter]) continue
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val dist = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
                        setFn(rCenter + dr, cCenter + dc, dist != 1)
                    }
                }
            }
        }

        // Reserve format info strips
        for (i in 0..8) {
            if (i != 6) {
                setFn(8, i, false)
                setFn(i, 8, false)
            }
        }
        for (i in 0..7) {
            setFn(8, size - 1 - i, false)
            setFn(size - 1 - i, 8, false)
        }
        // Dark module
        setFn(4 * version + 9, 8, true)
    }

    private fun placeDataBits(
        size: Int,
        codewords: ByteArray,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        val totalBits = codewords.size * 8
        var bitIdx = 0
        var col = size - 1
        var upward = true
        while (col > 0) {
            if (col == 6) col--
            for (step in 0 until size) {
                val r = if (upward) size - 1 - step else step
                for (dc in 0..1) {
                    val c = col - dc
                    val pos = r * size + c
                    if (!isFunction[pos]) {
                        val dark = if (bitIdx < totalBits) {
                            val cw = codewords[bitIdx ushr 3].toInt() and 0xFF
                            ((cw ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[pos] = dark
                        bitIdx++
                    }
                }
            }
            upward = !upward
            col -= 2
        }
    }

    private fun applyMask(size: Int, mask: Int, modules: BooleanArray, isFunction: BooleanArray) {
        for (r in 0 until size) {
            for (c in 0 until size) {
                val idx = r * size + c
                if (isFunction[idx]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> ((r / 2) + (c / 3)) % 2 == 0
                    5 -> (r * c) % 2 + (r * c) % 3 == 0
                    6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0
                    else -> ((r + c) % 2 + (r * c) % 3) % 2 == 0
                }
                if (invert) modules[idx] = !modules[idx]
            }
        }
    }

    private fun placeFormatInfo(size: Int, eccLevel: QrEccLevel, mask: Int, modules: BooleanArray) {
        val data = (eccLevel.formatBits shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor (((rem ushr 9) and 1) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        fun bitAt(i: Int): Boolean = ((bits ushr i) and 1) != 0

        // First copy around top-left finder
        for (i in 0..5) modules[i * size + 8] = bitAt(i)
        modules[7 * size + 8] = bitAt(6)
        modules[8 * size + 8] = bitAt(7)
        modules[8 * size + 7] = bitAt(8)
        for (i in 9..14) modules[8 * size + (14 - i)] = bitAt(i)

        // Second copy along top-right & bottom-left finders
        for (i in 0..7) modules[8 * size + (size - 1 - i)] = bitAt(i)
        for (i in 8..14) modules[(size - 15 + i) * size + 8] = bitAt(i)
    }

    private fun computePenalty(size: Int, m: BooleanArray): Int {
        var penalty = 0
        // Rule 1: runs of >= 5 same color in rows/cols
        for (r in 0 until size) {
            var runColor = m[r * size]
            var runLen = 1
            for (c in 1 until size) {
                val cur = m[r * size + c]
                if (cur == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = cur
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (c in 0 until size) {
            var runColor = m[c]
            var runLen = 1
            for (r in 1 until size) {
                val cur = m[r * size + c]
                if (cur == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = cur
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        // Rule 2: 2x2 blocks
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = m[r * size + c]
                if (v == m[r * size + c + 1] && v == m[(r + 1) * size + c] && v == m[(r + 1) * size + c + 1]) {
                    penalty += 3
                }
            }
        }
        // Rule 4: dark/light balance
        var dark = 0
        for (v in m) if (v) dark++
        val pct = (dark * 100) / m.size
        val dev = kotlin.math.abs(pct - 50) / 5
        penalty += dev * 10
        return penalty
    }
}
