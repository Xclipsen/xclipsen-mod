package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

internal class Vp8lDecoder private constructor(private val data: ByteArray, private var pos: Int) {
    private var bits = 0L
    private var count = 0

    private fun fill() {
        while (count <= 56) {
            require(pos < data.size + 8) { "truncated WebP" }
            val byte = if (pos < data.size) data[pos].toInt() and 255 else 0
            pos++
            bits = bits or (byte.toLong() shl count)
            count += 8
        }
    }
    fun read(n: Int): Int {
        if (n == 0) return 0
        if (count < n) fill()
        val value = (bits and ((1L shl n) - 1)).toInt()
        bits = bits ushr n
        count -= n
        return value
    }
    fun peek(n: Int): Int {
        if (count < n) fill()
        return (bits and ((1L shl n) - 1)).toInt()
    }
    fun skip(n: Int) { bits = bits ushr n; count -= n }

    private class Code(lengths: IntArray) {
        private var single = -1
        private val counts = IntArray(16)
        private val symbols: IntArray
        private val table = IntArray(1 shl ROOT)

        init {
            var used = 0
            var last = 0
            for ((symbol, length) in lengths.withIndex()) if (length > 0) { counts[length]++; used++; last = symbol }
            require(used > 0) { "empty prefix code" }
            symbols = IntArray(used)
            if (used == 1) single = last
            else {
                var left = 1
                for (length in 1..15) { left = (left shl 1) - counts[length]; require(left >= 0) { "oversubscribed prefix code" } }
                require(left == 0) { "incomplete prefix code" }
                val offsets = IntArray(16)
                val next = IntArray(16)
                var code = 0
                for (length in 1..15) {
                    offsets[length] = offsets[length - 1] + counts[length - 1]
                    code = (code + counts[length - 1]) shl 1
                    next[length] = code
                }
                for ((symbol, length) in lengths.withIndex()) {
                    if (length == 0) continue
                    symbols[offsets[length]++] = symbol
                    val canonical = next[length]++
                    if (length > ROOT) continue
                    // Table is indexed by upcoming stream bits, which arrive code-MSB first.
                    var i = Integer.reverse(canonical) ushr (32 - length)
                    while (i < table.size) { table[i] = (length shl 16) or symbol; i += 1 shl length }
                }
            }
        }

        fun decode(reader: Vp8lDecoder): Int {
            if (single >= 0) return single
            val entry = table[reader.peek(ROOT)]
            if (entry != 0) { reader.skip(entry ushr 16); return entry and 0xffff }
            var code = 0
            var first = 0
            var index = 0
            for (length in 1..15) {
                code = code or reader.read(1)
                val n = counts[length]
                if (code - first < n) return symbols[index + code - first]
                index += n
                first = (first + n) shl 1
                code = code shl 1
            }
            throw IllegalArgumentException("invalid prefix code")
        }
    }

    private class Group(val green: Code, val red: Code, val blue: Code, val alpha: Code, val distance: Code)

    private fun readCode(alphabet: Int): Code {
        val lengths = IntArray(alphabet)
        if (read(1) == 1) {
            val symbolCount = read(1) + 1
            val first = read(if (read(1) == 1) 8 else 1)
            require(first < alphabet) { "invalid prefix symbol" }
            lengths[first] = 1
            if (symbolCount == 2) {
                val second = read(8)
                require(second < alphabet) { "invalid prefix symbol" }
                lengths[second] = 1
            }
            return Code(lengths)
        }
        val codeLengthLengths = IntArray(19)
        repeat(read(4) + 4) { codeLengthLengths[CODE_LENGTH_ORDER[it]] = read(3) }
        val codeLengthCode = Code(codeLengthLengths)
        var remaining = alphabet
        if (read(1) == 1) {
            remaining = 2 + read(2 + 2 * read(3))
            require(remaining <= alphabet) { "invalid prefix code size" }
        }
        var symbol = 0
        var previous = 8
        while (symbol < alphabet && remaining-- > 0) {
            val length = codeLengthCode.decode(this)
            if (length < 16) {
                lengths[symbol++] = length
                if (length != 0) previous = length
            } else {
                val repeat = when (length) { 16 -> 3 + read(2); 17 -> 3 + read(3); else -> 11 + read(7) }
                require(symbol + repeat <= alphabet) { "prefix code length overflow" }
                lengths.fill(if (length == 16) previous else 0, symbol, symbol + repeat)
                symbol += repeat
            }
        }
        return Code(lengths)
    }

    private fun prefixValue(code: Int): Int {
        if (code < 4) return code + 1
        val extra = (code - 2) shr 1
        return ((2 + (code and 1)) shl extra) + read(extra) + 1
    }

