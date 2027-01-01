package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.EspLook.Part
import de.xclipsen.ircbridge.EspLook.Shown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EspNearbyGroupsTest {
	private val texture = "ab12".repeat(16)
	private var nextId = 1

	/** The player stands at x = 0. */
	private fun part(
		what: EspNearbyWhat,
		x: Double,
		type: String,
		shown: Map<Part, Shown> = emptyMap(),
		y: Double = 0.0,
		names: List<String> = emptyList(),
		texture: String? = null,
		invisible: Boolean = false,
		labelOf: Int? = null,
		rootId: Int? = null,
	): EspNearbyPart {
		val id = nextId++
		return EspNearbyPart(id, rootId ?: id, what, x, y, 0.0, x, type, names, EspLook("minecraft:$type", shown), texture, invisible, labelOf)
	}

	private fun stand(x: Double, shown: Map<Part, Shown> = emptyMap(), y: Double = 0.0, names: List<String> = emptyList(), texture: String? = null, labelOf: Int? = null) =
		part(EspNearbyWhat.ARMOR_STAND, x, "armor_stand", shown, y, names, texture, labelOf = labelOf)

	private fun display(x: Double, block: String, y: Double = 0.0) =
		part(EspNearbyWhat.DISPLAY, x, "block_display", mapOf(Part.BLOCK to Shown("minecraft:$block")), y)

	private fun mob(x: Double, type: String, names: List<String> = emptyList(), invisible: Boolean = false, rootId: Int? = null) =
		part(EspNearbyWhat.MOB, x, type, names = names, invisible = invisible, rootId = rootId)

	private fun rows(vararg parts: EspNearbyPart, lookedAt: Int? = null, limit: Int = 50) = EspNearbyGroups.rows(parts.toList(), lookedAt, limit)

	private val holding = mapOf(Part.HAND to Shown("minecraft:stick"))

	@Test
	fun `equal things are one row, the nearest first`() {
		val near = display(3.0, "dirt")
		val stone = display(5.0, "stone")
		val rows = rows(display(9.0, "dirt"), stone, near, display(20.0, "dirt"))
		assertEquals(listOf(near.entityId to 3, stone.entityId to 1), rows.map { it.part.entityId to it.count })
		assertEquals(EspSuggestion(EspTargetKind.LOOKS_LIKE, "minecraft:block_display;block=minecraft:dirt"), rows.first().suggestion)
	}

	@Test
	fun `stacked parts are one thing and the most telling one is the target`() {
		val look = stand(4.0, holding)
		val rows = rows(
			part(EspNearbyWhat.INTERACTION, 4.1, "interaction"),
			mob(4.0, "silverfish", invisible = true),
			look,
			stand(4.0, y = 1.5, names = listOf("Strange Mound")),
			stand(4.0, y = 1.8, names = listOf("CLICK")),
		)
		val row = rows.single()
		assertEquals(look.entityId, row.part.entityId)
		assertEquals("Strange Mound", row.label)
		assertEquals(1, row.count)
		assertEquals(EspTargetKind.LOOKS_LIKE, row.suggestion?.kind)
	}

	@Test
	fun `things beside or far above each other stay apart`() {
		assertEquals(3, rows(display(4.0, "dirt"), display(5.0, "stone"), display(4.0, "sand", y = 6.0)).size)
	}

	@Test
	fun `a named mob is found by the name on its nametag`() {
		val ghoul = mob(5.0, "zombie", listOf("[Lv30] ☠ Crypt Ghoul 2,000/2,000❤"))
		val tag = stand(5.0, y = 2.0, names = listOf("[Lv30] ☠ Crypt Ghoul 2,000/2,000❤"), labelOf = ghoul.entityId)
		val hurt = mob(8.0, "zombie", listOf("[Lv30] ☠ Crypt Ghoul 150/2,000❤"))
		val row = rows(tag, ghoul, hurt).single()
		assertEquals("Crypt Ghoul", row.label)
		assertEquals(2, row.count)
		assertEquals(EspSuggestion(EspTargetKind.NAME, "Crypt Ghoul"), row.suggestion)
	}

	@Test
	fun `a name that the ESP would not find as text is only shown`() {
		val row = rows(mob(5.0, "zombie", listOf("[Lv5] Void ☠ Ghoul 10/10❤"))).single()
		assertEquals("Void Ghoul", row.label)
		assertEquals(EspSuggestion(EspTargetKind.LOOKS_LIKE, "minecraft:zombie"), row.suggestion)
	}

	@Test
	fun `npcs and worn heads go by their skin`() {
		val npc = part(EspNearbyWhat.NPC, 2.0, "player", names = listOf("CLICK", "Bartender"), texture = texture)
		val head = stand(6.0, holding, texture = "cd34".repeat(16))
		val rows = rows(npc, head)
		assertEquals(listOf(EspTargetKind.SKIN, EspTargetKind.SKIN), rows.map { it.suggestion?.kind })
		assertEquals("Bartender", rows.first().label)
	}

	@Test
	fun `two mobs in one spot stay two, also when one rides the other`() {
		val horse = mob(4.0, "horse")
		assertEquals(2, rows(horse, mob(4.0, "zombie", rootId = horse.entityId)).size)
	}

	@Test
	fun `a thing without anything of its own gets no rule`() {
		val rows = rows(stand(3.0), stand(7.0), part(EspNearbyWhat.INTERACTION, 5.0, "interaction"))
		assertEquals(listOf(2, 1), rows.map { it.count })
		rows.forEach { assertNull(it.suggestion) }
		val hologram = rows(stand(3.0, names = listOf("Fairy Shrine"))).single()
		assertEquals(EspSuggestion(EspTargetKind.NAME, "Fairy Shrine"), hologram.suggestion)
	}

	@Test
	fun `what the player looks at stands for its row, even past the limit`() {
		val far = display(20.0, "dirt")
		val rows = rows(display(3.0, "dirt"), display(1.0, "stone"), far, lookedAt = far.entityId, limit = 1)
		assertEquals(listOf(false, true), rows.map { it.lookedAt })
		assertEquals(far.entityId, rows.last().part.entityId)
		val interaction = part(EspNearbyWhat.INTERACTION, 20.0, "interaction")
		assertTrue(rows(far, interaction, lookedAt = interaction.entityId).single().lookedAt, "a part counts for the whole thing")
		assertFalse(rows(far, lookedAt = 999).single().lookedAt)
	}

	@Test
	fun `the skin picker still lists every skin, nearest first`() {
		val other = "cd34".repeat(16)
		val samples = EspNearbyGroups.skins(
			listOf(
				stand(9.0, texture = texture),
				stand(4.0, texture = other),
				part(EspNearbyWhat.NPC, 4.0, "player", names = listOf("Bartender"), texture = texture),
				stand(2.0, holding),
			),
		)
		assertEquals(setOf(texture, other), samples.map { it.texture }.toSet())
		assertEquals(EspSkins.Group.NPC, samples.single { it.texture == texture }.group)
		assertEquals("Bartender", samples.first { it.texture == texture }.label)
	}

	@Test
	fun `a suggestion becomes a rule`() {
		val rule = EspSuggestion(EspTargetKind.NAME, "Crypt Ghoul").toRule("Crypt Ghoul")
		assertEquals("", rule.name)
		assertEquals("Crypt Ghoul", rule.shownName())
		assertEquals("Crypt Ghoul", rule.filterValue)
		assertNull(rule.validationError())
	}
}
