package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.IslandType

/**
 * What the mining engine mines right now: the targeting mode, families and block IDs and whether it uses the pickaxe
 * ability. Pure, unit-tested.
 *
 * The Auto Miner ([resolve]), from its Preset, the manual (Custom) settings, where the player is and the running event:
 * - Custom: the manual settings (Mode, Targets, Custom Blocks, Use Pickaxe Ability; Mineshaft Hunting in the Glacite
 *   Tunnels).
 * - Mineshaft: Mineshaft hunting with every pity block of the Glacite Tunnels, no pickaxe ability.
 * - The Mithril Gourmand (Dwarven Mines) wins in every preset: Mithril in the Gourmand Mode, Titanium only while no
 *   Mithril can be mined ([Plan.fallbackFamilies]: left standing it keeps Mithril spots), and the ability always on
 *   (Pickobulus onto Mithril; Mineshaft hunting, which keeps it off, does not run meanwhile).
 *
 * The Commission Macro ([commission]): only the ore of the chosen commission ([AutoMinerCommissions]), Fastest within it
 * (Pickobulus only onto that ore, as the targeting aims it at the request's families).
 */
internal object AutoMinerPlan {
	enum class Kind { CUSTOM, MINESHAFT, COMMISSIONS, GOURMAND }

	/** The stored settings a plan is made from; [preset] is one of [AutoMinerOptions.PRESETS]. */
	data class Settings(
		val preset: String = AutoMinerOptions.PRESET_CUSTOM,
		val fastest: Boolean = false,
		val families: Set<String> = emptySet(),
		val blockIds: Set<String> = emptySet(),
		val useAbility: Boolean = true,
		val mineshaftHunting: Boolean = false,
		val wishedShaft: String? = null,
		val gourmandFastest: Boolean = true,
	)

	data class Plan(
		val kind: Kind,
		val mode: AutoMinerTargeting.Mode,
		val families: Set<String>,
		val blockIds: Set<String> = emptySet(),
		/** Families mined only while none of [families] can be ([AutoMinerTargeting.TargetRequest.fallbackFamilies]). */
		val fallbackFamilies: Set<String> = emptySet(),
		val wishedShaft: String? = null,
		val useAbility: Boolean,
	) {
		/** Mineshaft hunting: the portal line stops the run with the alarm. */
		val huntsMineshafts: Boolean get() = mode == AutoMinerTargeting.Mode.MINESHAFT
	}

	/**
	 * The Auto Miner's plan for [settings] on [island] ([glacite]: in the Glacite Tunnels), with the Mithril Gourmand
	 * running ([gourmand]).
	 */
	fun resolve(settings: Settings, island: IslandType?, glacite: Boolean, gourmand: Boolean): Plan {
		val preset = AutoMinerOptions.normalizePreset(settings.preset)
		val ability = if (preset == AutoMinerOptions.PRESET_MINESHAFT) false else settings.useAbility
		if (gourmand && island == IslandType.DWARVEN_MINES) {
			return Plan(Kind.GOURMAND, mode(settings.gourmandFastest), GOURMAND_FAMILIES, fallbackFamilies = GOURMAND_FALLBACK, useAbility = true)
		}
		return when {
			preset == AutoMinerOptions.PRESET_MINESHAFT -> mineshaft(settings, ability)
			settings.mineshaftHunting && glacite -> mineshaft(settings, ability)
			else -> Plan(
				Kind.CUSTOM, mode(settings.fastest), AutoMinerTargets.usable(settings.families, island, glacite),
				settings.blockIds, useAbility = ability,
			)
		}
	}

	/**
	 * The Commission Macro's plan: the ore of the chosen commission ([family], null while none is chosen: no targets)
	 * where it is an ore ([AutoMinerTargets.usable]), Fastest within it, the pickaxe ability when [useAbility].
	 */
	fun commission(family: String?, island: IslandType?, glacite: Boolean, useAbility: Boolean): Plan = Plan(
		Kind.COMMISSIONS, AutoMinerTargeting.Mode.FASTEST,
		family?.let { AutoMinerTargets.usable(setOf(it), island, glacite) }.orEmpty(), useAbility = useAbility,
	)

	private fun mineshaft(settings: Settings, ability: Boolean) = Plan(
		Kind.MINESHAFT, AutoMinerTargeting.Mode.MINESHAFT, AutoMinerTargets.TUNNEL_FAMILIES,
		wishedShaft = settings.wishedShaft, useAbility = ability,
	)

	private fun mode(fastest: Boolean) = if (fastest) AutoMinerTargeting.Mode.FASTEST else AutoMinerTargeting.Mode.BEST

	val GOURMAND_FAMILIES = setOf("mithril")
	val GOURMAND_FALLBACK = setOf("titanium")
}
