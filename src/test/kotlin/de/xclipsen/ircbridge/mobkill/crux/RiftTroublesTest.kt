package de.xclipsen.ircbridge.mobkill.crux

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RiftTroublesTest {
	@Test
	fun `reads every kind of loss`() {
		val shy = assertNotNull(RiftLoss.parse("§r§cShy §7removed §a60s §aф §7from you using §cDon't look at me!§7!"))
		assertEquals(listOf("Shy", 60, "Don't look at me"), listOf(shy.mob, shy.seconds, shy.ability))
		val shadow = assertNotNull(RiftLoss.parse("Shadow removed 60s ф from you using Shadow Bump!"))
		assertEquals("Shadow Bump", shadow.ability)
		assertEquals(180, RiftLoss.parse("Frozille removed 3m0s ф from you using Ice Boom!")?.seconds)
		assertEquals(4, RiftLoss.parse("Frozille removed 4sф from you using Bolt!")?.seconds)
	}

	@Test
	fun `other chat is none`() {
		assertNull(RiftLoss.parse("[MVP+] Steve: Shy removed 60s from you using Eek!"))
		assertNull(RiftLoss.parse("Shy removed something from you using Eek!"))
		assertNull(RiftLoss.parse("You removed 60s from your timer"))
	}

	@Test
	fun `counts them by ability`() {
		val losses = RiftLosses()
		assertEquals("-", losses.describe())
		losses.add(RiftLoss("Scribe", 20, "Beam"))
		losses.add(RiftLoss("Scribe", 20, "Beam"))
		losses.add(RiftLoss("Shadow", 60, "Shadow Bump"))
		assertEquals("Beam 2x 40s, Shadow Bump 1x 60s", losses.describe())
		assertEquals(2, losses.of("Beam"))
	}

	@Test
	fun `Living Metal counts only when all four parts are full`() {
		fun part(percent: Int, id: String = "LIVING_METAL_BOOTS") = LivingMetal.Part(id, listOf("Defense: +5", "Living Metal Progress: $percent%"), null)
		assertTrue(LivingMetal.isComplete(List(4) { part(100) }))
		assertFalse(LivingMetal.isComplete(List(3) { part(100) } + part(99)))
		assertFalse(LivingMetal.isComplete(List(3) { part(100) }))
		assertFalse(LivingMetal.isComplete(List(4) { LivingMetal.Part("", emptyList(), null) }))
		assertFalse(LivingMetal.isComplete(List(4) { LivingMetal.Part("SPEED_BOOTS", listOf("Set progress: 100%"), null) }))
		assertTrue(LivingMetal.isComplete(List(4) { LivingMetal.Part("LIVING_METAL_HELMET", listOf("Health: +1"), 100) }), "the item's own data")
	}
}
