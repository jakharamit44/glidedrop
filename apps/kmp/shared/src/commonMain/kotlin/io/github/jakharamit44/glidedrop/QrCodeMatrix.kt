package io.github.jakharamit44.glidedrop

/**
 * Pure-Kotlin ISO/IEC 18004 QR code matrix generator (Byte mode, Error Correction Level L,
 * Versions 1..15 — up to 520 UTF-8 bytes) with zero third-party dependencies.
 */
object QrCodeMatrix {

    data class Matrix(val size: Int, private val dark: BooleanArray) {
        fun isDark(row: Int, col: Int): Boolean =
            row in 0 until size && col in 0 until size && dark[row * size + col]
    }

    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecPerBlock: Int,
        val g1Blocks: Int,
        val g1DataCw: Int,
        val g2Blocks: Int,
        val g2DataCw: Int,
        val alignCoords: IntArray
    ) {
        val totalDataCodewords: Int get() = g1Blocks * g1DataCw + g2Blocks * g2DataCw
    }

    // Standard ISO/IEC 18004 Table 9 specs for Error Correction Level L, Versions 1..15.
    private val VERSION_SPECS = arrayOf(
        VersionSpec(1, 26, 7, 1, 19, 0, 0, intArrayOf()),
        VersionSpec(2, 44, 10, 1, 34, 0, 0, intArrayOf(6, 18)),
        VersionSpec(3, 70, 15, 1, 55, 0, 0, intArrayOf(6, 22)),
        VersionSpec(4, 100, 20, 1, 80, 0, 0, intArrayOf(6, 26)),
        VersionSpec(5, 134, 26, 1, 108, 0, 0, intArrayOf(6, 30)),
        VersionSpec(6, 172, 18, 2, 68, 0, 0, intArrayOf(6, 34)),
        VersionSpec(7, 196, 20, 2, 78, 0, 0, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 24, 2, 97, 0, 0, intArrayOf(6, 24, 42)),
        VersionSpec(9, 292, 30, 2, 116, 0, 0, intArrayOf(6, 26, 46)),
        VersionSpec(10, 346, 18, 2, 68, 2, 69, intArrayOf(6, 28, 50)),
        VersionSpec(11, 404, 20, 4, 81, 0, 0, intArrayOf(6, 30, 54)),
        VersionSpec(12, 466, 24, 2, 92, 2, 93, intArrayOf(6, 32, 58)),
        VersionSpec(13, 532, 26, 4, 107, 0, 0, intArrayOf(6, 34, 62)),
        VersionSpec(14, 581, 30, 3, 115, 1, 116, intArrayOf(6, 26, 46, 66)),
        VersionSpec(15, 655, 22, 5, 87, 1, 88, intArrayOf(6, 26, 48, 70))
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x >= 256) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val root = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: IntArray, ecLen: Int): IntArray {
        val gen = rsGeneratorPoly(ecLen)
        val rem = IntArray(data.size + ecLen)
        data.copyInto(rem, 0)
        for (i in data.indices) {
            val factor = rem[i]
            if (factor != 0) {
                for (j in gen.indices) {
                    rem[i + j] = rem[i + j] xor gfMul(gen[j], factor)
                }
            }
        }
        return rem.copyOfRange(data.size, data.size + ecLen)
    }

    fun encode(text: String): Matrix {
        val payload = text.encodeToByteArray()
        val spec = VERSION_SPECS.firstOrNull { vs ->
            val lenBits = if (vs.version <= 9) 8 else 16
            val dataBitsNeeded = 4 + lenBits + payload.size * 8
            dataBitsNeeded <= vs.totalDataCodewords * 8
        } ?: throw IllegalArgumentException("Payload exceeds max supported QR capacity (${payload.size} bytes)")

        val totalBits = spec.totalDataCodewords * 8
        val bits = IntArray(totalBits)
        var bitPos = 0

        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                if (bitPos < totalBits) {
                    bits[bitPos++] = (value ushr i) and 1
                }
            }
        }

        // Byte mode indicator 0100 + character count
        appendBits(0b0100, 4)
        appendBits(payload.size, if (spec.version <= 9) 8 else 16)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        val terminator = minOf(4, totalBits - bitPos)
        appendBits(0, terminator)
        while (bitPos % 8 != 0) {
            appendBits(0, 1)
        }
        var padIdx = 0
        while (bitPos < totalBits) {
            appendBits(if ((padIdx and 1) == 0) 0xEC else 0x11, 8)
            padIdx++
        }

        val dataCw = IntArray(spec.totalDataCodewords) { idx ->
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or bits[idx * 8 + b]
            }
            v
        }

        // Split into RS blocks & interleave
        val blocksData = ArrayList<IntArray>(spec.g1Blocks + spec.g2Blocks)
        val blocksEc = ArrayList<IntArray>(spec.g1Blocks + spec.g2Blocks)
        var offset = 0
        for (i in 0 until spec.g1Blocks) {
            val slice = dataCw.copyOfRange(offset, offset + spec.g1DataCw)
            offset += spec.g1DataCw
            blocksData.add(slice)
            blocksEc.add(rsRemainder(slice, spec.ecPerBlock))
        }
        for (i in 0 until spec.g2Blocks) {
            val slice = dataCw.copyOfRange(offset, offset + spec.g2DataCw)
            offset += spec.g2DataCw
            blocksData.add(slice)
            blocksEc.add(rsRemainder(slice, spec.ecPerBlock))
        }

        val finalCw = ArrayList<Int>(spec.totalCodewords)
        val maxDataLen = maxOf(spec.g1DataCw, spec.g2DataCw)
        for (col in 0 until maxDataLen) {
            for (blk in blocksData) {
                if (col < blk.size) finalCw.add(blk[col])
            }
        }
        for (col in 0 until spec.ecPerBlock) {
            for (ec in blocksEc) {
                finalCw.add(ec[col])
            }
        }

        val size = 17 + spec.version * 4
        val fixed = BooleanArray(size * size)
        val baseModules = BooleanArray(size * size)

        fun setFunction(r: Int, c: Int, isDark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                fixed[r * size + c] = true
                baseModules[r * size + c] = isDark
            }
        }

        fun drawFinder(top: Int, left: Int) {
            for (dy in -1..7) {
                for (dx in -1..7) {
                    val r = top + dy
                    val c = left + dx
                    if (r !in 0 until size || c !in 0 until size) continue
                    val dark = dy in 0..6 && dx in 0..6 &&
                        (dy == 0 || dy == 6 || dx == 0 || dx == 6 || (dy in 2..4 && dx in 2..4))
                    setFunction(r, c, dark)
                }
            }
        }

        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        for (i in 8 until size - 8) {
            val d = (i and 1) == 0
            setFunction(6, i, d)
            setFunction(i, 6, d)
        }

        for (ry in spec.alignCoords) {
            for (rx in spec.alignCoords) {
                if (fixed[ry * size + rx]) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dark = dy == -2 || dy == 2 || dx == -2 || dx == 2 || (dy == 0 && dx == 0)
                        setFunction(ry + dy, rx + dx, dark)
                    }
                }
            }
        }

        // Reserve format bits + dark module
        for (i in 0..8) {
            if (i != 6) {
                setFunction(8, i, false)
                setFunction(i, 8, false)
            }
        }
        for (i in 0..7) {
            setFunction(8, size - 1 - i, false)
            if (i < 7) setFunction(size - 1 - i, 8, false)
        }
        setFunction(size - 8, 8, true)

        if (spec.version >= 7) {
            val verBits = bchVersionBits(spec.version)
            for (i in 0 until 18) {
                val bit = ((verBits ushr i) and 1) == 1
                val a = i / 3
                val b = size - 11 + (i % 3)
                setFunction(a, b, bit)
                setFunction(b, a, bit)
            }
        }

        // Place data bits in zigzag
        var cwIdx = 0
        var cwBit = 7
        var upward = true
        var col = size - 1
        while (col > 0) {
            if (col == 6) col--
            for (step in 0 until size) {
                val r = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val c = col - dx
                    if (fixed[r * size + c]) continue
                    val dark = if (cwIdx < finalCw.size) ((finalCw[cwIdx] ushr cwBit) and 1) == 1 else false
                    baseModules[r * size + c] = dark
                    cwBit--
                    if (cwBit < 0) {
                        cwBit = 7
                        cwIdx++
                    }
                }
            }
            upward = !upward
            col -= 2
        }

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestGrid = BooleanArray(0)

        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            for (r in 0 until size) {
                for (c in 0 until size) {
                    if (!fixed[r * size + c] && maskCondition(mask, r, c)) {
                        candidate[r * size + c] = !candidate[r * size + c]
                    }
                }
            }
            applyFormatBits(candidate, size, mask)
            val p = penaltyScore(candidate, size)
            if (p < bestPenalty) {
                bestPenalty = p
                bestMask = mask
                bestGrid = candidate
            }
        }
        return Matrix(size, bestGrid)
    }

    private fun maskCondition(mask: Int, r: Int, c: Int): Boolean = when (mask) {
        0 -> ((r + c) and 1) == 0
        1 -> (r and 1) == 0
        2 -> (c % 3) == 0
        3 -> ((r + c) % 3) == 0
        4 -> (((r / 2) + (c / 3)) and 1) == 0
        5 -> ((r * c) and 1) + ((r * c) % 3) == 0
        6 -> ((((r * c) and 1) + ((r * c) % 3)) and 1) == 0
        else -> ((((r + c) and 1) + ((r * c) % 3)) and 1) == 0
    }

    private fun applyFormatBits(grid: BooleanArray, size: Int, mask: Int) {
        // Error correction level L = 01
        val data = (0b01 shl 3) or mask
        var rem = data shl 10
        for (i in 14 downTo 10) {
            if (((rem ushr i) and 1) != 0) {
                rem = rem xor (0b10100110111 shl (i - 10))
            }
        }
        val format = ((data shl 10) or rem) xor 0b101010000010010
        for (i in 0 until 6) grid[8 * size + i] = ((format ushr i) and 1) == 1
        grid[8 * size + 7] = ((format ushr 6) and 1) == 1
        grid[8 * size + 8] = ((format ushr 7) and 1) == 1
        grid[7 * size + 8] = ((format ushr 8) and 1) == 1
        for (i in 9 until 15) grid[(14 - i) * size + 8] = ((format ushr i) and 1) == 1

        for (i in 0 until 8) grid[(size - 1 - i) * size + 8] = ((format ushr i) and 1) == 1
        for (i in 8 until 15) grid[8 * size + (size - 15 + i)] = ((format ushr i) and 1) == 1
    }

    private fun bchVersionBits(version: Int): Int {
        var rem = version shl 12
        for (i in 17 downTo 12) {
            if (((rem ushr i) and 1) != 0) {
                rem = rem xor (0b1111100100101 shl (i - 12))
            }
        }
        return (version shl 12) or rem
    }

    private fun penaltyScore(grid: BooleanArray, size: Int): Int {
        var score = 0
        for (r in 0 until size) {
            var runCol = 1
            var runRow = 1
            for (c in 1 until size) {
                if (grid[r * size + c] == grid[r * size + c - 1]) runRow++ else {
                    if (runRow >= 5) score += 3 + (runRow - 5)
                    runRow = 1
                }
                if (grid[c * size + r] == grid[(c - 1) * size + r]) runCol++ else {
                    if (runCol >= 5) score += 3 + (runCol - 5)
                    runCol = 1
                }
            }
            if (runRow >= 5) score += 3 + (runRow - 5)
            if (runCol >= 5) score += 3 + (runCol - 5)
        }
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val b = grid[r * size + c]
                if (b == grid[r * size + c + 1] &&
                    b == grid[(r + 1) * size + c] &&
                    b == grid[(r + 1) * size + c + 1]
                ) {
                    score += 3
                }
            }
        }
        var darkCount = 0
        for (v in grid) if (v) darkCount++
        val pct = (darkCount * 100) / (size * size)
        val dev = kotlin.math.abs(pct - 50) / 5
        return score + dev * 10
    }
}
