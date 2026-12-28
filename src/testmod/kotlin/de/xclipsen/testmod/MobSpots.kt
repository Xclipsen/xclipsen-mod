package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

/**
 * Where the mobs of [MobSimulation] are at home, one per spot. In the Hub that is the Graveyard's crypts, where the real ones live.
 * The Stillgore Château is missing in the Rift's map (docs/testing.md), so its vampires stand on roomy ground around the Village Plaza,
 * and the Shys of the Wyld Woods with them, so that a run meets every kind.
 */
internal object MobSpots {
	private val SPOTS = mapOf(
		MobKind.CRYPT_GHOUL to cells(
			"-104,39,-86 -96,39,-90 -96,39,-82 -103,40,-95 -100,39,-75 -88,43,-86 -133,42,-138 -125,42,-142 -127,42,-132 -119,42,-136 -106,47,-129 " +
				"-134,49,-113 -113,47,-103 -97,49,-115 -83,47,-105 -67,51,-122 -59,53,-128",
		),
		MobKind.GOLDEN_GHOUL to cells("-99,39,-86 -128,42,-138"),
		MobKind.THRALL to cells("-80,70,-51 -61,69,-46 -52,68,-75 -37,68,-68 -20,70,-67 -13,70,-86 9,70,-83 -31,70,-84 -61,70,-109"),
		MobKind.FLEDGLING to cells("-46,68,-50 -12,70,-53 8,70,-65 -26,70,-97 -64,70,-86 -32,70,-109 -2,70,-43"),
		MobKind.SPLATTER to cells("-67,69,-69 -31,69,-50 -54,70,-96 -1,70,-94 -48,70,-107 -20,70,-42 12,70,-97"),
		MobKind.SHY to cells("-82,70,-67 -79,70,-104 -21,68,-122 -5,68,-122 11,70,-42"),
	)

	fun of(kind: MobKind): List<BlockPos> = SPOTS.getValue(kind)

	/** Where a run on [island] starts: the way down to the crypts, or the middle of the village. */
	fun start(island: String): Vec3 = if (island == "hub") Vec3(-162.5, 63.0, -109.5) else Vec3(-37.5, 69.0, -51.5)

	private fun cells(text: String): List<BlockPos> = text.split(' ').map { cell ->
		val (x, y, z) = cell.split(',').map(String::toInt)
		BlockPos(x, y, z)
	}
}
