package de.xclipsen.ircbridge.spotify

import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpotifyCoverDecoderTest {
	@Test
	fun `corners turn transparent, the middle stays opaque`() {
		val size = 32
		val pixels = IntArray(size * size) { 0xFF336699.toInt() }
		SpotifyCoverDecoder.roundCorners(pixels, size, 6f)
		for ((x, y) in listOf(0 to 0, size - 1 to 0, 0 to size - 1, size - 1 to size - 1)) {
			assertEquals(0, pixels[y * size + x] ushr 24, "corner $x,$y")
			assertEquals(0x336699, pixels[y * size + x] and 0xFFFFFF, "colour kept")
		}
		assertEquals(0xFF, pixels[16 * size + 16] ushr 24)
		assertEquals(0xFF, pixels[0 * size + 16] ushr 24, "edge middle")
		val corner = (0 until 6).flatMap { y -> (0 until 6).map { x -> pixels[y * size + x] ushr 24 } }
		assertTrue(corner.any { it in 1..254 }, "the curve is anti-aliased")
	}

	@Test
	fun `a wide cover is centre-cropped to the square texture`() {
		val image = BufferedImage(600, 300, BufferedImage.TYPE_INT_RGB)
		for (y in 0 until 300) for (x in 0 until 600) {
			image.setRGB(x, y, if (x in 150 until 450) 0x00FF00 else 0xFF0000)
		}
		val pixels = SpotifyCoverDecoder.toTexturePixels(image)
		val size = SpotifyCoverDecoder.SIZE
		assertEquals(size * size, pixels.size)
		val middle = pixels[size / 2 * size + size / 2]
		assertEquals(0xFF, middle ushr 24)
		assertEquals(0x00FF00, middle and 0xFFFFFF, "only the green middle is kept")
		val leftEdge = pixels[size / 2 * size + 1]
		assertTrue((leftEdge shr 16 and 0xFF) < 0x20, "no red from the cropped sides")
	}

	@Test
	fun `sniffs JPEG and PNG without a file extension and refuses the rest`() {
		val directory = Files.createTempDirectory("spotify-cover-test")
		try {
			fun image(type: Int) = BufferedImage(64, 64, type).apply {
				for (y in 0 until 64) for (x in 0 until 64) setRGB(x, y, 0x2050A0)
			}
			// Spotifast names its cover cache files by a hash, without an extension.
			val jpeg = directory.resolve("ab12cd34ef56ab12cd34ef56ab12cd34ef56ab12")
			ImageIO.write(image(BufferedImage.TYPE_INT_RGB), "jpg", jpeg.toFile())
			val decodedJpeg = SpotifyCoverDecoder.decode(jpeg.toString())
			assertEquals(SpotifyCoverDecoder.SIZE, decodedJpeg.size)
			val middle = decodedJpeg.argb[decodedJpeg.size / 2 * decodedJpeg.size + decodedJpeg.size / 2]
			assertTrue(abs((middle shr 16 and 0xFF) - 0x20) < 12 && abs((middle and 0xFF) - 0xA0) < 12, "JPEG colour kept: ${Integer.toHexString(middle)}")
			assertNotNull(SpotifyCoverDecoder.fileKey(jpeg.toString()))

			val png = directory.resolve("cover.png")
			ImageIO.write(image(BufferedImage.TYPE_INT_RGB), "png", png.toFile())
			val decodedPng = SpotifyCoverDecoder.decode(png.toString())
			assertEquals(0x2050A0, decodedPng.argb[decodedPng.size / 2 * decodedPng.size + decodedPng.size / 2] and 0xFFFFFF)

			val gif = directory.resolve("not-a-cover")
			ImageIO.write(image(BufferedImage.TYPE_BYTE_INDEXED), "gif", gif.toFile())
			assertEquals("cover is no JPEG or PNG", assertFailsWith<SpotifyCoverDecoder.CoverException> { SpotifyCoverDecoder.decode(gif.toString()) }.message)

			val text = directory.resolve("text")
			Files.writeString(text, "no image in here")
			assertFailsWith<SpotifyCoverDecoder.CoverException> { SpotifyCoverDecoder.decode(text.toString()) }
			assertFailsWith<SpotifyCoverDecoder.CoverException> { SpotifyCoverDecoder.decode("relative/cover") }
			assertNull(SpotifyCoverDecoder.fileKey("relative/cover"))
			assertNull(SpotifyCoverDecoder.fileKey(directory.resolve("missing").toString()))

			val empty = directory.resolve("empty")
			Files.write(empty, ByteArray(0))
			assertFailsWith<SpotifyCoverDecoder.CoverException> { SpotifyCoverDecoder.decode(empty.toString()) }
		} finally {
			directory.toFile().listFiles()?.forEach { it.delete() }
			Files.deleteIfExists(directory)
		}
	}
}
