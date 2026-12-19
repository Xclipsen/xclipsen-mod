package de.xclipsen.ircbridge

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseNotesTest {
	private val sample = """
		# Release Notes

		Intro text, also a list:
		- this line is not an entry

		## Unreleased

		- New Sven 5 Solver: marks the wolf to hit
		- fix: chat no longer flickers

		## 1.4.5

		- Change Hideonleaf Macro: new Fight Distance slider
	""".trimIndent()

	@Test
	fun `parses sections and entries and skips the intro`() {
		val notes = ReleaseNotes.parse(sample)
		assertEquals(emptyList(), notes.errors)
		assertEquals(listOf("Unreleased", "1.4.5"), notes.sections.map { it.title })
		assertEquals(
			listOf(
				ReleaseNotes.Entry(ReleaseNotes.Kind.NEW, "Sven 5 Solver", "marks the wolf to hit"),
				ReleaseNotes.Entry(ReleaseNotes.Kind.FIX, null, "chat no longer flickers"),
			),
			notes.section("Unreleased")?.entries,
		)
	}

	@Test
	fun `keeps colons in the text`() {
		assertEquals(
			ReleaseNotes.Entry(ReleaseNotes.Kind.REMOVED, "Wormhole Finder", "reason: it no longer worked"),
			ReleaseNotes.parseEntry("- Removed Wormhole Finder: reason: it no longer worked"),
		)
	}

	@Test
	fun `rejects malformed entries`() {
		assertNull(ReleaseNotes.parseEntry("- Feature Sven: unknown kind"))
		assertNull(ReleaseNotes.parseEntry("- New Sven 5 Solver no colon"))
		assertNull(ReleaseNotes.parseEntry("- New Sven:"))
		assertNull(ReleaseNotes.parseEntry("- New ${"M".repeat(ReleaseNotes.MAX_MODULE_LENGTH + 1)}: text"))
		assertNull(ReleaseNotes.parseEntry("- New Sven: ${"x".repeat(ReleaseNotes.MAX_TEXT_LENGTH + 1)}"))
		assertNull(ReleaseNotes.parseEntry("- New Sven: bell\u0007"))
		// Each part within its own limit, but the whole line would wrap past two chat lines.
		assertNull(ReleaseNotes.parseEntry("- Removed ${"M".repeat(ReleaseNotes.MAX_MODULE_LENGTH)}: ${"x".repeat(ReleaseNotes.MAX_TEXT_LENGTH)}"))
	}

	@Test
	fun `says since for unreleased lines after their release is out`() {
		val notes = ReleaseNotes.parse("## Unreleased\n- Fix Foo: bar\n\n## 1.5.0\n- New Sven: text\n")
		val unreleased = notes.section("Unreleased")!!
		assertEquals("What's new since 1.5.0", ReleaseNotes.headline(notes, "1.5.0-dev.20261220.900", unreleased))
		assertEquals("What's new in 1.5.1", ReleaseNotes.headline(notes, "1.5.1-dev.20261220.900", unreleased))
		assertEquals("What's new in 1.5.0", ReleaseNotes.headline(notes, "1.5.0", notes.section("1.5.0")!!))
	}

	@Test
	fun `reports bad lines, headings, duplicates and long sections`() {
		val tooMany = (1..ReleaseNotes.MAX_ENTRIES_PER_SECTION + 1).joinToString("\n") { "- Fix: number $it" }
		val notes = ReleaseNotes.parse("## Unreleased\nplain text\n## v1.4\n## 1.4.5\n$tooMany\n## 1.4.5\n")
		assertEquals(4, notes.errors.size, notes.errors.joinToString("\n"))
		assertTrue(notes.errors[0].startsWith("line 2:"))
		assertTrue(notes.errors[1].startsWith("line 3:"))
		assertTrue(notes.errors[2].startsWith("section 1.4.5:"))
		assertTrue("appears twice" in notes.errors[3])
	}

	@Test
	fun `picks the section of the running version`() {
		val notes = ReleaseNotes.parse(sample)
		assertEquals("1.4.5", ReleaseNotes.sectionFor(notes, "1.4.5")?.title)
		assertEquals("Unreleased", ReleaseNotes.sectionFor(notes, "1.5.0-dev.20261219.1200")?.title)
		assertNull(ReleaseNotes.sectionFor(notes, "1.5.0"))
		assertNull(ReleaseNotes.sectionFor(notes, "?"))

		val afterRelease = ReleaseNotes.parse("## Unreleased\n\n## 1.5.0\n- New Sven: text\n")
		assertEquals("1.5.0", ReleaseNotes.sectionFor(afterRelease, "1.5.0-dev.20261220.900")?.title)
		assertNull(ReleaseNotes.sectionFor(afterRelease, "1.5.1-dev.20261220.900"))
	}

	@Test
	fun `tells dev builds from releases`() {
		assertTrue(ReleaseNotes.isDevBuild("1.5.0-dev.20261219.1200"))
		assertFalse(ReleaseNotes.isDevBuild("1.5.0"))
		assertEquals("1.5.0", ReleaseNotes.releaseOf("1.5.0-dev.20261219.1200"))
	}

	@Test
	fun `the bundled RELEASE_NOTES file is valid`() {
		val file = File("RELEASE_NOTES.md")
		assertTrue(file.isFile, "run from the project root")
		val notes = ReleaseNotes.parse(file.readText())
		assertEquals(emptyList(), notes.errors, "RELEASE_NOTES.md:\n" + notes.errors.joinToString("\n"))
		assertTrue(notes.sections.isNotEmpty(), "RELEASE_NOTES.md has no sections")
		assertEquals(ReleaseNotes.UNRELEASED, notes.sections.first().title, "## Unreleased stays the top section")
	}
}
