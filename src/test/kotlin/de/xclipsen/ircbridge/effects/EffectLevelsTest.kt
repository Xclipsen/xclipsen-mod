package de.xclipsen.ircbridge.effects

import com.google.gson.Gson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EffectLevelsTest {
	private val teleport = "minecraft:entity.enderman.teleport"
	private val enderman = "minecraft:entity.enderman"

	@Test
	fun `the entry's own level beats its group, and without one it follows the group`() {
		val levels = LevelMap().also { it.groups[enderman] = 0 }
		assertEquals(0, LevelRules.entry(listOf(levels), teleport, enderman))
		levels.entries[teleport] = 100
		assertEquals(100, LevelRules.entry(listOf(levels), teleport, enderman))
	}

	@Test
	fun `the first layer that says anything wins, also with its group over a later entry`() {
		val set = LevelMap().also { it.groups[enderman] = 0 }
		val default = LevelMap().also { it.entries[teleport] = 50 }
		assertEquals(0, LevelRules.entry(listOf(set, default), teleport, enderman))
		assertEquals(50, LevelRules.entry(listOf(LevelMap(), default), teleport, enderman))
	}

	@Test
	fun `setting the inherited level stores nothing`() {
		val levels = LevelMap().also { it.groups[enderman] = 40 }
		LevelRules.setEntry(listOf(levels), teleport, enderman, 100)
		assertEquals(100, levels.entries[teleport])
		LevelRules.setEntry(listOf(levels), teleport, enderman, 40)
		assertTrue(levels.entries.isEmpty())
		LevelRules.setGroup(listOf(levels), enderman, EffectLevels.NORMAL)
		assertTrue(levels.isEmpty())
	}

	@Test
	fun `a set's group level is kept even when Default's group has the same`() {
		val default = LevelMap().also { it.entries[teleport] = 0 }
		val set = LevelMap()
		LevelRules.setGroup(listOf(set, default), enderman, 100)
		assertEquals(100, LevelRules.entry(listOf(set, default), teleport, enderman))
	}

	@Test
	fun `a broken file is repaired`() {
		val json = """{"sounds":{"entries":{"a":900,"b":-5,"":10,"c":null},"groups":null},
			"soundPitches":[null,{"sound":"","percent":10},{"sound":"minecraft:block.note_block.pling","from":1.8,"to":1.2,"percent":500}]}"""
		val levels = EffectLevels.normalized(Gson().fromJson(json, EffectLevels::class.java))
		assertEquals(mapOf("a" to 200, "b" to 0), levels.sounds.entries.toMap())
		assertTrue(levels.sounds.groups.isEmpty())
		val range = levels.soundPitches.single()
		assertEquals(1.2f, range.from)
		assertEquals(1.8f, range.to)
		assertEquals(200, range.percent)
		assertTrue(EffectLevels.normalized(null).isEmpty())
	}

	@Test
	fun `a copy shares nothing with its original`() {
		val original = EffectLevels().also {
			it.sounds.entries[teleport] = 10
			it.soundPitches += SoundPitchLevel.around(teleport, 1f, 20)
		}
		val copy = original.copy()
		copy.sounds.entries[teleport] = 90
		copy.soundPitches.single().percent = 90
		assertEquals(10, original.sounds.entries[teleport])
		assertEquals(20, original.soundPitches.single().percent)
	}

	@Test
	fun `a range around a heard pitch holds that pitch and not its neighbours`() {
		val range = SoundPitchLevel.around("minecraft:block.note_block.pling", 1.4920635f, 0)
		assertTrue(1.4920635f in range)
		assertFalse(1.55f in range)
		assertFalse(1.40f in range)
	}
}
