package de.xclipsen.ircbridge.effects

import com.google.gson.Gson
import de.xclipsen.ircbridge.ActivityProfile
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ProfilesFeature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EffectSetsTest {
	private val profileId = "00000000-0000-4000-8000-000000000001"
	private val growl = "minecraft:entity.ender_dragon.growl"

	private fun set(id: String, name: String, percent: Int = 0) = EffectSet().also {
		it.id = id
		it.name = name
		it.levels.sounds.entries[growl] = percent
	}

	/** One active profile that uses the set `quiet`. */
	private fun config(): BridgeConfig = BridgeConfig().also { config ->
		config.profilesModuleEnabled = true
		config.effectSets = mutableListOf(set("quiet", "Quiet"))
		config.activityProfiles = mutableListOf(ActivityProfile().also {
			it.id = profileId
			it.name = "Dungeons"
			it.effectSetId = "quiet"
		})
		config.activeActivityProfileId = profileId
	}

	@Test
	fun `the active profile's set comes before Default`() {
		val config = config()
		config.effectLevels.sounds.entries[growl] = 60
		assertEquals(listOf(config.effectSets.single().levels, config.effectLevels), EffectSets.layers(config))
		assertEquals(0, SoundLevels(EffectSets.layers(config)).percent(growl, 1f))
	}

	@Test
	fun `without an active profile, its module or its set Default applies`() {
		for (change in listOf<BridgeConfig.() -> Unit>(
			{ activeActivityProfileId = "" },
			{ profilesModuleEnabled = false },
			{ activityProfiles.single().effectSetId = "" },
			{ effectSets.clear() },
		)) {
			val config = config().apply(change)
			assertNull(EffectSets.active(config))
			assertSame(config.effectLevels, EffectSets.layers(config).single())
		}
	}

	@Test
	fun `a profile keeps its set until the set is deleted`() {
		val config = config()
		ProfilesFeature.normalizeConfig(config)
		assertEquals("quiet", config.activityProfiles.single().effectSetId)
		config.effectSets.clear()
		ProfilesFeature.normalizeConfig(config)
		assertEquals("", config.activityProfiles.single().effectSetId)
	}

	@Test
	fun `broken sets are repaired, names and ids are unique`() {
		val json = """[null,{"id":"a","name":"Mining","levels":null},{"id":"a","name":"mining"},{"id":null,"name":null},{"id":"d","name":"Default"}]"""
		val sets = EffectSets.normalized(Gson().fromJson(json, Array<EffectSet?>::class.java).toList())
		assertEquals(listOf("Mining", "mining 2", "Set", "Default 2"), sets.map { it.name })
		assertEquals(4, sets.map { it.id }.toSet().size)
		assertTrue(sets.all { it.id.isNotEmpty() && it.levels.isEmpty() })
		assertEquals("a", sets.first().id)
		assertTrue(EffectSets.normalized(null).isEmpty())
		assertEquals(EffectSets.MAX_SETS, EffectSets.normalized(List(50) { set("$it", "Set") }).size)
	}

	@Test
	fun `a copy of the config shares no set with it`() {
		val config = config()
		val copy = config.copy()
		assertNotSame(config.effectSets.single(), copy.effectSets.single())
		copy.effectSets.single().levels.sounds.entries[growl] = 90
		assertEquals(0, config.effectSets.single().levels.sounds.entries[growl])
		assertEquals("quiet", copy.activityProfiles.single().effectSetId)
	}
}
