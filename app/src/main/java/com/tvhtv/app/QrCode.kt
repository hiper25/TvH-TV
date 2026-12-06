package com.tvhtv.app

import androidx.compose.runtime.Immutable
import java.nio.charset.StandardCharsets

@Immutable
class QrMatrix(
    val size: Int,
    private val modules: BooleanArray,
) {
    fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

/**
 * Self-contained ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..6, up to 134 bytes).
 * Zero external library dependencies; renders directly on Compose Canvas.
 */
object QrCode {
    private val DATA_CODEWORDS = intArrayOf(0, 19, 34, 55, 80, 108, 136)
    private val EC_PER_BLOCK = intArrayOf(0, 7, 10, 15, 20, 26, 18)
    private val NUM_BLOCKS = intArrayOf(0, 1, 1, 1, 1, 1, 2)
    private val ALIGN_POS = arrayOf(
        intArrayOf(),
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
    )

    // Precomputed 15-bit format info for ECC Level L (bits 01) + masks 0..7, XORed with 0x5412
    private val FORMAT_INFO_L = intArrayOf(
        0x77C4, 0x72F3, 0x7DAA, 0x789D, 0x662F, 0x6318, 0x6C41, 0x6976,
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var v = 1
        for (i in 0 until 255) {
            GF_EXP[i] = v
            GF_LOG[v] = i
            v = v shl 1
            if ((v and 0x100) != 0) v = v xor 0x11D
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun encode(text: String): QrMatrix? {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        // Byte mode header: 4 bits mode (0100) + 8 bits length = 12 bits -> need ceil((12 + 8*n)/8) bytes = n + 2
        val version = (1..6).firstOrNull { v -> bytes.size + 2 <= DATA_CODEWORDS[v] } ?: return null

        val dataCapacity = DATA_CODEWORDS[version]
        val ecLen = EC_PER_BLOCK[version]
        val blocks = NUM_BLOCKS[version]
        val size = 17 + version * 4

        // Build bit buffer
        val bits = BitBuffer()
        bits.append(0x4, 4) // Byte mode
        bits.append(bytes.size, 8)
        for (b in bytes) bits.append(b.toInt() and 0xFF, 8)
        val totalDataBits = dataCapacity * 8
        bits.append(0, minOf(4, totalDataBits - bits.size))
        while (bits.size % 8 != 0) bits.append(0, 1)
        var padToggle = false
        while (bits.size < totalDataBits) {
            bits.append(if (padToggle) 0x11 else 0xEC, 8)
            padToggle = !padToggle
        }

        val data = bits.toByteArray()
        val blockSize = dataCapacity / blocks
        val dataBlocks = Array(blocks) { idx ->
            data.copyOfRange(idx * blockSize, (idx + 1) * blockSize)
        }
        val ecBlocks = Array(blocks) { idx -> rsEncode(dataBlocks[idx], ecLen) }

        val finalBytes = ByteArray(dataCapacity + blocks * ecLen)
        var out = 0
        for (i in 0 until blockSize) {
            for (b in 0 until blocks) finalBytes[out++] = dataBlocks[b][i]
        }
        for (i in 0 until ecLen) {
            for (b in 0 until blocks) finalBytes[out++] = ecBlocks[b][i]
        }

        // Prepare function module map
        val isFunction = BooleanArray(size * size)
        val base = BooleanArray(size * size)

        fun setFn(x: Int, y: Int, dark: Boolean) {
            base[y * size + x] = dark
            isFunction[y * size + x] = true
        }

        // Finder patterns + separators
        drawFinder(size, 0, 0, ::setFn)
        drawFinder(size, size - 7, 0, ::setFn)
        drawFinder(size, 0, size - 7, ::setFn)

        // Timing patterns
        for (i in 8 until size - 8) {
            setFn(i, 6, i % 2 == 0)
            setFn(6, i, i % 2 == 0)
        }

        // Alignment patterns
        val align = ALIGN_POS[version]
        for (cy in align) {
            for (cx in align) {
                if ((cx == 6 && cy == 6) || (cx == 6 && cy == size - 7) || (cx == size - 7 && cy == 6)) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val d = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                        setFn(cx + dx, cy + dy, d != 1)
                    }
                }
            }
        }

        // Reserve format info areas + fixed dark module
        for (i in 0..8) {
            if (i != 6) {
                setFn(8, i, false)
                setFn(i, 8, false)
            }
        }
        for (i in 0 until 8) setFn(size - 1 - i, 8, false)
        for (i in 0 until 7) setFn(8, size - 1 - i, false)
        setFn(8, size - 8, true)

        // Place data bits in zigzag columns
        var bitIdx = 0
        val totalBits = finalBytes.size * 8
        var upward = true
        var col = size - 1
        while (col >= 1) {
            if (col == 6) col--
            for (step in 0 until size) {
                val y = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val x = col - dx
                    if (!isFunction[y * size + x]) {
                        val bit = if (bitIdx < totalBits) {
                            ((finalBytes[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else false
                        base[y * size + x] = bit
                        bitIdx++
                    }
                }
            }
            upward = !upward
            col -= 2
        }

        // Evaluate all 8 masks and pick the lowest penalty
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestGrid = base
        for (mask in 0..7) {
            val candidate = base.copyOf()
            for (y in 0 until size) {
                for (x in 0 until size) {
                    if (!isFunction[y * size + x] && maskBit(mask, x, y)) {
                        candidate[y * size + x] = !candidate[y * size + x]
                    }
                }
            }
            writeFormat(candidate, size, FORMAT_INFO_L[mask])
            val penalty = scorePenalty(candidate, size)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestGrid = candidate
            }
        }
        return QrMatrix(size, bestGrid)
    }

    private fun drawFinder(size: Int, ox: Int, oy: Int, setFn: (Int, Int, Boolean) -> Unit) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val x = ox + dx
                val y = oy + dy
                if (x !in 0 until size || y !in 0 until size) continue
                val dark = dx in 0..6 && dy in 0..6 &&
                    (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4))
                setFn(x, y, dark)
            }
        }
    }

    private fun writeFormat(grid: BooleanArray, size: Int, formatBits: Int) {
        fun bit(i: Int) = ((formatBits ushr i) and 1) != 0
        // Around top-left finder
        for (i in 0..5) grid[i * size + 8] = bit(i)
        grid[7 * size + 8] = bit(6)
        grid[8 * size + 8] = bit(7)
        grid[8 * size + 7] = bit(8)
        for (i in 9..14) grid[8 * size + (14 - i)] = bit(i)
        // Bottom-left & top-right
        for (i in 0..7) grid[8 * size + (size - 1 - i)] = bit(i)
        for (i in 8..14) grid[(size - 15 + i) * size + 8] = bit(i)
        grid[(size - 8) * size + 8] = true
    }

    private fun maskBit(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> ((y / 2) + (x / 3)) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
    }

    private fun scorePenalty(grid: BooleanArray, size: Int): Int {
        var penalty = 0
        // Run lengths in rows & columns
        for (y in 0 until size) {
            var run = 1
            for (x in 1 until size) {
                if (grid[y * size + x] == grid[y * size + x - 1]) {
                    run++
                } else {
                    if (run >= 5) penalty += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) penalty += 3 + (run - 5)
        }
        for (x in 0 until size) {
            var run = 1
            for (y in 1 until size) {
                if (grid[y * size + x] == grid[(y - 1) * size + x]) {
                    run++
                } else {
                    if (run >= 5) penalty += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) penalty += 3 + (run - 5)
        }
        // 2x2 blocks
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = grid[y * size + x]
                if (c == grid[y * size + x + 1] && c == grid[(y + 1) * size + x] && c == grid[(y + 1) * size + x + 1]) {
                    penalty += 3
                }
            }
        }
        return penalty
    }

    private fun rsEncode(data: ByteArray, ecLen: Int): ByteArray {
        val gen = IntArray(ecLen + 1)
        gen[0] = 1
        var deg = 0
        for (i in 0 until ecLen) {
            val factor = GF_EXP[i]
            for (j in deg downTo 0) {
                gen[j + 1] = gen[j + 1] xor gfMul(gen[j], factor)
            }
            deg++
        }
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            if (factor != 0) {
                for (j in 0 until ecLen) {
                    rem[j] = rem[j] xor gfMul(gen[j + 1], factor)
                }
            }
        }
        return ByteArray(ecLen) { rem[it].toByte() }
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

    private class BitBuffer {
        private val bytes = ArrayList<Byte>(64)
        var size: Int = 0
            private set

        fun append(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                val bit = (value ushr i) and 1
                if (size % 8 == 0) bytes.add(0)
                if (bit != 0) {
                    val idx = size ushr 3
                    bytes[idx] = (bytes[idx].toInt() or (1 shl (7 - (size and 7)))).toByte()
                }
                size++
            }
        }

        fun toByteArray(): ByteArray = ByteArray(bytes.size) { bytes[it] }
    }
}
