package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import com.mojang.blaze3d.platform.NativeImage
import de.xclipsen.ircbridge.cosmetics.EssentialCubeCompiler.FaceUv
import net.minecraft.util.ARGB
import kotlin.math.floor

/**
 * Compact CPU-side copy of the texture alpha needed by preview picking.
 *
 * Geometry alone is not a valid hit shape for thin cosmetics such as wings: most of each plane
 * can be transparent artwork padding. Sampling the same animated texture frame prevents those
 * invisible rectangles from stealing hover from the visible cosmetic underneath.
 */
internal class CosmeticTextureHitMask private constructor(
    private val width: Int,
    private val frameHeight: Int,
    private val frameCount: Int,
    private var artworkPixels: LongArray?,
    private val renderedPixels: LongArray,
) {
    @JvmOverloads
    fun hasArtwork(uv: FaceUv, uvWidth: Float = width.toFloat(), uvHeight: Float = frameHeight.toFloat()): Boolean {
        val scaleX = width / uvWidth
        val scaleY = frameHeight / uvHeight
        val pixels = checkNotNull(artworkPixels) { "artwork map has already been released" }
        val minX = floor(minOf(uv.u1, uv.u2) * scaleX).toInt().coerceAtLeast(0)
        val maxX = kotlin.math.ceil(maxOf(uv.u1, uv.u2) * scaleX).toInt().coerceAtMost(width)
        val minY = floor(minOf(uv.v1, uv.v2) * scaleY).toInt().coerceAtLeast(0)
        val maxY = kotlin.math.ceil(maxOf(uv.v1, uv.v2) * scaleY).toInt().coerceAtMost(frameHeight)
        if (minX >= maxX || minY >= maxY) return false
        for (frame in 0 until frameCount) {
            val frameOffset = frame * frameHeight
            for (y in minY until maxY) {
                val rowOffset = (frameOffset + y) * width
                for (x in minX until maxX) {
                    if (pixels.isSet(rowOffset + x)) return true
                }
            }
        }
        return false
    }

    /** Releases the temporary non-zero-alpha map after zero-thickness UV repair is compiled. */
    fun releaseArtworkMap() {
        artworkPixels = null
    }

    /** Matches Minecraft's entity alpha-cutout threshold used by both preview material paths. */
    fun isRendered(u: Float, v: Float, frameIndex: Int): Boolean {
        if (!u.isFinite() || !v.isFinite()) return false
        val x = floor(u * width).toInt().coerceIn(0, width - 1)
        val y = floor(v * frameHeight).toInt().coerceIn(0, frameHeight - 1)
        val frame = Math.floorMod(frameIndex, frameCount)
        return renderedPixels.isSet((frame * frameHeight + y) * width + x)
    }

    private fun LongArray.isSet(index: Int): Boolean =
        this[index ushr WORD_SHIFT] and (1L shl (index and WORD_MASK)) != 0L

    companion object {
        private const val WORD_SHIFT = 6
        private const val WORD_MASK = 63
        // RenderPipelines' entity cutout discards alpha below 0.1: ceil(255 * 0.1) = 26.
        private const val RENDERED_ALPHA_THRESHOLD = 26

        fun create(
            source: NativeImage,
            emissive: NativeImage?,
            frameHeight: Int,
            frameCount: Int,
        ): CosmeticTextureHitMask {
            require(source.width > 0 && source.height > 0 && frameHeight > 0 && frameCount > 0)
            require(frameHeight * frameCount <= source.height)
            require(emissive == null ||
                emissive.width == source.width && emissive.height == source.height
            ) { "emissive texture dimensions do not match base texture" }

            val pixelCount = Math.multiplyExact(source.width, source.height)
            val wordCount = (pixelCount + WORD_MASK) ushr WORD_SHIFT
            val artwork = LongArray(wordCount)
            val rendered = LongArray(wordCount)
            for (y in 0 until source.height) {
                val rowOffset = y * source.width
                for (x in 0 until source.width) {
                    val alpha = maxOf(
                        ARGB.alpha(source.getPixel(x, y)),
                        emissive?.let { ARGB.alpha(it.getPixel(x, y)) } ?: 0,
                    )
                    if (alpha == 0) continue
                    val index = rowOffset + x
                    val word = index ushr WORD_SHIFT
                    val bit = 1L shl (index and WORD_MASK)
                    artwork[word] = artwork[word] or bit
                    if (alpha >= RENDERED_ALPHA_THRESHOLD) rendered[word] = rendered[word] or bit
                }
            }
            return CosmeticTextureHitMask(source.width, frameHeight, frameCount, artwork, rendered)
        }
    }
}
