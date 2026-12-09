package de.xclipsen.ircbridge.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsSearchIndexTest {
	private val index = SettingsSearchIndex(
		listOf(
			SettingsSearchIndex.Module(
				"pickaxe", "Pickaxe Cooldown", "Mining ability cooldown HUD.",
				listOf(
					SettingsSearchIndex.Entry("General", "Show When Ready", null, null),
					SettingsSearchIndex.Entry("Alert", "Alert Sound", "Plays when the ability is ready.", null),
				),
			),
			SettingsSearchIndex.Module("chat", "Chat", "Client-side chat cleanup.", emptyList()),
		),
	)

	@Test
	fun `blank queries match nothing`() {
		assertTrue(index.filter("").isEmpty())
		assertTrue(index.filter("   ").isEmpty())
	}

	@Test
	fun `module text matches case-insensitively`() {
		val matches = index.filter("CHAT")
		assertEquals(listOf("chat"), matches.map { it.key })
		assertTrue(matches.single().moduleMatches)
	}

	@Test
	fun `setting matches carry their group path`() {
		val match = index.filter("sound").single()
		assertEquals("pickaxe", match.key)
		assertFalse(match.moduleMatches)
		assertEquals(listOf("Alert › Alert Sound"), match.settings.map { it.path })
		assertEquals(listOf("Alert › Alert Sound"), index.filter("ability is ready").single().settings.map { it.path })
	}

	@Test
	fun `group names are searchable`() {
		assertEquals(listOf("Show When Ready"), index.filter("general").single().settings.map { it.label })
	}

	@Test
	fun `an entry without group shows only its label`() {
		assertEquals("Open editor", SettingsSearchIndex.Entry("", "Open editor", null, null).path)
	}
}
