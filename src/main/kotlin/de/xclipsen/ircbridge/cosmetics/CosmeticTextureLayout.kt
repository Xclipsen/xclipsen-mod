package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

/** Keeps full particle atlases separate from the smaller vertically animated model frames. */
internal object CosmeticTextureLayout {
    const val MAX_FRAME_SIZE = 2_048
    const val MAX_SOURCE_HEIGHT = 8_192

    fun frameIndex(ageInTicks: Float, count: Int, durations: IntArray?): Int {
        if (count == 1) return 0
        if (durations != null) {
            require(durations.size == count && durations.all { it in 1..1200 })
            var tick = Math.floorMod(kotlin.math.floor(ageInTicks).toInt(), durations.sum())
            for (index in durations.indices) {
                if (tick < durations[index]) return index
                tick -= durations[index]
            }
        }
        return Math.floorMod(kotlin.math.floor(ageInTicks * 1.5f).toInt(), count)
    }

    fun frameCount(width: Int, height: Int, declaredHeight: Int, animateModel: Boolean): Int {
        require(width in 1..MAX_FRAME_SIZE && height in 1..MAX_SOURCE_HEIGHT) {
            "cosmetic source texture dimensions are invalid"
        }
        require(declaredHeight in 1..MAX_FRAME_SIZE) { "cosmetic declared texture height is invalid" }
        val count = if (animateModel) (height / declaredHeight).coerceAtLeast(1) else 1
        val maximumHeight = if (animateModel) MAX_FRAME_SIZE else MAX_SOURCE_HEIGHT
        require(height / count in 1..maximumHeight) { "cosmetic texture frame dimensions are invalid" }
        return count
    }
}
