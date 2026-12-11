package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

/**
 * Named places of the Hub test world, shared by the mob simulation (server) and the AutoTest scenarios (client).
 *
 * Coordinates are feet cells (the block below is the floor), picked on 2026-12-08 from the merged Bobby region files
 * (`data/hub-region`) with a walk flood fill from the `/hub` landing: every point is standable (solid floor, two free
 * blocks, no fluid) and reachable on foot from the landing (steps up of one block, drops of up to three). Surface
 * points also have open sky and a free 3x3 floor; crypt points a roof. The server checks them again at runtime
 * ([TestWorld.isStandable]) and logs any that the terrain does not match.
 */
object HubMap {
	class Point(val name: String, val x: Int, val y: Int, val z: Int, val note: String) {
		val cell: BlockPos get() = BlockPos(x, y, z)
		val feet: Vec3 get() = Vec3(x + 0.5, y.toDouble(), z + 0.5)

		override fun toString(): String = "$name ($x, $y, $z)"
	}

	// ── Graveyard crypts (one tunnel system, x -158..-44, y 39..60, z -149..-74, under the surface at about y 70) ──

	/** Golden Ghoul spawn spots, as in SkyHanni's area mini boss data (`AreaMiniBossFeatures.GOLDEN_GHOUL`). */
	val GOLDEN_GHOUL_A = Point("golden-ghoul-a", -99, 39, -86, "east chamber, dirt floor at y 38, 40 cells across")
	val GOLDEN_GHOUL_B = Point("golden-ghoul-b", -128, 42, -138, "west chamber, chiseled stone brick floor at y 41")

	val GOLDEN_GHOUL_SPOTS = listOf(GOLDEN_GHOUL_A, GOLDEN_GHOUL_B)

	/**
	 * Crypt Ghoul spots, all inside the farm template [CRYPT_BOXES] and spread over both chambers and the tunnels.
	 * Chambers: standable cells with a free 3x3 floor (no slab, stair or leaf floor), three free blocks above and a roof,
	 * taken greedily nearest to a Golden Ghoul spot first, at least 8 blocks apart and 5 from the Golden Ghoul spots.
	 * Tunnels: all four neighbours walkable, three free blocks above, at least 10 blocks from every other spot.
	 */
	val CRYPT_GHOUL_SPOTS = listOf(
		Point("crypt-a1", -104, 39, -86, "east chamber, west of the Golden Ghoul spot"),
		Point("crypt-a2", -96, 39, -90, "east chamber, south-east of the Golden Ghoul spot"),
		Point("crypt-a3", -96, 39, -82, "east chamber, north-east of the Golden Ghoul spot"),
		Point("crypt-a4", -103, 40, -95, "east chamber, cobblestone step to its south-west"),
		Point("crypt-a5", -100, 39, -75, "east chamber, its northern end"),
		Point("crypt-a6", -88, 43, -86, "east chamber, raised cobblestone ledge in the east"),
		Point("crypt-b1", -133, 42, -138, "west chamber, west of the Golden Ghoul spot"),
		Point("crypt-b2", -125, 42, -142, "west chamber, south-east of the Golden Ghoul spot"),
		Point("crypt-b3", -127, 42, -132, "west chamber, north of the Golden Ghoul spot"),
		Point("crypt-b4", -119, 42, -136, "west chamber, its eastern part"),
		Point("crypt-t1", -106, 47, -129, "tunnel climbing from the west chamber toward the east one"),
		Point("crypt-t2", -134, 49, -113, "tunnel north of the west chamber toward the entrance"),
		Point("crypt-t3", -113, 47, -103, "tunnel south-west of the east chamber"),
		Point("crypt-t4", -97, 49, -115, "tunnel south of the east chamber"),
		Point("crypt-t5", -83, 47, -105, "tunnel south-east of the east chamber"),
		Point("crypt-t6", -67, 51, -122, "eastern tunnels"),
		Point("crypt-t7", -59, 53, -128, "far eastern tunnels"),
	)

	/** One box of a farm spot: block corners, inclusive. */
	class Box(val name: String, x1: Int, y1: Int, z1: Int, x2: Int, y2: Int, z2: Int) {
		val minX = minOf(x1, x2)
		val minY = minOf(y1, y2)
		val minZ = minOf(z1, z2)
		val maxX = maxOf(x1, x2)
		val maxY = maxOf(y1, y2)
		val maxZ = maxOf(z1, z2)

		fun contains(pos: BlockPos): Boolean = pos.x in minX..maxX && pos.y in minY..maxY && pos.z in minZ..maxZ

		override fun toString(): String = "$name ($minX, $minY, $minZ)..($maxX, $maxY, $maxZ)"
	}

	/**
	 * The farm test template "Hub Crypt" of `docs/spot-farming.md`: the crypt's two lower chambers and the tunnels
	 * between them. Every ghoul spawns inside; one that strays out walks back ([MobSimulation]).
	 */
	val CRYPT_BOXES = listOf(
		Box("crypt-east", -120, 39, -100, -78, 48, -74),
		Box("crypt-west", -138, 42, -149, -107, 48, -119),
		Box("crypt-tunnels", -138, 47, -135, -50, 56, -86),
	)

	fun inCryptTemplate(pos: BlockPos): Boolean = CRYPT_BOXES.any { it.contains(pos) }

	// ── Travel points ───────────────────────────────────────────────────

