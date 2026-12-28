package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerTargeting
import de.xclipsen.ircbridge.IslandType

/**
 * What the mining engine mines right now: the targeting mode, the families and whether it uses the pickaxe ability.
 * Pure, unit-tested.
 *
 * The Auto Miner ([resolve]), from its settings, the vein it chose at the start, where the player is and the running
 * event:
 * - The vein ([AutoMinerTargets.veinOf]) in the Mode, with Use Pickaxe Ability.
 * - Mineshaft Hunting, in the Glacite Tunnels only: every pity block of the tunnels, no pickaxe ability.
 * - The Mithril Gourmand (Dwarven Mines) wins over both: Mithril in the Gourmand Mode, Titanium only while no Mithril
 *   can be mined ([Plan.fallbackFamilies]: left standing it keeps Mithril spots), and the ability always on (Pickobulus
 *   onto Mithril; Mineshaft hunting, which keeps it off, does not run meanwhile).
 *
 * The Commission Macro ([commission]) and the Route Miner ([route]): only the ore of the chosen commission ([AutoMinerCommissions]) or of the route's spot, Fastest within it
 * (Pickobulus only onto that ore, as the targeting aims it at the request's families).
 */
internal object AutoMinerPlan {
	enum class Kind { VEIN, MINESHAFT, COMMISSIONS, ROUTE, GOURMAND }

	/** The stored settings a plan is made from. */
	data class Settings(
		val fastest: Boolean = false,
		val useAbility: Boolean = true,
		val mineshaftHunting: Boolean = false,
		val wishedShaft: String? = null,
		val gourmandFastest: Boolean = true,
	)

	data class Plan(
		val kind: Kind,
		val mode: AutoMinerTargeting.Mode,
		val families: Set<String>,
		/** Families mined only while none of [families] can be ([AutoMinerTargeting.TargetRequest.fallbackFamilies]). */
		val fallbackFamilies: Set<String> = emptySet(),
		val wishedShaft: String? = null,
		val useAbility: Boolean,
	) {
		/** Mineshaft hunting: the portal line sounds the alarm, and the run goes to the portal ([PortalTrip]). */
		val huntsMineshafts: Boolean get() = mode == AutoMinerTargeting.Mode.MINESHAFT
	}

	/**
	 * The Auto Miner's plan for [settings] on [island] ([glacite]: in the Glacite Tunnels), with the Mithril Gourmand
	 * running ([gourmand]) and the [vein] it chose (empty while none is chosen: no targets).
	 */
	fun resolve(settings: Settings, island: IslandType?, glacite: Boolean, gourmand: Boolean, vein: Set<String>): Plan {
		if (gourmand && island == IslandType.DWARVEN_MINES) {
			return Plan(Kind.GOURMAND, mode(settings.gourmandFastest), GOURMAND_FAMILIES, fallbackFamilies = GOURMAND_FALLBACK, useAbility = true)
		}
		if (settings.mineshaftHunting && glacite) {
			return Plan(
				Kind.MINESHAFT, AutoMinerTargeting.Mode.MINESHAFT, AutoMinerTargets.TUNNEL_FAMILIES,
				wishedShaft = settings.wishedShaft, useAbility = false,
			)
		}
		return Plan(Kind.VEIN, mode(settings.fastest), AutoMinerTargets.usable(vein, island, glacite), useAbility = settings.useAbility)
	}

	/**
	 * The Commission Macro's plan: the ore of the chosen commission ([family], null while none is chosen: no targets)
	 * where it is an ore ([AutoMinerTargets.usable]), Fastest within it, the pickaxe ability when [useAbility].
	 */
	fun commission(family: String?, island: IslandType?, glacite: Boolean, useAbility: Boolean): Plan =
		fastest(Kind.COMMISSIONS, setOfNotNull(family), island, glacite, useAbility)

	/** The Route Miner's plan: the ore of the spot it stands at ([families], empty on the way), mined like a commission's. */
	fun route(families: Set<String>, island: IslandType?, glacite: Boolean, useAbility: Boolean): Plan =
		fastest(Kind.ROUTE, families, island, glacite, useAbility)

	private fun fastest(kind: Kind, families: Set<String>, island: IslandType?, glacite: Boolean, useAbility: Boolean) =
		Plan(kind, AutoMinerTargeting.Mode.FASTEST, AutoMinerTargets.usable(families, island, glacite), useAbility = useAbility)

	private fun mode(fastest: Boolean) = if (fastest) AutoMinerTargeting.Mode.FASTEST else AutoMinerTargeting.Mode.BEST

	val GOURMAND_FAMILIES = setOf("mithril")
	val GOURMAND_FALLBACK = setOf("titanium")
}
