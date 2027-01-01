package de.xclipsen.ircbridge

import kotlin.test.Test
import kotlin.test.assertEquals

class MacroStartSetupTest {
	private fun config(vararg profileIds: String) = BridgeConfig().apply {
		activityProfiles = profileIds.mapTo(mutableListOf()) { id -> ActivityProfile().also { it.id = id; it.name = "Profile $id" } }
	}

	@Test
	fun `a profile that still exists and a page one slot are kept`() {
		val config = config("a", "b").apply {
			hideonleafMacroStartProfileId = "b"
			hideonleafMacroStartLoadoutSlot = ProfilesFeature.LOADOUT_SLOT_COUNT
			autoExperimentsStartProfileId = "a"
			autoExperimentsStartLoadoutSlot = 1
			mobKillingStartProfileId = "b"
			mobKillingStartLoadoutSlot = 3
			autoFairySoulsStartProfileId = "a"
			autoFairySoulsStartLoadoutSlot = 2
		}
		MacroStart.normalize(config)
		assertEquals("b", config.hideonleafMacroStartProfileId)
		assertEquals(ProfilesFeature.LOADOUT_SLOT_COUNT, config.hideonleafMacroStartLoadoutSlot)
		assertEquals("a", config.autoExperimentsStartProfileId)
		assertEquals(1, config.autoExperimentsStartLoadoutSlot)
		assertEquals("b", config.mobKillingStartProfileId)
		assertEquals(3, config.mobKillingStartLoadoutSlot)
		assertEquals("a", config.autoFairySoulsStartProfileId)
		assertEquals(2, config.autoFairySoulsStartLoadoutSlot)
	}

	@Test
	fun `a deleted profile and an impossible slot fall back to keep current`() {
		val config = config("a").apply {
			hideonleafMacroStartProfileId = "deleted"
			hideonleafMacroStartLoadoutSlot = ProfilesFeature.LOADOUT_SLOT_COUNT + 1
			autoExperimentsStartLoadoutSlot = -3
			mobKillingStartProfileId = "deleted"
			mobKillingStartLoadoutSlot = -1
			autoFairySoulsStartProfileId = "deleted"
			autoFairySoulsStartLoadoutSlot = -1
		}
		MacroStart.normalize(config)
		assertEquals("", config.hideonleafMacroStartProfileId)
		assertEquals(0, config.hideonleafMacroStartLoadoutSlot)
		assertEquals("", config.autoExperimentsStartProfileId)
		assertEquals(0, config.autoExperimentsStartLoadoutSlot)
		assertEquals("", config.mobKillingStartProfileId)
		assertEquals(0, config.mobKillingStartLoadoutSlot)
		assertEquals("", config.autoFairySoulsStartProfileId)
		assertEquals(0, config.autoFairySoulsStartLoadoutSlot)
	}

	@Test
	fun `every macro has fields of its own, which a copy keeps`() {
		val config = config("a")
		MacroStart.entries.forEach {
			it.setProfileId(config, "profile ${it.name}")
			it.setLoadoutSlot(config, it.ordinal + 1)
		}
		val copy = config.copy()
		MacroStart.entries.forEach { assertEquals(MacroStartSetup("profile ${it.name}", it.ordinal + 1), it.of(copy)) }
	}

	@Test
	fun `copy keeps the start setup`() {
		val config = config("a").apply {
			hideonleafMacroStartProfileId = "a"
			hideonleafMacroStartLoadoutSlot = 4
			autoExperimentsStartProfileId = "a"
			autoExperimentsStartLoadoutSlot = 2
		}.copy()
		assertEquals("a", config.hideonleafMacroStartProfileId)
		assertEquals(4, config.hideonleafMacroStartLoadoutSlot)
		assertEquals("a", config.autoExperimentsStartProfileId)
		assertEquals(2, config.autoExperimentsStartLoadoutSlot)
	}
}