    private fun decodeImage(width: Int, height: Int, main: Boolean): IntArray {
        var cacheBits = 0
        if (read(1) == 1) {
            cacheBits = read(4)
            require(cacheBits in 1..11) { "invalid color cache" }
        }
        var groupBits = 0
        var groupWidth = 0
        var groupMap: IntArray? = null
        var groupCount = 1
        if (main && read(1) == 1) {
            groupBits = read(3) + 2
            groupWidth = subSize(width, groupBits)
            groupMap = decodeImage(groupWidth, subSize(height, groupBits), false)
            for (i in groupMap.indices) {
                groupMap[i] = (groupMap[i] ushr 8) and 0xffff
                groupCount = maxOf(groupCount, groupMap[i] + 1)
            }
            require(groupCount <= 4096) { "too many prefix code groups" }
        }
        val cacheSize = if (cacheBits > 0) 1 shl cacheBits else 0
        val groups = Array(groupCount) {
            Group(readCode(280 + cacheSize), readCode(256), readCode(256), readCode(256), readCode(40))
        }

        val out = IntArray(width * height)
        val cache = if (cacheBits > 0) IntArray(cacheSize) else null
        var cached = 0
        var position = 0
        while (position < out.size) {
            val group = if (groupMap == null) groups[0] else {
                val x = position % width
                val y = position / width
                groups[groupMap[(y shr groupBits) * groupWidth + (x shr groupBits)]]
            }
            val green = group.green.decode(this)
            when {
                green < 256 -> {
                    val red = group.red.decode(this)
                    val blue = group.blue.decode(this)
                    val alpha = group.alpha.decode(this)
                    out[position++] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                }
                green < 280 -> {
                    val length = prefixValue(green - 256)
                    val plane = prefixValue(group.distance.decode(this))
                    val distance = if (plane > 120) plane - 120
                        else maxOf(1, DISTANCE_MAP[2 * plane - 2] + DISTANCE_MAP[2 * plane - 1] * width)
                    require(distance <= position && length <= out.size - position) { "invalid WebP back-reference" }
                    repeat(length) { out[position] = out[position - distance]; position++ }
                }
                else -> {
                    val palette = cache ?: throw IllegalArgumentException("color cache symbol without cache")
                    while (cached < position) { val c = out[cached++]; palette[(0x1e35a7bd * c) ushr (32 - cacheBits)] = c }
                    out[position++] = palette[green - 280]
                }
            }
        }
        return out
    }

    private class Transform(val type: Int, val width: Int, val bits: Int, val data: IntArray?)

    private fun decodeMain(): Triple<Int, Int, IntArray> {
        val width = read(14) + 1
        val height = read(14) + 1
        read(1)
        require(read(3) == 0) { "unsupported VP8L version" }
        val transforms = ArrayList<Transform>(4)
        var seen = 0
        var xsize = width
        while (read(1) == 1) {
            val type = read(2)
            require(seen and (1 shl type) == 0) { "repeated WebP transform" }
            seen = seen or (1 shl type)
            when (type) {
                0, 1 -> {
                    val bits = read(3) + 2
                    transforms += Transform(type, xsize, bits, decodeImage(subSize(xsize, bits), subSize(height, bits), false))
                }
                2 -> transforms += Transform(2, xsize, 0, null)
                else -> {
                    val size = read(8) + 1
                    val table = decodeImage(size, 1, false)
                    for (i in 1 until size) table[i] = add(table[i], table[i - 1])
                    val bits = when { size <= 2 -> 3; size <= 4 -> 2; size <= 16 -> 1; else -> 0 }
                    transforms += Transform(3, xsize, bits, table)
                    xsize = subSize(xsize, bits)
                }
            }
        }
        var pixels = decodeImage(xsize, height, true)
        for (transform in transforms.asReversed()) pixels = invert(transform, pixels, height)
        require(pos - count / 8 <= data.size) { "truncated WebP" }
        return Triple(width, height, pixels)
    }

    private fun invert(t: Transform, p: IntArray, height: Int): IntArray {
        val w = t.width
        when (t.type) {
            0 -> {
                val blocks = subSize(w, t.bits)
                val modes = t.data!!
                for (y in 0 until height) for (x in 0 until w) {
                    val i = y * w + x
                    val prediction = when {
                        y == 0 -> if (x == 0) BLACK else p[i - 1]
                        x == 0 -> p[i - w]
                        // Rightmost TR (i - w + 1) is this row's already-decoded first pixel, as specified.
                        else -> predict((modes[(y shr t.bits) * blocks + (x shr t.bits)] shr 8) and 15, p[i - 1], p[i - w], p[i - w - 1], p[i - w + 1])
                    }
                    p[i] = add(p[i], prediction)
                }
            }
            1 -> {
                val blocks = subSize(w, t.bits)
                val elements = t.data!!
                for (y in 0 until height) for (x in 0 until w) {
                    val i = y * w + x
                    val e = elements[(y shr t.bits) * blocks + (x shr t.bits)]
                    val argb = p[i]
                    val green = (argb shr 8).toByte().toInt()
                    val red = ((argb shr 16) + ((e.toByte() * green) shr 5)) and 255
                    var blue = (argb + (((e shr 8).toByte() * green) shr 5)) and 255
                    blue = (blue + (((e shr 16).toByte() * red.toByte()) shr 5)) and 255
                    p[i] = (argb and 0xff00ff00.toInt()) or (red shl 16) or blue
                }
            }
            2 -> for (i in p.indices) {
                val argb = p[i]
                val green = (argb shr 8) and 255
                p[i] = (argb and 0xff00ff00.toInt()) or ((((argb shr 16) + green) and 255) shl 16) or ((argb + green) and 255)
            }
            else -> {
                val table = t.data!!
                val packedWidth = subSize(w, t.bits)
                val perPixel = 8 shr t.bits
                val mask = (1 shl perPixel) - 1
                val out = IntArray(w * height)
                for (y in 0 until height) for (x in 0 until w) {
                    val packed = p[y * packedWidth + (x shr t.bits)] shr 8
                    val index = (packed shr ((x and ((1 shl t.bits) - 1)) * perPixel)) and mask
                    out[y * w + x] = if (index < table.size) table[index] else 0
                }
                return out
            }
        }
        return p
    }

