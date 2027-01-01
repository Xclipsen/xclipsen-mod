package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.EspLook.Part
import de.xclipsen.ircbridge.EspLook.Shown
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EspLookTest {
	private val texture = "ab12".repeat(16)
	private val head = Shown("minecraft:player_head", texture = texture)
	private val stick = Shown("minecraft:stick", model = "hypixel:mound", data = "f3,btrue")
	private val stand = EspLook("minecraft:armor_stand", mapOf(Part.HEAD to head, Part.HAND to stick))

	private fun rule(filter: String) = EspRule.newRule(EspTargetKind.LOOKS_LIKE).also { it.filterValue = filter }

	@Test
	fun `a look survives the way through its text`() {
		val boots = Shown("minecraft:leather_boots", color = "00ff7f")
		val full = stand.copy(parts = stand.parts + (Part.FEET to boots))
		assertEquals(
			"minecraft:armor_stand;head=minecraft:player_head|texture=$texture;hand=minecraft:stick|model=hypixel:mound|data=f3,btrue;feet=minecraft:leather_boots|color=00ff7f",
			full.format(),
		)
		assertEquals(full, EspLook.parse(full.format()))
		val block = EspLook("minecraft:block_display", mapOf(Part.BLOCK to Shown("minecraft:coarse_dirt")))
		assertEquals(block, EspLook.parse(block.format()))
	}

	@Test
	fun `text typed by hand becomes canonical`() {
		assertEquals("minecraft:armor_stand;head=minecraft:stone;hand=minecraft:stick", EspLook.parse(" Armor_Stand; hand=stick ;head=STONE")?.format())
	}

	@Test
	fun `broken text is no look`() {
		listOf(
			"", ";", "armor stand;hand=stick", "zombie;", "zombie;tail=stick", "zombie;hand=", "zombie;hand=stick;hand=stone", "zombie;hand",
			"zombie;hand=stick|texture=xyz", "zombie;hand=stick|color=red", "zombie;hand=stick|data=a b", "zombie;hand=stick|size=3",
			"zombie;hand=stick|data=f1|data=f2", "zombie;hand=" + "a".repeat(EspLook.MAX_TEXT_LENGTH),
		).forEach { assertNull(EspLook.parse(it), it) }
	}

	@Test
	fun `a bare armor stand or display is no look, a mob type is one`() {
		listOf("armor_stand", "item_display", "block_display", "text_display", "interaction", "player").forEach { assertNull(EspLook.parse(it), it) }
		assertNotNull(EspLook.parse("silverfish"))
		assertFalse(EspLook("minecraft:armor_stand").isIdentifying)
	}

	@Test
	fun `only the parts of the rule count, but those exactly`() {
		val wanted = EspLook("minecraft:armor_stand", mapOf(Part.HAND to stick))
		assertTrue(wanted.matches(stand))
		assertFalse(stand.matches(wanted), "the head is missing")
		assertFalse(wanted.matches(stand.copy(type = "minecraft:zombie")))
		assertFalse(wanted.matches(stand.copy(parts = mapOf(Part.OFF_HAND to stick))))
		assertFalse(wanted.matches(stand.copy(parts = mapOf(Part.HAND to stick.copy(data = "f4")))))
		val anyHead = EspLook("minecraft:armor_stand", mapOf(Part.HEAD to Shown("minecraft:player_head")))
		assertFalse(anyHead.matches(stand), "a head without a texture is not every head")
	}

	@Test
	fun `model data keeps its entries apart and short`() {
		assertNull(EspLook.modelData(emptyList(), emptyList(), emptyList(), emptyList()))
		assertEquals("f12,f0.5,btrue,s5:mound,c255", EspLook.modelData(listOf(12f, 0.5f), listOf(true), listOf("mound"), listOf(255)))
		assertNotEquals(
			EspLook.modelData(emptyList(), emptyList(), listOf("a,s1:b"), emptyList()),
			EspLook.modelData(emptyList(), emptyList(), listOf("a", "b"), emptyList()),
		)
		val odd = listOf("Rockmite; §c|x=1", "ROCKMITE; §c|x=1", "x".repeat(500)).map { assertNotNull(EspLook.modelData(emptyList(), emptyList(), listOf(it), emptyList())) }
		assertEquals(3, odd.toSet().size)
		odd.forEach { data ->
			val look = EspLook("minecraft:item_display", mapOf(Part.ITEM to Shown("minecraft:stone", data = data)))
			assertEquals(look, EspLook.parse(look.format()))
		}
	}

	@Test
	fun `a text that gets too long loses its least telling parts`() {
		val long = Shown("minecraft:" + "a".repeat(100), texture, "m".repeat(80), "d".repeat(80), "ffffff")
		val look = EspLook("minecraft:armor_stand", Part.entries.associateWith { long })
		assertTrue(look.format().length <= EspLook.MAX_TEXT_LENGTH)
		val kept = assertNotNull(EspLook.parse(look.format()))
		assertTrue(Part.ITEM in kept.parts && Part.FEET !in kept.parts)
		assertTrue(kept.matches(look))
	}

	@Test
	fun `a rule keeps its look through copy and normalization`() {
		assertTrue(EspTargetKind.LOOKS_LIKE in EspTargetKind.selectable)
		val saved = EspRule.normalizeRules(listOf(rule("Armor_Stand;hand=stick;head=player_head|texture=$texture").copy())).single()
		assertEquals(EspTargetKind.LOOKS_LIKE, saved.kind())
		assertEquals("minecraft:armor_stand;head=minecraft:player_head|texture=$texture;hand=minecraft:stick", saved.filterValue)
		assertTrue(saved.enabled)
		assertNull(saved.validationError())
		assertEquals(saved.filterValue, EspRule.normalizeRules(listOf(saved)).single().filterValue)
	}

	@Test
	fun `a rule that would match everything or nothing is switched off`() {
		val tooLong = "minecraft:zombie;hand=minecraft:stick" + " ".repeat(3) + ";x".repeat(EspLook.MAX_TEXT_LENGTH)
		for (filter in listOf("", "armor_stand", "armor_stand;hand=no_such_item", "no_such_mob", "block_display;block=stick", tooLong)) {
			val rule = EspRule.normalizeRules(listOf(rule(filter))).single()
			assertFalse(rule.enabled, filter.take(60))
			assertNotNull(rule.validationError())
		}
	}

	@Test
	fun `the other kinds normalize as before`() {
		fun normalized(kind: EspTargetKind, filter: String) = EspRule.normalizeFilter(kind, filter)
		assertEquals("minecraft:zombie", normalized(EspTargetKind.MOB, " Zombie "))
		assertEquals("Crypt Ghoul", normalized(EspTargetKind.NAME, "Crypt  Ghoul"))
		assertEquals(texture, normalized(EspTargetKind.SKIN, "http://textures.minecraft.net/texture/$texture"))
		assertEquals("minecraft:stone", normalized(EspTargetKind.DISPLAY, "stone"))
	}

	private companion object {
		@JvmStatic
		@BeforeAll
		fun registries() {
			SharedConstants.tryDetectVersion()
			Bootstrap.bootStrap()
		}
	}
}