	/** The `/hub` landing (see [TestWorld.Kind.HUB]). */
	val SPAWN = Point("hub-spawn", -2, 69, -70, "the /hub landing on the village square")
	val VILLAGE = Point("village", -20, 71, -41, "deepslate path in the village north of the spawn")
	val WEST_HILLS = Point("west-hills", -282, 90, 68, "westernmost open floor, stone on the western hills")
	val EAST_DOCK = Point("east-dock", 161, 69, -67, "easternmost open floor, oak planks level with the spawn")
	val NORTH_EDGE = Point("north-edge", -26, 69, -205, "northernmost open floor, coarse dirt")
	val SOUTH_EDGE = Point("south-edge", 75, 70, 176, "open dirt floor near the southern edge")
	val MOUNTAIN_TOP = Point("mountain-top", -30, 177, 67, "snow block summit of the hub mountain, 108 blocks above the spawn")
	val GRAVEYARD = Point("graveyard", -148, 72, -103, "Graveyard surface above the crypts")
	val CRYPT_ENTRANCE = Point("crypt-entrance", -163, 63, -110, "inside the crypt tunnel, a few blocks below where it opens to the surface")

	/**
	 * The tunnel level west of `crypt-t1` (feet at y 52..54) and the floor below it (y 48..49): routes down from there
	 * chain drops of 2 and 3 blocks over ledges one block wide (y 50 and 51 at x -108), where a fast follow walk once
	 * flew over the ledge and fell 5 blocks. The ledge legs ([LEDGE_LEGS]) walk down there from several starts.
	 */
	val LEDGE_A = Point("ledge-a", -113, 53, -124, "tunnel level west of the ledges above crypt-t1")
	val LEDGE_B = Point("ledge-b", -114, 54, -126, "tunnel level west of the ledges, one block higher")
	val LEDGE_C = Point("ledge-c", -112, 53, -125, "tunnel level right behind the 3-block drop onto the y 50 ledge")
	val LEDGE_D = Point("ledge-d", -111, 52, -122, "tunnel level north of the ledges")
	val BELOW_E = Point("below-e", -103, 48, -125, "floor below the ledges")
	val BELOW_F = Point("below-f", -104, 49, -122, "floor below the ledges, north")

	val LEDGE_POINTS = listOf(LEDGE_A, LEDGE_B, LEDGE_C, LEDGE_D, BELOW_E, BELOW_F)

	val POINTS: List<Point> = listOf(SPAWN, VILLAGE, WEST_HILLS, EAST_DOCK, NORTH_EDGE, SOUTH_EDGE, MOUNTAIN_TOP, GRAVEYARD, CRYPT_ENTRANCE) +
		GOLDEN_GHOUL_SPOTS + CRYPT_GHOUL_SPOTS + LEDGE_POINTS

	fun point(name: String): Point? = POINTS.firstOrNull { it.name == name }

	/** One leg of the travel scenario; [radius] is the arrival radius around the target's feet. */
	class Leg(val from: Point, val to: Point, val radius: Double, val what: String) {
		val name: String get() = "${from.name} -> ${to.name}"
	}

	/**
	 * The travel scenario's legs, each run once with teleports and once walking only ([TravelScenario]); the player is
	 * put on the leg's start first. Into the crypt, through its tunnels and out again, then long surface legs.
	 */
	val LEGS = listOf(
		Leg(SPAWN, CRYPT_ENTRANCE, 1.5, "spawn to the crypt entrance (170 blocks west, 6 down)"),
		Leg(SPAWN, GOLDEN_GHOUL_A, 1.5, "spawn into the crypt's east chamber (100 blocks, 30 down; on foot via the entrance)"),
		Leg(GOLDEN_GHOUL_A, GOLDEN_GHOUL_B, 1.5, "east chamber to the west chamber through the tunnels (60 blocks)"),
		Leg(GOLDEN_GHOUL_B, GRAVEYARD, 2.0, "out of the crypt to the Graveyard surface (30 up)"),
		Leg(WEST_HILLS, EAST_DOCK, 2.0, "far west to far east across the island past the village (460 blocks)"),
		Leg(NORTH_EDGE, SOUTH_EDGE, 2.0, "north to south across the island through the village (390 blocks)"),
		Leg(SOUTH_EDGE, MOUNTAIN_TOP, 2.0, "up the hub mountain (150 blocks, 107 up)"),
	)

	private val CRYPT_T1 = CRYPT_GHOUL_SPOTS.first { it.name == "crypt-t1" }

	/**
	 * Short legs down the chained drops west of `crypt-t1` ([LEDGE_POINTS]), numbered after [LEGS] (8..13) and not part
	 * of a run of all legs: `XCLIPSEN_SIM_LEGS=8-13,8-13` walks each twice.
	 */
	val LEDGE_LEGS = listOf(
		Leg(LEDGE_A, CRYPT_T1, 1.5, "down the chained drops to crypt-t1"),
		Leg(LEDGE_B, BELOW_E, 1.5, "down the chained drops to the floor below"),
		Leg(LEDGE_C, CRYPT_T1, 1.5, "from right behind the drops to crypt-t1"),
		Leg(LEDGE_A, BELOW_E, 1.5, "down the chained drops to the floor below"),
		Leg(LEDGE_B, CRYPT_T1, 1.5, "down the chained drops to crypt-t1"),
		Leg(LEDGE_D, BELOW_E, 1.5, "from the north down to the floor below"),
	)

	/** Every leg by its number: [LEGS] first, then [LEDGE_LEGS]. */
	val NUMBERED_LEGS = LEGS + LEDGE_LEGS

	/** The Graveyard and its crypts, for the sidebar's location line. */
	fun inGraveyard(x: Double, z: Double): Boolean = x in -190.0..-60.0 && z in -165.0..-50.0
}
