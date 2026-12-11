package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.IslandType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SpotFarmConfigTest {
	private fun spot(name: String, island: IslandType, active: Boolean = true, vararg boxes: SpotFarmBoxCorners) = SpotFarmSpot().also {
		it.name = name
		it.island = island.name
		it.active = active
		it.boxes = boxes.toMutableList()
	}

	@Test
	fun `defaults match the agreed plan and survive normalization`() {
		val config = BridgeConfig()
		SpotFarmOptions.clampValues(config)
		assertFalse(config.spotFarmEnabled)
		assertTrue(config.spotFarmAutoWarp)
		assertFalse(config.spotFarmLobbyHop)
		assertEquals(3, config.spotFarmCrowdPlayers)
		assertEquals(2, config.spotFarmCrowdMinutes)
		assertEquals(8, config.spotFarmMinCps)
		assertEquals(12, config.spotFarmMaxCps)
		assertTrue(config.spotFarmBreaksEnabled)
		assertEquals(20, config.spotFarmBreakEveryMinMinutes)
		assertEquals(40, config.spotFarmBreakEveryMaxMinutes)
		assertEquals(60, config.spotFarmBreakMinSeconds)
		assertEquals(180, config.spotFarmBreakMaxSeconds)
		assertFalse(config.spotFarmPlayerNearbyStop)
		assertFalse(config.spotFarmSellOfferPrices)
		assertTrue(config.spotFarmFailsafeAlertEnabled)
		assertEquals(SpotFarmAttackMode.LEFT_CLICK, config.spotFarmAttackMode)
		assertEquals(3.0, config.spotFarmAttackRange)
		assertTrue(config.spotFarmTeleports, "Teleport Shortcuts is on by default")
		assertEquals(10, config.spotFarmTeleportMinDistance)
		assertEquals(0, config.spotFarmManaReserve)
	}

	@Test
	fun `normalization clamps and orders every number`() {
		val config = BridgeConfig().also {
			it.spotFarmMinCps = 15
			it.spotFarmMaxCps = 5
			it.spotFarmAttackRange = Double.NaN
			it.spotFarmLookSpeedPercent = 10
			it.spotFarmVariationPercent = 500
			it.spotFarmBreakEveryMinMinutes = 50
			it.spotFarmBreakEveryMaxMinutes = 10
			it.spotFarmBreakMinSeconds = 0
			it.spotFarmBreakMaxSeconds = 9_999
			it.spotFarmMaxRuntimeMinutes = -5
			it.spotFarmKillLimit = 1_000_000
			it.spotFarmPlayerNearbySeconds = 1
			it.spotFarmCrowdPlayers = 0
			it.spotFarmCrowdMinutes = 99
			it.spotFarmWeaponSlot = 12
			it.spotFarmAttackMode = null
			it.spotFarmRequiredItem = "  §aHyperion  "
			it.spotFarmFailsafeAlertSoundVolume = Float.NaN
			it.spotFarmFailsafeAlertSoundPitch = 0f
			it.spotFarmSelectedSpotId = "missing"
			it.spotFarmTeleportMinDistance = 1
			it.spotFarmManaReserve = 99_999
		}
		SpotFarmOptions.clampValues(config)
		assertEquals(5, config.spotFarmMinCps)
		assertEquals(15, config.spotFarmMaxCps)
		assertEquals(SpotFarmOptions.DEFAULT_ATTACK_RANGE, config.spotFarmAttackRange)
		assertEquals(50, config.spotFarmLookSpeedPercent)
		assertEquals(100, config.spotFarmVariationPercent)
		assertEquals(10, config.spotFarmBreakEveryMinMinutes)
		assertEquals(50, config.spotFarmBreakEveryMaxMinutes)
		assertEquals(1, config.spotFarmBreakMinSeconds)
		assertEquals(SpotFarmOptions.MAX_BREAK_SECONDS, config.spotFarmBreakMaxSeconds)
		assertEquals(0, config.spotFarmMaxRuntimeMinutes)
		assertEquals(SpotFarmOptions.MAX_KILL_LIMIT, config.spotFarmKillLimit)
		assertEquals(SpotFarmOptions.MIN_PLAYER_NEARBY_SECONDS, config.spotFarmPlayerNearbySeconds)
		assertEquals(1, config.spotFarmCrowdPlayers)
		assertEquals(SpotFarmOptions.MAX_CROWD_MINUTES, config.spotFarmCrowdMinutes)
		assertEquals(9, config.spotFarmWeaponSlot)
		assertEquals(SpotFarmAttackMode.LEFT_CLICK, config.spotFarmAttackMode)
		assertEquals("Hyperion", config.spotFarmRequiredItem)
		assertEquals(1.0f, config.spotFarmFailsafeAlertSoundVolume)
		assertEquals(0.1f, config.spotFarmFailsafeAlertSoundPitch)
		assertEquals("", config.spotFarmSelectedSpotId)
		assertEquals(SpotFarmOptions.MIN_TELEPORT_MIN_DISTANCE, config.spotFarmTeleportMinDistance)
		assertEquals(SpotFarmOptions.MAX_MANA_RESERVE, config.spotFarmManaReserve)
		config.spotFarmTeleportMinDistance = 99
		config.spotFarmManaReserve = -1
		SpotFarmOptions.clampValues(config)
		assertEquals(SpotFarmOptions.MAX_TELEPORT_MIN_DISTANCE, config.spotFarmTeleportMinDistance)
		assertEquals(0, config.spotFarmManaReserve)
	}

	@Test
	fun `the slayer settings default off, clamp and survive a copy`() {
		val defaults = BridgeConfig()
		assertFalse(defaults.spotFarmSlayerEnabled)
		assertEquals(1, defaults.spotFarmSlayerTier)
		assertEquals(0, defaults.spotFarmMinibossWeaponSlot)
		assertEquals(0, defaults.spotFarmSlayerMinPurse)
		val config = BridgeConfig().also {
			it.spotFarmSlayerEnabled = true
			it.spotFarmSlayerTier = 9
			it.spotFarmMinibossWeaponSlot = 12
			it.spotFarmSlayerMinPurse = -5
		}
		SpotFarmOptions.clampValues(config)
		assertEquals(5, config.spotFarmSlayerTier)
		assertEquals(9, config.spotFarmMinibossWeaponSlot)
		assertEquals(0, config.spotFarmSlayerMinPurse)
		config.spotFarmSlayerTier = 0
		config.spotFarmMinibossWeaponSlot = -1
		config.spotFarmSlayerMinPurse = Int.MAX_VALUE
		SpotFarmOptions.clampValues(config)
		assertEquals(1, config.spotFarmSlayerTier)
		assertEquals(0, config.spotFarmMinibossWeaponSlot)
		assertEquals(SpotFarmOptions.MAX_SLAYER_MIN_PURSE, config.spotFarmSlayerMinPurse)
		config.spotFarmMinibossWeaponSlot = 4
		config.spotFarmSlayerTier = 3
		val copy = config.copy()
		assertTrue(copy.spotFarmSlayerEnabled)
		assertEquals(3, copy.spotFarmSlayerTier)
		assertEquals(4, copy.spotFarmMinibossWeaponSlot)
		assertEquals(SpotFarmOptions.MAX_SLAYER_MIN_PURSE, copy.spotFarmSlayerMinPurse)
	}

	@Test
	fun `a config copy owns its rules and spots`() {
		val config = BridgeConfig().also {
			SpotFarmSpotEditorFree.applyCrypt(it)
			it.spotFarmTeleports = false
			it.spotFarmTeleportMinDistance = 17
			it.spotFarmManaReserve = 300
		}
		val copy = config.copy()
		assertFalse(copy.spotFarmTeleports)
		assertEquals(17, copy.spotFarmTeleportMinDistance)
		assertEquals(300, copy.spotFarmManaReserve)
		copy.spotFarmRules[0].label = "changed"
		copy.spotFarmSpots[0].boxes[0].x1 = 0
		assertNotEquals("changed", config.spotFarmRules[0].label)
		assertNotEquals(0, config.spotFarmSpots[0].boxes[0].x1)
	}

	@Test
	fun `spots are normalized to one active spot per island with unique names and bounded boxes`() {
		val first = spot("Crypt", IslandType.HUB, true, SpotFarmBoxCorners.of(0, 64, 0, 500, 64, 10))
		val second = spot("crypt", IslandType.HUB, true)
		val park = spot("Park", IslandType.THE_PARK, true).also {
			it.island = "the_park"
			it.selectedBox = 5
		}
		val twin = park.copy()
		val spots = SpotFarmSpot.normalize(listOf(first, second, park, null, twin))
		assertEquals(4, spots.size)
		assertTrue(spots[0].active)
		assertFalse(spots[1].active, "the second Hub spot loses active")
		assertEquals("crypt 2", spots[1].name)
		assertEquals(SpotFarmSpot.MAX_EDGE - 1, spots[0].boxes[0].x2, "edge clamped from the first corner")
		assertEquals("THE_PARK", spots[2].island)
		assertEquals(0, spots[2].selectedBox)
		assertNotEquals(spots[2].id, spots[3].id, "a duplicated id is replaced")
		assertFalse(spots[3].active)
	}

	@Test
	fun `the weapon override of a rule replaces the global weapon`() {
		assertEquals(SpotFarmWeapon.Choice(2, SpotFarmAttackMode.LEFT_CLICK), SpotFarmWeapon.choice(null, 3, SpotFarmAttackMode.LEFT_CLICK))
		val rule = SpotFarmMobRule().also {
			it.weaponSlot = 7
			it.attackMode = SpotFarmAttackMode.RIGHT_CLICK
		}
		assertEquals(SpotFarmWeapon.Choice(0, SpotFarmAttackMode.LEFT_CLICK), SpotFarmWeapon.choice(rule, 0, SpotFarmAttackMode.LEFT_CLICK))
		rule.weaponOverride = true
		assertEquals(SpotFarmWeapon.Choice(6, SpotFarmAttackMode.RIGHT_CLICK), SpotFarmWeapon.choice(rule, 1, SpotFarmAttackMode.LEFT_CLICK))
	}

	@Test
	fun `a run watches the global weapon slot and the enabled rules' overrides once each`() {
		fun rule(slot: Int, override: Boolean, enabled: Boolean = true) = SpotFarmMobRule().also {
			it.weaponSlot = slot
			it.weaponOverride = override
			it.enabled = enabled
		}
		assertEquals(listOf(0), SpotFarmWeapon.slots(emptyList(), 1).toList())
		val rules = listOf(rule(3, override = true), rule(5, override = false), rule(7, override = true, enabled = false), rule(1, override = true), rule(3, override = true))
		assertEquals(listOf(1, 2, 0), SpotFarmWeapon.slots(rules, 2).toList(), "global slot first, overrides of enabled rules, no repeats")
		assertEquals(listOf(8, 0), SpotFarmWeapon.slots(listOf(rule(0, override = true)), 12).toList(), "slots clamped to 1..9")
	}

	@Test
	fun `the failsafe alarm sound follows the alert setting`() {
		val config = BridgeConfig()
		config.spotFarmFailsafeAlertEnabled = false
		assertNull(SpotFarmOptions.failsafeAlertSound(config))
		config.spotFarmFailsafeAlertEnabled = true
		config.spotFarmFailsafeAlertSoundId = "minecraft:block.note_block.bell"
		config.spotFarmFailsafeAlertSoundVolume = 1.5f
		config.spotFarmFailsafeAlertSoundPitch = 0.5f
		val sound = assertNotNull(SpotFarmOptions.failsafeAlertSound(config))
		assertEquals("minecraft:block.note_block.bell", sound.id)
		assertEquals(1.5f, sound.volume)
		assertEquals(0.5f, sound.pitch)
	}

	@Test
	fun `the required item matches by skyblock id, item id or name`() {
		assertTrue(SpotFarmWeapon.matches("", "", "", ""), "no requirement")
		assertTrue(SpotFarmWeapon.matches("aspect_of_the_end", "ASPECT_OF_THE_END", "minecraft:diamond_sword", "Aspect of the End"))
		assertTrue(SpotFarmWeapon.matches("diamond_sword", "", "minecraft:diamond_sword", "Sword"))
		assertTrue(SpotFarmWeapon.matches("minecraft:diamond_sword", "", "minecraft:diamond_sword", "Sword"))
		assertTrue(SpotFarmWeapon.matches("livid", "LIVID_DAGGER", "minecraft:iron_sword", "Livid Dagger"))
		assertFalse(SpotFarmWeapon.matches("hyperion", "LIVID_DAGGER", "minecraft:iron_sword", "Livid Dagger"))
		assertFalse(SpotFarmWeapon.matches("hyperion", "", "", ""), "an empty hand fails a requirement")
	}

	@Test
	fun `attack range and look settings convert for the bot`() {
		assertEquals(3.0, SpotFarmOptions.effectiveRange(5.0, SpotFarmAttackMode.LEFT_CLICK), "melee reach")
		assertEquals(2.0, SpotFarmOptions.effectiveRange(2.0, SpotFarmAttackMode.LEFT_CLICK))
		assertEquals(5.0, SpotFarmOptions.effectiveRange(5.0, SpotFarmAttackMode.RIGHT_CLICK))
		assertEquals(SpotFarmOptions.MAX_ATTACK_RANGE, SpotFarmOptions.effectiveRange(50.0, SpotFarmAttackMode.RIGHT_CLICK))
		assertEquals(1.0, SpotFarmOptions.lookSpeedFactor(100))
		assertEquals(1.5, SpotFarmOptions.lookSpeedFactor(400))
		assertEquals(0.5, SpotFarmOptions.variation(50))
	}

	@Test
	fun `the farmed spot is the active one of the island, else the selected one with auto warp`() {
		val hub = spot("Hub Crypt", IslandType.HUB)
		val park = spot("Park", IslandType.THE_PARK)
		val config = BridgeConfig().also {
			it.spotFarmSpots = mutableListOf(hub, park)
			it.spotFarmSelectedSpotId = park.id
		}
		assertSame(hub, SpotFarmOptions.spotFor(config, IslandType.HUB))
		assertSame(park, SpotFarmOptions.spotFor(config, IslandType.DWARVEN_MINES))
		assertSame(park, SpotFarmOptions.spotFor(config, null))
		config.spotFarmAutoWarp = false
		assertNull(SpotFarmOptions.spotFor(config, IslandType.DWARVEN_MINES))
		config.spotFarmAutoWarp = true
		config.spotFarmSelectedSpotId = ""
		assertNull(SpotFarmOptions.spotFor(config, IslandType.DWARVEN_MINES), "two active spots: which one is unclear")
		park.active = false
		assertSame(hub, SpotFarmOptions.spotFor(config, IslandType.DWARVEN_MINES))
	}

	@Test
	fun `the crypt preset adds the ghoul rules once and the hub crypt spot`() {
		val rules = SpotFarmPresets.appliedRules(emptyList(), SpotFarmPresets.Preset.CRYPT)
		assertEquals(listOf("Golden Ghoul", "Crypt Ghoul"), rules.map { it.label })
		rules[1].priority = 9
		val again = SpotFarmPresets.appliedRules(rules, SpotFarmPresets.Preset.GRAVEYARD)
		assertEquals(2, again.size, "equal rules are not added twice")
		assertEquals(9, again[1].priority, "an edited rule stays as edited")

		val spots = SpotFarmPresets.appliedSpots(emptyList(), SpotFarmPresets.Preset.CRYPT)
		val crypt = spots.single()
		assertEquals("Hub Crypt", crypt.name)
		assertEquals(IslandType.HUB.name, crypt.island)
		assertTrue(crypt.active)
		assertEquals(listOf("crypt east", "crypt west", "crypt tunnels"), crypt.boxes.map { it.name })
		assertEquals(SpotFarmBox(-120, 39, -100, -78, 48, -74), crypt.boxes[0].box())
		assertEquals(SpotFarmBox(-138, 42, -149, -107, 48, -119), crypt.boxes[1].box())
		assertEquals(SpotFarmBox(-138, 47, -135, -50, 56, -86), crypt.boxes[2].box())
	}

	@Test
	fun `reapplying the crypt preset resets the spot, keeps its id and makes it active`() {
		val other = spot("Graveyard", IslandType.HUB, true)
		val crypt = SpotFarmPresets.appliedSpots(emptyList(), SpotFarmPresets.Preset.CRYPT).single().also {
			it.active = false
			it.boxes.removeAt(0)
			it.name = "hub crypt"
		}
		val spots = SpotFarmPresets.appliedSpots(listOf(other, crypt), SpotFarmPresets.Preset.CRYPT)
		assertEquals(2, spots.size)
		val reset = spots.first { it.id == crypt.id }
		assertEquals("Hub Crypt", reset.name)
		assertEquals(3, reset.boxes.size)
		assertTrue(reset.active)
		assertFalse(spots.first { it.id == other.id }.active, "one active spot per island")
		assertEquals(listOf(other.id, crypt.id), SpotFarmPresets.appliedSpots(listOf(other, crypt), SpotFarmPresets.Preset.GRAVEYARD).map { it.id })
	}

	@Test
	fun `presets are found by id`() {
		assertEquals(SpotFarmPresets.Preset.CRYPT, SpotFarmPresets.Preset.fromId(" CRYPT "))
		assertEquals(SpotFarmPresets.Preset.GRAVEYARD, SpotFarmPresets.Preset.fromId("graveyard"))
		assertNull(SpotFarmPresets.Preset.fromId("dragons"))
	}

	@Test
	fun `the crypt preset refuses a full spot list and leaves the rules alone`() {
		val config = BridgeConfig()
		config.spotFarmSpots = MutableList(SpotFarmSpot.MAX_SPOTS) { index -> spot("Spot $index", IslandType.HUB, index == 0) }
		val error = assertFailsWith<SpotFarmSpotEditor.EditError> { SpotFarmSpotEditor.applyPreset(config, SpotFarmPresets.Preset.CRYPT) }
		assertTrue(error.message.orEmpty().contains("Hub Crypt"))
		assertTrue(config.spotFarmRules.isEmpty(), "no rules added when the spot is refused")
		assertEquals(SpotFarmSpot.MAX_SPOTS, config.spotFarmSpots.size)
		assertEquals("", config.spotFarmSelectedSpotId)
	}

	@Test
	fun `the island plan farms, warps, waits or stops`() {
		val plan = SpotFarmIslandPlan
		assertEquals(SpotFarmIslandPlan.Action.FARM, plan.decide(IslandType.HUB, IslandType.HUB, autoWarp = false, travelBusy = false))
		assertEquals(SpotFarmIslandPlan.Action.WARP, plan.decide(IslandType.THE_PARK, IslandType.HUB, autoWarp = true, travelBusy = false))
		assertEquals(SpotFarmIslandPlan.Action.STOP, plan.decide(IslandType.THE_PARK, IslandType.HUB, autoWarp = false, travelBusy = false))
		assertEquals(SpotFarmIslandPlan.Action.WAIT, plan.decide(null, IslandType.HUB, autoWarp = true, travelBusy = false), "limbo or loading")
		assertEquals(SpotFarmIslandPlan.Action.WAIT, plan.decide(IslandType.THE_PARK, IslandType.HUB, autoWarp = true, travelBusy = true))
		assertEquals(SpotFarmIslandPlan.Action.STOP, plan.decide(IslandType.HUB, null, autoWarp = true, travelBusy = false), "spot without island")
	}

	@Test
	fun `a crowd calls for a hop only after the players stayed for the whole time`() {
		val crowd = SpotFarmIslandPlan.Crowd()
		assertFalse(crowd.observe(3, 1_000L, threshold = 3, minutes = 2))
		assertFalse(crowd.observe(4, 120_999L, threshold = 3, minutes = 2))
		assertTrue(crowd.observe(3, 121_000L, threshold = 3, minutes = 2))
		assertFalse(crowd.observe(2, 130_000L, threshold = 3, minutes = 2), "the crowd thinned out")
		assertEquals(0L, crowd.crowdedSinceMs)
		assertFalse(crowd.observe(5, 140_000L, threshold = 3, minutes = 2), "the timer starts over")
		crowd.reset()
		assertEquals(0L, crowd.crowdedSinceMs)
	}
}

/** Applies the crypt preset without the editor (whose summary text needs the island display names of the game). */
private object SpotFarmSpotEditorFree {
	fun applyCrypt(config: BridgeConfig) {
		config.spotFarmRules = SpotFarmPresets.appliedRules(config.spotFarmRules, SpotFarmPresets.Preset.CRYPT)
		config.spotFarmSpots = SpotFarmPresets.appliedSpots(config.spotFarmSpots, SpotFarmPresets.Preset.CRYPT)
	}
}
