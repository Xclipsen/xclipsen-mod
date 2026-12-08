package de.xclipsen.ircbridge

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Player-facing text (chat, toasts, command errors, loader status messages) is English. This scans every string
 * literal of the shipped source sets for German umlauts and common German words, so German text does not creep back.
 */
class EnglishMessagesTest {
	private val roots = listOf("src/main", "loader/src/main")
	private val extensions = setOf("kt", "java", "json")

	private val umlauts = Regex("[äöüÄÖÜß]")
	private val germanWords = Regex(
		"\\b(nicht|konnte|wurde|wird|werden|bitte|kanal|vorher|aktualisiert|heruntergeladen|herunterladen|gespeichert|" +
			"freigeschaltet|fehlgeschlagen|starten|manuell|einstellungen|fehler|keine|dieser|dieses|und|oder|ist|sind|" +
			"hier|noch|jetzt|schon|nutzt|braucht)\\b",
		RegexOption.IGNORE_CASE,
	)

	/** Literal fragments that may stay German because they are names, not text: e.g. the dev instance folder. */
	private val allowedFragments = listOf("Normal für clippy")

	@Test
	fun `shipped string literals contain no German`() {
		val existing = roots.map(::File).filter(File::isDirectory)
		assertTrue(File("src/main").isDirectory, "run from the project root")
		val findings = mutableListOf<String>()
		var scanned = 0
		for (root in existing) {
			root.walkTopDown().filter { it.isFile && it.extension in extensions }.forEach { file ->
				scanned++
				for ((line, literal) in stringLiterals(file.readText())) {
					if (isGerman(literal)) findings += "${file.path}:$line: \"$literal\""
				}
			}
		}
		assertTrue(scanned > 0, "no source files found under $roots")
		if (findings.isNotEmpty()) fail("German text in player-facing strings:\n" + findings.joinToString("\n"))
	}

	@Test
	fun `scanner finds German literals and skips comments`() {
		val source = """
			// Kommentar: wird ignoriert
			/* auch nicht geprüft */
			val a = "Updated to ${'$'}{version()} (was ${'$'}previous)"
			val b = "Mod ${'$'}{latest ?: "?"} wurde heruntergeladen."
			val c = '"'
			val d = "Größe"
		""".trimIndent()
		val german = stringLiterals(source).filter { isGerman(it.second) }.map { it.first }
		assertEquals(listOf(4, 6), german)
	}

	private fun isGerman(literal: String): Boolean {
		var text = literal
		for (fragment in allowedFragments) text = text.replace(fragment, "")
		return umlauts.containsMatchIn(text) || germanWords.containsMatchIn(text)
	}

	/** String literals of Kotlin, Java or JSON source with their start line; template expressions are scanned as code. */
	private fun stringLiterals(source: String): List<Pair<Int, String>> {
		val literals = mutableListOf<Pair<Int, String>>()
		var i = 0

		fun lineAt(index: Int) = source.substring(0, index).count { it == '\n' } + 1

		fun string(raw: Boolean, start: Int, code: (Boolean) -> Unit) {
			val text = StringBuilder()
			while (i < source.length) {
				when {
					raw && source.startsWith("\"\"\"", i) -> { i += 3; break }
					!raw && source[i] == '"' -> { i++; break }
					!raw && source[i] == '\\' -> { text.append(source, i, minOf(i + 2, source.length)); i += 2 }
					source.startsWith("\${", i) -> { i += 2; text.append(' '); code(true) }
					else -> { text.append(source[i]); i++ }
				}
			}
			literals += lineAt(start) to text.toString()
		}

		fun code(nested: Boolean) {
			var depth = 0
			while (i < source.length) {
				val c = source[i]
				when {
					source.startsWith("//", i) -> i = source.indexOf('\n', i).let { if (it < 0) source.length else it }
					source.startsWith("/*", i) -> i = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
					source.startsWith("\"\"\"", i) -> { val start = i; i += 3; string(true, start, ::code) }
					c == '"' -> { val start = i; i++; string(false, start, ::code) }
					c == '\'' -> {
						i++
						while (i < source.length && source[i] != '\'' && source[i] != '\n') i += if (source[i] == '\\') 2 else 1
						i++
					}
					c == '{' -> { depth++; i++ }
					c == '}' -> { i++; if (nested && depth == 0) return; depth-- }
					else -> i++
				}
			}
		}

		code(false)
		return literals
	}
}
