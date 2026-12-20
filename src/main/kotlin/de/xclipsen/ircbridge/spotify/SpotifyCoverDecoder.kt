package de.xclipsen.ircbridge.spotify

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlin.math.sqrt

/**
 * Turns Spotifast's local cover file into the card's small square texture: bounded file size and dimensions, decoded
 * with `ImageIO` (Minecraft's `NativeImage.read` only takes PNG), centre-cropped, downscaled in halving steps for a clean
 * result, with rounded corners baked into the alpha. Spotifast names its cover cache files by a hash without an
 * extension (Spotify's covers are 640 px JPEGs, local files may be PNG), so the format is sniffed from the content and
 * only JPEG and PNG are decoded. Runs on the feature's worker thread; no Minecraft classes, so the texture is made on the
 * client thread from [Decoded.argb].
 */
internal object SpotifyCoverDecoder {
	const val SIZE = 128
	const val MAX_FILE_BYTES = 4 * 1024 * 1024
	const val MAX_DIMENSION = 4096
	/** About 3 GUI pixels at the card's 32–48 px cover sizes. */
	const val CORNER_RADIUS = 10f
	/** `ImageIO` reader format names that are decoded; anything else is refused before reading pixels. */
	private val FORMATS = setOf("jpeg", "jpg", "png")

	class Decoded(val size: Int, val argb: IntArray)

	/** A short reason, safe for the status command (no file content). */
	class CoverException(message: String) : IOException(message)

	/** The key that changes whenever the cover file does: path, modification time and size; null when it is unusable. */
	fun fileKey(coverFile: String): String? {
		val path = checkedPath(coverFile) ?: return null
		return try {
			val attributes = Files.readAttributes(path, BasicFileAttributes::class.java)
			if (!attributes.isRegularFile) null else "$coverFile|${attributes.lastModifiedTime().toMillis()}|${attributes.size()}"
		} catch (_: IOException) {
			null
		} catch (_: SecurityException) {
			null
		}
	}

	@Throws(IOException::class)
	fun decode(coverFile: String): Decoded {
		val path = checkedPath(coverFile) ?: throw CoverException("cover path refused")
		val attributes = Files.readAttributes(path, BasicFileAttributes::class.java)
		if (!attributes.isRegularFile) throw CoverException("cover is not a file")
		if (attributes.size() <= 0L || attributes.size() > MAX_FILE_BYTES) throw CoverException("cover file too large")
		val bytes = Files.newInputStream(path).use { it.readNBytes(MAX_FILE_BYTES + 1) }
		if (bytes.size > MAX_FILE_BYTES) throw CoverException("cover file too large")
		return Decoded(SIZE, toTexturePixels(read(bytes)))
	}

	/** Square, [SIZE] wide, rounded corners: the pixels (ARGB, row by row) of the texture. */
	fun toTexturePixels(image: BufferedImage): IntArray {
		val side = minOf(image.width, image.height)
		var current = draw(image.getSubimage((image.width - side) / 2, (image.height - side) / 2, side, side), side)
		var currentSide = side
		while (currentSide / 2 >= SIZE) {
			currentSide /= 2
			current = draw(current, currentSide)
		}
		if (currentSide != SIZE) current = draw(current, SIZE)
		val pixels = current.getRGB(0, 0, SIZE, SIZE, null, 0, SIZE)
		roundCorners(pixels, SIZE, CORNER_RADIUS)
		return pixels
	}

	/** Multiplies the alpha outside the rounded corners of radius [radius] away, anti-aliased over one pixel. */
	fun roundCorners(pixels: IntArray, size: Int, radius: Float) {
		val reach = kotlin.math.ceil(radius).toInt()
		for (y in 0 until minOf(reach, size)) {
			for (x in 0 until minOf(reach, size)) {
				val dx = radius - (x + 0.5f)
				val dy = radius - (y + 0.5f)
				if (dx <= 0f || dy <= 0f) continue
				val coverage = (radius + 0.5f - sqrt(dx * dx + dy * dy)).coerceIn(0f, 1f)
				if (coverage >= 1f) continue
				for ((px, py) in arrayOf(x to y, size - 1 - x to y, x to size - 1 - y, size - 1 - x to size - 1 - y)) {
					val index = py * size + px
					val alpha = ((pixels[index] ushr 24) * coverage).toInt()
					pixels[index] = (alpha shl 24) or (pixels[index] and 0xFFFFFF)
				}
			}
		}
	}

	private fun checkedPath(coverFile: String): Path? {
		val path = try {
			Path.of(coverFile)
		} catch (_: InvalidPathException) {
			return null
		}
		return path.takeIf { it.isAbsolute && it.fileName != null }
	}

	private fun read(bytes: ByteArray): BufferedImage {
		// In memory: ImageIO's default stream may spill into a temp file.
		MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
			val readers = ImageIO.getImageReaders(input)
			if (!readers.hasNext()) throw CoverException("cover is no JPEG or PNG")
			val reader = readers.next()
			try {
				if (reader.formatName.lowercase(Locale.ROOT) !in FORMATS) throw CoverException("cover is no JPEG or PNG")
				reader.input = input
				val width = reader.getWidth(0)
				val height = reader.getHeight(0)
				if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION) throw CoverException("cover dimensions refused")
				return reader.read(0)
			} catch (exception: RuntimeException) {
				// Broken or unusual images (e.g. CMYK JPEGs) fail inside the reader.
				throw CoverException("cover could not be decoded").apply { initCause(exception) }
			} finally {
				reader.dispose()
			}
		}
	}

	private fun draw(source: BufferedImage, side: Int): BufferedImage {
		val target = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
		val graphics = target.createGraphics()
		try {
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
			graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
			graphics.drawImage(source, 0, 0, side, side, null)
		} finally {
			graphics.dispose()
		}
		return target
	}
}
