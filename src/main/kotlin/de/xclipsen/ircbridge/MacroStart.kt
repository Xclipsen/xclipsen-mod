package de.xclipsen.ircbridge

import kotlin.reflect.KMutableProperty1

/** What a macro sets up before every start: the Profiles profile to activate (blank: keep) and the loadout to equip (0: none). */
internal data class MacroStartSetup(val profileId: String, val loadoutSlot: Int)

/**
 * Where each macro keeps its [MacroStartSetup] in the config: its "Profile on Start" and "Loadout on Start". The module
 * settings, the Profiles screen, the launcher and the normalization all go through it, so a new macro is one entry here.
 */
internal enum class MacroStart(
	private val profile: KMutableProperty1<BridgeConfig, String>,
	private val loadout: KMutableProperty1<BridgeConfig, Int>,
) {
	EXPERIMENTS(BridgeConfig::autoExperimentsStartProfileId, BridgeConfig::autoExperimentsStartLoadoutSlot),
	HIDEONLEAF(BridgeConfig::hideonleafMacroStartProfileId, BridgeConfig::hideonleafMacroStartLoadoutSlot),
	AUTO_MINER(BridgeConfig::autoMinerStartProfileId, BridgeConfig::autoMinerStartLoadoutSlot),
	COMMISSIONS(BridgeConfig::commissionMacroStartProfileId, BridgeConfig::commissionMacroStartLoadoutSlot),
	ROUTE_MINER(BridgeConfig::routeMinerStartProfileId, BridgeConfig::routeMinerStartLoadoutSlot),
	DIVAN(BridgeConfig::divanMacroStartProfileId, BridgeConfig::divanMacroStartLoadoutSlot),
	MOB_KILLING(BridgeConfig::mobKillingStartProfileId, BridgeConfig::mobKillingStartLoadoutSlot),
	FAIRY_SOULS(BridgeConfig::autoFairySoulsStartProfileId, BridgeConfig::autoFairySoulsStartLoadoutSlot),
	;

	fun of(config: BridgeConfig): MacroStartSetup = MacroStartSetup(profileId(config), loadoutSlot(config))

	fun profileId(config: BridgeConfig): String = profile.get(config)

	fun setProfileId(config: BridgeConfig, id: String) = profile.set(config, id)

	fun loadoutSlot(config: BridgeConfig): Int = loadout.get(config)

	fun setLoadoutSlot(config: BridgeConfig, slot: Int) = loadout.set(config, slot)

	companion object {
		/** A deleted profile or an impossible slot falls back to "Keep current"; pure, run on every load. */
		fun normalize(config: BridgeConfig) {
			val profiles = config.activityProfiles.mapTo(HashSet(), ActivityProfile::id)
			for (start in entries) {
				// Hand-edited JSON may hold a null.
				val id: String? = start.profile.get(config)
				start.profile.set(config, id.orEmpty().takeIf { it in profiles }.orEmpty())
				start.loadout.set(config, start.loadout.get(config).takeIf { it in 0..ProfilesFeature.LOADOUT_SLOT_COUNT } ?: 0)
			}
		}
	}
}
