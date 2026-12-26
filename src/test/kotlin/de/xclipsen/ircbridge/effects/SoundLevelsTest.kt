package de.xclipsen.ircbridge.effects

import net.minecraft.sounds.SoundSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SoundLevelsTest {
	private val pling = "minecraft:block.note_block.pling"
	private val bass = "minecraft:block.note_block.bass"

	private fun levels(block: EffectLevels.() -> Unit) = EffectLevels().apply(block)

	@Test
	fun `unchanged levels leave every sound alone`() {
		assertTrue(SoundLevels(listOf(EffectLevels())).isEmpty)
		assertEquals(100, SoundLevels.NONE.percent(pling, 1f))
	}

	@Test
	fun `a pitch range beats the sound, the sound beats the group`() {
		val sounds = SoundLevels(
			listOf(
				levels {
					sounds.groups["minecraft:block.note_block"] = 30
					sounds.entries[pling] = 60
					soundPitches += SoundPitchLevel.around(pling, 2f, 0)
				},
			),
		)
		assertEquals(0, sounds.percent(pling, 2f))
		assertEquals(60, sounds.percent(pling, 1f))
		assertEquals(30, sounds.percent(bass, 2f))
		assertEquals(100, sounds.percent("minecraft:block.anvil.land", 1f))
	}

	@Test
	fun `a set's own level beats a pitch range of the layer below, which still applies without one`() {
		val default = levels { soundPitches += SoundPitchLevel.around(pling, 2f, 0) }
		val set = levels { sounds.entries[bass] = 50 }
		assertEquals(0, SoundLevels(listOf(set, default)).percent(pling, 2f))
		set.sounds.entries[pling] = 80
		assertEquals(80, SoundLevels(listOf(set, default)).percent(pling, 2f))
	}

	@Test
	fun `pitches Minecraft would cap still tell sounds apart, and the top of the scale is open`() {
		val sounds = SoundLevels(listOf(levels { soundPitches += SoundPitchLevel.around(pling, 4.0476f, 0) }))
		assertEquals(0, sounds.percent(pling, 4.0476f))
		assertEquals(100, sounds.percent(pling, 2f))
		val open = SoundPitchLevel.around(pling, 9f, 0)
		assertTrue(9f in open)
		assertTrue(2f !in open)
	}

	@Test
	fun `compiled levels do not follow later edits`() {
		val source = levels { sounds.entries[pling] = 50 }
		val sounds = SoundLevels(listOf(source))
		source.sounds.entries[pling] = 0
		assertEquals(50, sounds.percent(pling, 1f))
	}

	@Test
	fun `sounds are grouped by mob, block and item, others by their first part`() {
		assertEquals("minecraft:entity.enderman", SoundGroups.groupOf("minecraft:entity.enderman.teleport"))
		assertEquals("minecraft:block.note_block", SoundGroups.groupOf(pling))
		assertEquals("minecraft:music", SoundGroups.groupOf("minecraft:music.overworld.deep_dark"))
		assertEquals("minecraft:ui", SoundGroups.groupOf("minecraft:ui.button.click"))
		assertEquals("hypixel:other", SoundGroups.groupOf("hypixel:secret"))
		assertEquals("hypixel:mob", SoundGroups.groupOf("hypixel:mob/ghost/cry"))
	}

	@Test
	fun `names read like the game's things`() {
		assertEquals("Enderman", SoundGroups.groupTitle("minecraft:entity.enderman"))
		assertEquals("Entity", SoundGroups.kind("minecraft:entity.enderman"))
		assertEquals("General", SoundGroups.kind("minecraft:music"))
		assertEquals("Hypixel: Mob", SoundGroups.groupTitle("hypixel:mob"))
		assertEquals("Teleport", SoundGroups.soundTitle("minecraft:entity.enderman.teleport"))
		assertEquals("Note Block Pling", SoundGroups.fullTitle(pling))
		assertEquals("Secret", SoundGroups.fullTitle("hypixel:secret"))
	}

	@Test
	fun `recent sounds come latest first, once each, with their latest pitches`() {
		val recent = RecentSounds(limit = 2)
		recent.heard(pling, 1L, 3f, 1f, SoundSource.RECORDS)
		recent.heard(bass, 2L, 0.5f, 1f, SoundSource.RECORDS)
		recent.heard(pling, 3L, 3f, 2f, SoundSource.RECORDS)
		assertEquals(listOf(pling, bass), recent.latestFirst().map { it.id })
		val sound = recent.latestFirst().first()
		assertEquals(listOf(2f, 1f), sound.pitches())
		assertEquals(1f, sound.volume)
		recent.heard("minecraft:ui.button.click", 4L, 1f, 1f, SoundSource.UI)
		assertEquals(listOf("minecraft:ui.button.click", pling), recent.latestFirst().map { it.id })
	}
}
