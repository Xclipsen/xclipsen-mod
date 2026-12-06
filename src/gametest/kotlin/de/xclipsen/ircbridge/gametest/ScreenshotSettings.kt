package de.xclipsen.ircbridge.gametest

import java.nio.file.Path
import java.util.Locale

/**
 * Settings of one screenshot run. Each value comes from an environment variable such as
 * `XCLIPSEN_SCREENSHOTS`, or from the matching system property (`xclipsen.screenshots`) when started from an IDE.
 */
internal data class ScreenshotSettings(
	/** Requested target names; [LIST] only logs the registry, [ALL] means every registered target. */
	val names: List<String>,
	val outputDir: Path,
	val guiScales: List<Int>,
	val windowWidth: Int,
	val windowHeight: Int,
	val settleTicks: Int,
) {
	val listOnly: Boolean
		get() = names == listOf(LIST)

	companion object {
		const val ALL = "all"
		const val LIST = "list"
		private val DEFAULT_NAMES = listOf("title", "config")
		private val WINDOW_SIZE = Regex("^(\\d{3,4})x(\\d{3,4})$")

		fun fromEnvironment(gameDir: Path): ScreenshotSettings {
			val names = setting("XCLIPSEN_SCREENSHOTS")
				?.split(',')?.map { it.trim().lowercase(Locale.ROOT) }?.filter { it.isNotEmpty() }
				?.takeIf { it.isNotEmpty() }
				?: DEFAULT_NAMES
			val outputDir = setting("XCLIPSEN_SCREENSHOT_DIR")
				?.let { Path.of(it).toAbsolutePath().normalize() }
				?: gameDir.resolve("xclipsen-screenshots")
			val guiScales = (setting("XCLIPSEN_GUI_SCALES") ?: "2").split(',')
				.map { it.trim() }.filter { it.isNotEmpty() }
				.map { value -> value.toIntOrNull()?.takeIf { it in 0..8 } ?: invalid("XCLIPSEN_GUI_SCALES", value, "0..8, 0 = auto") }
				.distinct()
				.ifEmpty { listOf(2) }
			val windowSize = setting("XCLIPSEN_WINDOW_SIZE") ?: "1280x720"
			val match = WINDOW_SIZE.matchEntire(windowSize) ?: invalid("XCLIPSEN_WINDOW_SIZE", windowSize, "WIDTHxHEIGHT")
			val (width, height) = match.destructured.toList().map(String::toInt)
			if (width !in 320..3840 || height !in 240..2160) invalid("XCLIPSEN_WINDOW_SIZE", windowSize, "320x240..3840x2160")
			val settleTicks = (setting("XCLIPSEN_SETTLE_TICKS") ?: "5").let { value ->
				value.toIntOrNull()?.takeIf { it in 1..200 } ?: invalid("XCLIPSEN_SETTLE_TICKS", value, "1..200")
			}
			return ScreenshotSettings(names, outputDir, guiScales, width, height, settleTicks)
		}

		private fun setting(envName: String): String? {
			val propertyName = envName.lowercase(Locale.ROOT).replace('_', '.')
			return (System.getenv(envName) ?: System.getProperty(propertyName))?.trim()?.takeIf { it.isNotEmpty() }
		}

		private fun invalid(name: String, value: String, expected: String): Nothing =
			throw IllegalArgumentException("$name='$value' is invalid, expected $expected")
	}
}
