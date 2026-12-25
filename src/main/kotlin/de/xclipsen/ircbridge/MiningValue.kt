package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.NearBestChoice
import kotlin.math.max
import kotlin.math.min

/**
 * What a break is worth to one goal of the mining target search ([MiningScene]): the Next Block Advisor's powder and
 * commission goal ([NextBlockValue]), or one of the Auto Miner's modes ([AutoMinerScoring]). Pure, so goals are tested
 * without a world.
 */
internal interface MiningValueModel {
	/**
	 * Worth of one block of [family] whose own drop is [powder] Mithril Powder ([HypixelOres.value]: 1, 2 or 5 by Mithril
	 * tier, the drops of Umber and Tungsten, 1 for anything else); [direct] when the player mines it, false when Mining Spread or Pickobulus takes it.
	 */
	fun blockValue(family: String, powder: Double, direct: Boolean): Double

	/** Worth on top of the blocks for a break of [family] expected to take [blocks] blocks (commissions, Titanium). */
	fun extraValue(family: String, blocks: Double): Double = 0.0

	/** Score of a break worth [value] that takes [ticks] ticks; must never grow with the ticks, the search prunes on it. */
	fun score(value: Double, ticks: Double): Double

	/** Score units a varied pick measures its gaps in ([NearBestChoice]); by default the best score itself. */
	fun variationScale(bestScore: Double): Double = NearBestChoice.relativeScale(bestScore)
}

/**
 * The Next Block Advisor's goal, also the Auto Miner's BEST mode: finishing Mithril/Titanium commissions as fast as
 * possible while one counts here, else Mithril Powder. A break scores its gain, value − R · time, R being what a tick is
 * worth elsewhere (the same goal's average rate while mining), which maximises the goal over a session better than
 * value per tick.
 *
 * With a commission ([commissionShares] not empty) a block is worth the share of a commission it completes (100 per
 * commission: 0.4 per block of a 250-block one, 10 per Titanium of a 10-one, each capped at the blocks it still needs)
 * and powder only breaks ties; without one the powder (Mithril per tier, Titanium only through the "Titanium drops +N
 * Mithril Powder" armor bonus, [titaniumPowder]). Mithril also gets the chance to turn into Titanium while Titanium is
 * worth anything, in the Dwarven Mines ([titaniumTicks] not null).
 *
 * [minedOre] is the ore the player mined last when it is not Mithril; R then comes from an average break of it.
 */
internal class NextBlockValue(
	/** Per ore family, each counting commission's units per block ([COMMISSION_UNITS] / required) and blocks still needed. */
	private val commissionShares: Map<String, List<Pair<Double, Int>>>,
	val titaniumPowder: Double,
	minedOre: MinedOre?,
	/** Mining ticks of a Titanium block where Mithril turns into Titanium (the Dwarven Mines); null elsewhere. */
	titaniumTicks: Int?,
) : MiningValueModel {
	/** An ore other than Mithril the player is mining: its family, block powder, expected extra blocks and mining ticks. */
	class MinedOre(val family: String, val powder: Double, val extraBlocks: Double, val ticks: Int)

	val commissionMode: Boolean = commissionShares.isNotEmpty()
	private val powderWeight = if (commissionMode) POWDER_TIE_BREAK else 1.0

	/** What one Titanium block is worth: its armor powder plus its commission share. */
	private val titaniumBlockValue = powderWeight * titaniumPowder + commissionPerBlock(TITANIUM)

	/**
	 * What a tick is worth elsewhere. Mithril: the measured powder rate (0.30 per tick, 0.16 blocks per tick) with the
	 * commission share those blocks complete, plus the Titanium a Mithril break turns up while it is worth something.
	 * Other ores: an average break of the ore mined last (its blocks with the expected spread over its mining ticks plus
	 * the usual aiming and walking time).
	 */
	val runningRate: Double = minedOre?.let {
		(1.0 + it.extraBlocks) * (powderWeight * it.powder + commissionPerBlock(it.family)) / (it.ticks + NON_MINING_TICKS)
	} ?: (powderWeight * BASE_RATE + BASE_RATE / AVERAGE_MITHRIL_POWDER * commissionPerBlock(MITHRIL) +
		TITANIUM_PER_BREAK * titaniumBlockValue / AVERAGE_BREAK_TICKS)

	/**
	 * Mithril in the Dwarven Mines can turn into Titanium; while Titanium is worth something, every Mithril block mined is
	 * worth that chance times what the Titanium gives once its own break time is paid.
	 */
	private val titaniumSpawnValue = if (titaniumBlockValue > 0.0 && titaniumTicks != null) {
		TITANIUM_PER_BREAK / MITHRIL_BLOCKS_PER_BREAK * max(0.0, titaniumBlockValue - runningRate * (titaniumTicks + NON_MINING_TICKS))
	} else 0.0

	/** The block's powder (Titanium drops none of its own, armor can add some); a commission counts on top. */
	override fun blockValue(family: String, powder: Double, direct: Boolean): Double =
		powderWeight * if (family == TITANIUM) titaniumPowder else powder

	/** The spread only takes the mined ore family, so every expected block counts for the same commissions. */
	override fun extraValue(family: String, blocks: Double): Double =
		commissionValue(family, blocks) + if (family == MITHRIL) titaniumSpawnValue * blocks else 0.0

	override fun score(value: Double, ticks: Double): Double = value - runningRate * ticks

	/** Gains sit near 0, so a varied pick measures its gaps in what an average break is worth. */
	override fun variationScale(bestScore: Double): Double = runningRate * AVERAGE_BREAK_TICKS

	/** Commission share of [blocks] expected blocks of [family], each commission capped at the blocks it still needs. */
	private fun commissionValue(family: String, blocks: Double): Double =
		commissionShares[family]?.sumOf { (perBlock, left) -> perBlock * min(blocks, left.toDouble()) } ?: 0.0

	/** Share per block of every commission on [family], uncapped; for the running rate. */
	private fun commissionPerBlock(family: String): Double = commissionShares[family]?.sumOf { it.first } ?: 0.0

	companion object {
		const val MITHRIL = "mithril"
		const val TITANIUM = "titanium"
		/** A whole commission in commission mode; a block is worth its share of it. */
		const val COMMISSION_UNITS = 100.0
		/** Powder per unit of commission progress in commission mode: enough to break ties, never to beat a counted block. */
		private const val POWDER_TIE_BREAK = 0.01
		/** Mithril Powder per tick while mining without commissions (0.29–0.34 measured, short walks included). */
		private const val BASE_RATE = 0.30
		/** Mithril Powder of an average mined Mithril block (6.6 per break over 3.5 blocks), to turn the rate into blocks. */
		private const val AVERAGE_MITHRIL_POWDER = 1.9
		/** Titanium a Mithril break turns up (0.15–0.25 measured) and the ticks of an average break, for the rate. */
		private const val TITANIUM_PER_BREAK = 0.15
		const val AVERAGE_BREAK_TICKS = 20.0
		/** Blocks of an average Mithril break, the mined one plus its spread. */
		private const val MITHRIL_BLOCKS_PER_BREAK = 3.5
		/** Ticks of a break apart from mining (aiming, walking, the overhead): an average Mithril break takes about 20. */
		private const val NON_MINING_TICKS = 12.0
	}
}