    companion object {
        private const val ROOT = 8
        private const val BLACK = 0xff000000.toInt()
        private val CODE_LENGTH_ORDER = intArrayOf(17, 18, 0, 1, 2, 3, 4, 5, 16, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15)
        // Flattened (dx, dy) pairs for the 120 short distance codes, RFC 9649 section 4.2.2.
        private val DISTANCE_MAP = intArrayOf(
            0, 1, 1, 0, 1, 1, -1, 1, 0, 2, 2, 0, 1, 2, -1, 2, 2, 1, -2, 1, 2, 2, -2, 2, 0, 3, 3, 0,
            1, 3, -1, 3, 3, 1, -3, 1, 2, 3, -2, 3, 3, 2, -3, 2, 0, 4, 4, 0, 1, 4, -1, 4, 4, 1, -4, 1,
            3, 3, -3, 3, 2, 4, -2, 4, 4, 2, -4, 2, 0, 5, 3, 4, -3, 4, 4, 3, -4, 3, 5, 0, 1, 5, -1, 5,
            5, 1, -5, 1, 2, 5, -2, 5, 5, 2, -5, 2, 4, 4, -4, 4, 3, 5, -3, 5, 5, 3, -5, 3, 0, 6, 6, 0,
            1, 6, -1, 6, 6, 1, -6, 1, 2, 6, -2, 6, 6, 2, -6, 2, 4, 5, -4, 5, 5, 4, -5, 4, 3, 6, -3, 6,
            6, 3, -6, 3, 0, 7, 7, 0, 1, 7, -1, 7, 5, 5, -5, 5, 7, 1, -7, 1, 4, 6, -4, 6, 6, 4, -6, 4,
            2, 7, -2, 7, 7, 2, -7, 2, 3, 7, -3, 7, 7, 3, -7, 3, 5, 6, -5, 6, 6, 5, -6, 5, 8, 0, 4, 7,
            -4, 7, 7, 4, -7, 4, 8, 1, 8, 2, 6, 6, -6, 6, 8, 3, 5, 7, -5, 7, 7, 5, -7, 5, 8, 4, 6, 7,
            -6, 7, 7, 6, -7, 6, 8, 5, 7, 7, -7, 7, 8, 6, 8, 7,
        )
        private fun subSize(size: Int, bits: Int) = (size + (1 shl bits) - 1) shr bits

        private fun add(a: Int, b: Int) =
            (((a and 0xff00ff00.toInt()) + (b and 0xff00ff00.toInt())) and 0xff00ff00.toInt()) or
                (((a and 0x00ff00ff) + (b and 0x00ff00ff)) and 0x00ff00ff)

        private fun average(a: Int, b: Int) = (((a xor b) and 0xfefefefe.toInt()) ushr 1) + (a and b)

        private fun channel(c: Int, shift: Int) = (c ushr shift) and 255

        private fun predict(mode: Int, l: Int, t: Int, tl: Int, tr: Int): Int = when (mode) {
            1 -> l
            2 -> t
            3 -> tr
            4 -> tl
            5 -> average(average(l, tr), t)
            6 -> average(l, tl)
            7 -> average(l, t)
            8 -> average(tl, t)
            9 -> average(t, tr)
            10 -> average(average(l, tl), average(t, tr))
            11 -> {
                var toLeft = 0
                var toTop = 0
                for (s in 0..24 step 8) {
                    toLeft += kotlin.math.abs(channel(t, s) - channel(tl, s))
                    toTop += kotlin.math.abs(channel(l, s) - channel(tl, s))
                }
                if (toLeft < toTop) l else t
            }
            12 -> perChannel { s -> channel(l, s) + channel(t, s) - channel(tl, s) }
            13 -> { val a = average(l, t); perChannel { s -> channel(a, s) + (channel(a, s) - channel(tl, s)) / 2 } }
            else -> BLACK
        }

        private inline fun perChannel(value: (Int) -> Int): Int {
            var out = 0
            for (s in 0..24 step 8) out = out or (value(s).coerceIn(0, 255) shl s)
            return out
        }

        /** [data] is a whole RIFF file whose VP8L signature byte sits at offset 20. */
        fun decode(data: ByteArray): Triple<Int, Int, IntArray> = Vp8lDecoder(data, 21).decodeMain()
    }
}
