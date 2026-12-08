package de.xclipsen.ircbridge.automation.travel.bench

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.TravelRays
import de.xclipsen.ircbridge.hideonleaf.HideonleafNoGoZones
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The benchmark's travel cases, the same for every planner and run: the trips the bot makes between Hideonleafs. A
 * case starts at a fight position 4.5–6 blocks from one spawn point (the camera on that shulker, as after a fight) or
 * at the Galatea warp landing, and ends with the etherwarp onto another spawn point's ground block; a few are scouting
 * legs (reach a column within 8 blocks). Mana, the other shulkers of the "lobby" and the order are drawn from a fixed
 * seed.
 */
internal class BenchCase(
	val index: Int,
	val kind: String,
	val startX: Double,
	val startY: Double,
	val startZ: Double,
	val startCell: Long,
	val goal: TravelGoal,
	/** Ground block of the target shulker (ETHER_ONTO goals); the planner's blocked set holds its cell. */
	val goalGround: Long,
	val blocked: LongOpenHashSet,
	val mana: Int,
	val cameraYaw: Float,
	val cameraPitch: Float,
) {
	val distance: Double
		get() {
			val dx = goal.x + 0.5 - startX
			val dz = goal.z + 0.5 - startZ
			return sqrt(dx * dx + dz * dz)
		}
}

internal object BenchCorpus {
	private const val SEED = 2_026_120_6L
	private const val MIN_DISTANCE = 10.0
	private const val MAX_DISTANCE = 80.0
	private const val FIGHT_MIN = 4.5
	private const val FIGHT_MAX = 6.0
	private const val SCOUT_RADIUS = 8.0
	private val MANA_LEVELS = intArrayOf(1362, 900, 450, 180)

	fun build(cells: WarpCells, spawns: LongArray, landing: DoubleArray, limit: Int): List<BenchCase> {
		val random = java.util.Random(SEED)
		val fights = LongArray(spawns.size) { fightCell(cells, spawns[it], random) }
		val raw = ArrayList<Triple<String, Int, Int>>()
		for (from in spawns.indices) {
			if (fights[from] == EtherwarpRays.NONE) continue
			for (to in spawns.indices) {
				if (to == from) continue
				val distance = horizontal(spawns[from], spawns[to])
				if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) continue
				raw += Triple("hop", from, to)
			}
		}
		for (to in spawns.indices) {
			val dx = BlockPos.getX(spawns[to]) + 0.5 - landing[0]
			val dz = BlockPos.getZ(spawns[to]) + 0.5 - landing[2]
			if (sqrt(dx * dx + dz * dz) <= MAX_DISTANCE * 1.5) raw += Triple("landing", -1, to)
		}
		java.util.Collections.shuffle(raw, random)
		val cases = ArrayList<BenchCase>()
		for ((kind, from, to) in raw) {
			if (cases.size >= limit) break
			val index = cases.size
			val ground = spawns[to]
			val shulker = BlockPos.offset(ground, 0, 1, 0)
			val startCell: Long
			val startX: Double
			val startY: Double
			val startZ: Double
			val cameraYaw: Float
			val cameraPitch: Float
			if (from >= 0) {
				startCell = fights[from]
				startX = BlockPos.getX(startCell) + 0.5
				startY = TravelRays.feetY(cells, startCell)
				startZ = BlockPos.getZ(startCell) + 0.5
				// After a fight the camera is on the shulker just caught.
				val previous = spawns[from]
				val rotation = EtherwarpRays.rotationTo(
					startX, startY + EtherwarpRays.STAND_EYE_HEIGHT, startZ,
					BlockPos.getX(previous) + 0.5, BlockPos.getY(previous) + 1.5, BlockPos.getZ(previous) + 0.5,
				)
				cameraYaw = rotation[0]
				cameraPitch = rotation[1]
			} else {
				startCell = TravelRays.feetCell(cells, landing[0], landing[1], landing[2])
				startX = landing[0]
				startY = landing[1]
				startZ = landing[2]
				cameraYaw = (random.nextFloat() * 360.0f) - 180.0f
				cameraPitch = 0.0f
			}
			val blocked = LongOpenHashSet()
			blocked.add(shulker)
			// Three to five other Hideonleafs of the same lobby.
			repeat(3 + random.nextInt(3)) {
				val other = spawns[random.nextInt(spawns.size)]
				if (other != spawns.getOrNull(from)) blocked.add(BlockPos.offset(other, 0, 1, 0))
			}
			val scout = kind == "hop" && index % 8 == 7
			val goal = if (scout) {
				TravelGoal(TravelGoal.Kind.NEAR_COLUMN, BlockPos.getX(ground), BlockPos.getY(ground) + 1, BlockPos.getZ(ground), SCOUT_RADIUS)
			} else {
				TravelGoal(TravelGoal.Kind.ETHER_ONTO, BlockPos.getX(ground), BlockPos.getY(ground), BlockPos.getZ(ground), 0.0)
			}
			cases += BenchCase(
				index, if (scout) "scout" else kind, startX, startY, startZ, startCell, goal, ground, blocked,
				MANA_LEVELS[index % MANA_LEVELS.size], cameraYaw, cameraPitch,
			)
		}
		return cases
	}

	/** A dry standable cell 4.5–6 blocks from the shulker on [ground], within two blocks of its height; NONE if none. */
	private fun fightCell(cells: WarpCells, ground: Long, random: java.util.Random): Long {
		val cx = BlockPos.getX(ground) + 0.5
		val cy = BlockPos.getY(ground) + 1
		val cz = BlockPos.getZ(ground) + 0.5
		val phase = random.nextDouble() * Math.PI * 2.0
		for (step in 0 until 48) {
			val angle = phase + step * Math.PI * 2.0 / 48.0
			for (radius in doubleArrayOf(5.0, 4.5, 5.5, 6.0)) {
				val x = kotlin.math.floor(cx + cos(angle) * radius).toInt()
				val z = kotlin.math.floor(cz + sin(angle) * radius).toInt()
				val dx = x + 0.5 - cx
				val dz = z + 0.5 - cz
				val distance = sqrt(dx * dx + dz * dz)
				if (distance < FIGHT_MIN || distance > FIGHT_MAX) continue
				for (dy in intArrayOf(0, -1, 1, -2, 2)) {
					val y = cy + dy
					if (TravelRays.isStandable(cells, x, y, z, HideonleafNoGoZones) && TravelRays.isDry(cells, x, y, z)) return BlockPos.asLong(x, y, z)
				}
			}
		}
		return EtherwarpRays.NONE
	}

	private fun horizontal(a: Long, b: Long): Double {
		val dx = (BlockPos.getX(a) - BlockPos.getX(b)).toDouble()
		val dz = (BlockPos.getZ(a) - BlockPos.getZ(b)).toDouble()
		return sqrt(dx * dx + dz * dz)
	}

	@Suppress("unused")
	private fun yawTo(dx: Double, dz: Double): Float = Math.toDegrees(atan2(-dx, dz)).toFloat()
}
