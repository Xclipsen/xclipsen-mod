package de.xclipsen.testmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.minecraft.ChatFormatting
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.EnumMap
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Galatea tree chopping on the integrated server: the recorded Hypixel Fig and Mangrove trees (templates in
 * `xclipsen_testmod/trees/`), hit by left-click into sweep chains, felled at the completion fraction and regrown.
 *
 * Lifecycle per tree: STANDING → (completion) FELLED → (regrow delay) REGROWING → STANDING. Every block change uses
 * [SET_FLAGS], so vanilla never recomputes leaf distance or lets the `persistent=false` leaves decay and restored water
 * never flows. Each position remembers its state from before the tree was placed and gets exactly that back.
 * Per-tick work only touches active chains, leaf queues, fell and regrow cursors; there are no world scans.
 * Trees (type, foot, rotation and previous states) persist in [FILE_NAME] and are rebuilt STANDING on server start.
 * Everything runs on the server thread; all timers are in `server.tickCount`.
 */
object TreeSimulation {
	const val FILE_NAME = "xclipsen_testmod_trees.json"
	const val STAND_TAG = "xclipsen_tree_stand"
	const val DROP_TAG = "xclipsen_tree_drop"
	val ROTATIONS = listOf(0, 90, 180, 270)

	private const val FORMAT_VERSION = 1
	private const val TEMPLATE_DIR = "/xclipsen_testmod/trees/"

	/** Every Fig and Mangrove of the imported Bobby Galatea (type, foot, rotation), placed on a world's first start. */
	private const val GALATEA_TREES = "${TEMPLATE_DIR}galatea.json"

	/** How far a submerged Mangrove block looks sideways, past other tree blocks, for the water it stands in. */
	private const val WATER_SEARCH = 6

	/** Clients update, but no neighbour shape updates, drops or onPlace (no leaf distance, no fluid ticks). */
	private const val SET_FLAGS = Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE or Block.UPDATE_SUPPRESS_DROPS or Block.UPDATE_SKIP_ON_PLACE or
		Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS

	/** Destroy stage 10 is outside 0..9: the client clears the crack overlay of that breaker. */
	private const val STAGE_CLEAR = 10
	private const val LEAF_HIT_STAGE = 4
	private const val DESTRUCTION_RANGE = 64.0

	/**
	 * Measured chain choice on Hypixel (1589 chain steps, 11 sessions): the next block lies deeper along the wood from
	 * the foot 45%, at the same depth 42%, back toward the foot 13%. So a chain climbs the trunk and runs out into the
	 * branches instead of eating the trunk around the hit.
	 */
	private const val WEIGHT_DEEPER = 45
	private const val WEIGHT_SAME = 42
	private const val WEIGHT_SHALLOWER = 13

	/**
	 * Fig trunk: every wood block up to this dy, above it the wood standing on the trunk column (the x/z of the wood
	 * at dy 1..this). The Fig template is a slim trunk up to dy 17 with the branches spreading at dy 11..16.
	 */
	private const val FIG_TRUNK_TOP = 10
	private const val PENALTY_PITCH = 0.286f

	/** Mangrove leaves (and dripleaf stems) decay once no wood is left within this Chebyshev distance. */
	private const val LEAF_DECAY_RANGE = 4

	private const val STAND_HEIGHT = 3.81
	private const val STAND_OFFSET = 2.0
	private const val STAND_LINE_GAP = 0.34
	private const val STAND_REFRESH_INTERVAL = 20

	private const val GUST_COUNT = 50
	private const val POOF_COUNT = 15
	private const val POOF_DELAY = 30
	private const val XP_PITCH = 1.49f
	private const val HEART_FALL_VOLUME = 0.94f
	private const val DROP_LIFETIME = 60
	private const val GIFT_REWARDS = 4

	private val LOGGER = TestWorld.LOGGER
	private val GSON = GsonBuilder().create()

	enum class TreeType(val id: String, val label: String, val giftName: String, val leafDecay: Boolean, val wrongStyle: Boolean, val dropName: String) {
		FIG("fig", "FIG", "Fig", false, false, "Tender Wood"),
		MANGROVE("mangrove", "MANGROVE", "Mangrove", true, true, "Vinesap"),
		;

		companion object {
			fun byId(id: String): TreeType? = entries.firstOrNull { it.id == id }
		}
	}

	enum class Phase { STANDING, FELLED, REGROWING }

	/** A recorded tree relative to its stem foot (dy 0 = lowest wood layer); everything here is rotation independent. */
	private class Template(val palette: Array<BlockState>, woodPalette: BooleanArray, val dx: IntArray, val dy: IntArray, val dz: IntArray, val paletteIndex: IntArray) {
		val size = dx.size
		val wood = BooleanArray(size) { woodPalette[paletteIndex[it]] }
		val woodIndices: IntArray = (0 until size).filter { wood[it] }.toIntArray()
		val woodCount = woodIndices.size
		val nonWoodIndices: IntArray = (0 until size).filterNot { wood[it] }.toIntArray()
		// Not `apply { 0 until size }`: inside apply `size` is the (empty) map's size.
		private val index = HashMap<Long, Int>(size * 2).also { map -> for (i in 0 until size) map[BlockPos.asLong(dx[i], dy[i], dz[i])] = i }
		val axisDistance = DoubleArray(size) { sqrt((dx[it] * dx[it] + dz[it] * dz[it]).toDouble()) }

		/** Wood indices in the 26-neighbourhood of each wood block (empty for leaves). */
		val woodNeighbors: Array<IntArray> = Array(size) { i ->
			if (!wood[i]) return@Array IntArray(0)
			val result = ArrayList<Int>(8)
			for (ox in -1..1) for (oy in -1..1) for (oz in -1..1) {
				if (ox == 0 && oy == 0 && oz == 0) continue
				val j = indexOf(dx[i] + ox, dy[i] + oy, dz[i] + oz)
				if (j >= 0 && wood[j]) result += j
			}
			result.toIntArray()
		}

		/**
		 * Steps from the lowest wood layer through touching wood (26-neighbourhood) to each wood block; -1 for leaves.
		 * A piece of wood not connected to the bottom counts from its own lowest block.
		 */
		val woodDepth: IntArray = IntArray(size) { -1 }.also { depth ->
			val queue = ArrayDeque<Int>()
			for (seed in woodIndices.sortedBy { dy[it] }) {
				if (depth[seed] >= 0) continue
				val bottom = dy[seed]
				for (i in woodIndices) if (depth[i] < 0 && dy[i] == bottom) {
					depth[i] = 0
					queue.addLast(i)
				}
				while (queue.isNotEmpty()) {
					val current = queue.removeFirst()
					for (next in woodNeighbors[current]) if (depth[next] < 0) {
						depth[next] = depth[current] + 1
						queue.addLast(next)
					}
				}
			}
		}

		/** Wood whose x/z is that of wood at dy 1..[FIG_TRUNK_TOP], i.e. on the trunk column (used for Figs). */
		val trunkColumn: BooleanArray = run {
			val column = HashSet<Long>()
			for (i in woodIndices) if (dy[i] in 1..FIG_TRUNK_TOP) column += BlockPos.asLong(dx[i], 0, dz[i])
			BooleanArray(size) { wood[it] && BlockPos.asLong(dx[it], 0, dz[it]) in column }
		}

		/** Non-wood indices within [LEAF_DECAY_RANGE] of each wood block, and the initial wood count around each leaf. */
		val woodLeaves: Array<IntArray>
		val leafWoodCount = IntArray(size)

		init {
			val r = LEAF_DECAY_RANGE
			woodLeaves = Array(size) { i ->
				if (!wood[i]) return@Array IntArray(0)
				val result = ArrayList<Int>()
				for (ox in -r..r) for (oy in -r..r) for (oz in -r..r) {
					val j = indexOf(dx[i] + ox, dy[i] + oy, dz[i] + oz)
					if (j >= 0 && !wood[j]) result += j
				}
				result.toIntArray()
			}
			for (w in woodIndices) for (leaf in woodLeaves[w]) leafWoodCount[leaf]++
		}

		fun indexOf(x: Int, y: Int, z: Int): Int = index[BlockPos.asLong(x, y, z)] ?: -1
	}

	private class Chain(val playerId: UUID, var last: Int, var remaining: Int, var nextTick: Int, val penalised: Boolean)

	private class Timed(val index: Int, val dueTick: Int)

	private class Tree(val id: Int, val type: TreeType, val template: Template, val foot: BlockPos, val rotation: Int, val previous: Array<BlockState>) {
		val states: Array<BlockState> = Array(template.palette.size) { template.palette[it].rotate(rotationOf(rotation)) }
		val positions = LongArray(template.size) { i ->
			BlockPos.asLong(foot.x + rotX(template.dx[i], template.dz[i], rotation), foot.y + template.dy[i], foot.z + rotZ(template.dx[i], template.dz[i], rotation))
		}
		val present = BooleanArray(template.size)
		val minX = positions.minOf { BlockPos.getX(it) }
		val maxX = positions.maxOf { BlockPos.getX(it) }
		val minZ = positions.minOf { BlockPos.getZ(it) }
		val maxZ = positions.maxOf { BlockPos.getZ(it) }
		val random = Random(id * 31L + foot.asLong())
		var phase = Phase.STANDING
		var woodRemoved = 0
		var hitOnce = false
		val leafWoodCount = template.leafWoodCount.copyOf()
		val leafHitPending = BooleanArray(template.size)
		val chains = ArrayList<Chain>()
		val leafHits = ArrayDeque<Timed>()
		val leafDecays = ArrayDeque<Timed>()
		val contributors = LinkedHashMap<UUID, Int>()
		var anchor: Vec3? = null
		var hitterName = ""
		var upperStand: UUID? = null
		var lowerStand: UUID? = null
		var completedTick = 0
		var fellOrder = IntArray(0)
		var fellCursor = 0
		var poofDone = true
		val drops = ArrayList<UUID>()
		var dropsDiscardTick = 0
		var regrowOrder = IntArray(0)
		var regrowCursor = 0
		var regrowTrunkCount = 0
		var nextRegrowTick = 0

		fun state(i: Int): BlockState = states[template.paletteIndex[i]]

		fun pos(i: Int): BlockPos = BlockPos.of(positions[i])

		/** Template index of a world position of this tree, or -1. */
		fun indexOf(pos: BlockPos): Int {
			val inverse = (360 - rotation) % 360
			val rx = pos.x - foot.x
			val rz = pos.z - foot.z
			return template.indexOf(rotX(rx, rz, inverse), pos.y - foot.y, rotZ(rx, rz, inverse))
		}

		fun required(): Int = ceil(SimSettings.TREE_COMPLETION_FRACTION.value * template.woodCount).toInt().coerceIn(1, max(1, template.woodCount))

		fun percent(): Int = minOf(99, floor(100.0 * woodRemoved / required()).toInt())

		/** Resets every per-life counter; the blocks themselves are placed by the caller. */
		fun resetStanding() {
			phase = Phase.STANDING
			woodRemoved = 0
			hitOnce = false
			template.leafWoodCount.copyInto(leafWoodCount)
			leafHitPending.fill(false)
			chains.clear()
			leafHits.clear()
			leafDecays.clear()
			contributors.clear()
			anchor = null
			hitterName = ""
			fellOrder = IntArray(0)
			fellCursor = 0
			poofDone = true
			regrowOrder = IntArray(0)
			regrowCursor = 0
		}
	}

	private val templates = EnumMap<TreeType, Template>(TreeType::class.java)
	private val trees = LinkedHashMap<Int, Tree>()
	private val owners = HashMap<Long, Tree>()

	/** Saved trees that could not be rebuilt this start; written back unchanged so their previous states survive. */
	private val unbuilt = ArrayList<JsonObject>()
	private var nextId = 1
	private var file: Path? = null
	private var nextWoodBreakerId = 1_000_000_000
	private var nextLeafBreakerId = -1_000_000_000

	/** UUIDs of tagged stands/drops this session spawned; anything else tagged that loads is a leftover. */
	private val knownEntities = HashSet<UUID>()
	private val staleEntities = ArrayList<UUID>()

	private fun rotX(dx: Int, dz: Int, rotation: Int): Int = when (rotation) {
		90 -> -dz
		180 -> -dx
		270 -> dz
		else -> dx
	}

	private fun rotZ(dx: Int, dz: Int, rotation: Int): Int = when (rotation) {
		90 -> dx
		180 -> -dz
		270 -> -dx
		else -> dz
	}

	/** Same direction as [rotX]/[rotZ]: CLOCKWISE_90 maps (x, z) to (-z, x). */
	private fun rotationOf(degrees: Int): Rotation = when (degrees) {
		90 -> Rotation.CLOCKWISE_90
		180 -> Rotation.CLOCKWISE_180
		270 -> Rotation.COUNTERCLOCKWISE_90
		else -> Rotation.NONE
	}

	// ── Templates ───────────────────────────────────────────────────────

	private fun template(type: TreeType): Template? {
		templates[type]?.let { return it }
		val path = "$TEMPLATE_DIR${type.id}.json"
		return try {
			val stream = TreeSimulation::class.java.getResourceAsStream(path) ?: error("resource $path missing")
			val root = stream.reader(Charsets.UTF_8).use { JsonParser.parseReader(it) }.asJsonObject
			val names = root.getAsJsonArray("palette").map { it.asString }
			val palette = Array(names.size) { parseState(names[it]) ?: error("unknown block state ${names[it]}") }
			val woodPalette = BooleanArray(names.size) {
				val id = names[it].substringBefore('[')
				id.endsWith("_wood") || id.endsWith("_log")
			}
			val blocks = root.getAsJsonArray("blocks")
			val dx = IntArray(blocks.size())
			val dy = IntArray(blocks.size())
			val dz = IntArray(blocks.size())
			val paletteIndex = IntArray(blocks.size())
			blocks.forEachIndexed { i, element ->
				val entry = element.asJsonArray
				dx[i] = entry[0].asInt
				dy[i] = entry[1].asInt
				dz[i] = entry[2].asInt
				paletteIndex[i] = entry[3].asInt.also { require(it in palette.indices) { "palette index $it out of range" } }
			}
			Template(palette, woodPalette, dx, dy, dz, paletteIndex).also {
				templates[type] = it
				LOGGER.info("[TreeSim] Loaded {} template: {} blocks, {} wood", type.giftName, it.size, it.woodCount)
			}
		} catch (exception: Exception) {
			LOGGER.error("[TreeSim] Could not load tree template {}", path, exception)
			null
		}
	}

	private fun parseState(text: String): BlockState? =
		runCatching { BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, false).blockState() }.getOrNull()

	// ── Lifecycle ───────────────────────────────────────────────────────

	fun onServerStarted(server: MinecraftServer) {
		if (!TestWorld.active) return
		val path = TestWorld.worldRoot(server).resolve(FILE_NAME)
		file = path
		val level = server.overworld()
		if (!Files.isRegularFile(path)) {
			seedGalateaTrees(level)
			return
		}
		try {
			val root = JsonParser.parseString(Files.readString(path)).asJsonObject
			nextId = max(1, root.get("nextId")?.asInt ?: 1)
			for (element in root.getAsJsonArray("trees") ?: JsonArray()) {
				val json = element.asJsonObject
				val id = json.get("id").asInt
				val type = TreeType.byId(json.get("type").asString)
				val rotation = json.get("rotation")?.asInt ?: 0
				val footJson = json.getAsJsonArray("foot")
				if (type == null || rotation !in ROTATIONS || id < 1 || id in trees) {
					LOGGER.warn("[TreeSim] Skipping invalid tree entry {} in {}", json, path)
					continue
				}
				nextId = max(nextId, id + 1)
				val template = template(type)
				if (template == null) {
					unbuilt += json
					continue
				}
				val foot = BlockPos(footJson[0].asInt, footJson[1].asInt, footJson[2].asInt)
				val previous = decodePrevious(json, template.size)
				val tree = build(level, id, type, template, foot, rotation, previous)
				if (tree == null) {
					unbuilt += json
					continue
				}
				LOGGER.info("[TreeSim] Rebuilt {} tree #{} at {} (rotation {})", type.giftName, tree.id, foot.toShortString(), rotation)
			}
		} catch (exception: Exception) {
			LOGGER.warn("[TreeSim] Could not read {}; no trees restored", path, exception)
		}
	}

	fun onServerStopped() {
		trees.clear()
		owners.clear()
		unbuilt.clear()
		nextId = 1
		file = null
		knownEntities.clear()
		staleEntities.clear()
	}

	/** Leftover stands and drops from earlier sessions are discarded on the next tick. */
	fun onEntityLoad(entity: Entity) {
		if (!TestWorld.active || entity.uuid in knownEntities) return
		val tags = entity.entityTags()
		if (STAND_TAG in tags || DROP_TAG in tags) staleEntities.add(entity.uuid)
	}

	fun tick(server: MinecraftServer) {
		if (!TestWorld.active) return
		val level = server.overworld()
		if (staleEntities.isNotEmpty()) {
			staleEntities.forEach { level.getEntity(it)?.discard() }
			staleEntities.clear()
		}
		if (trees.isEmpty()) return
		val now = server.tickCount
		for (tree in trees.values) {
			// A tree whose chunks are not loaded waits; stepping it would load chunks synchronously on the server thread.
			if (!level.hasChunksAt(tree.minX, tree.minZ, tree.maxX, tree.maxZ)) continue
			when (tree.phase) {
				Phase.STANDING -> tickStanding(level, tree, now)
				Phase.FELLED -> tickFelled(level, tree, now)
				Phase.REGROWING -> tickRegrow(tree, level, now)
			}
		}
	}

	// ── Hits ────────────────────────────────────────────────────────────

	/** True if [pos] belongs to a simulated tree (creative players must not break it with vanilla updates). */
	fun ownsBlock(pos: BlockPos): Boolean = pos.asLong() in owners

	/** Fabric `AttackBlockCallback` (START_DESTROY_BLOCK) on a survival/adventure player; PASS for non-tree blocks. */
	fun onAttackBlock(player: ServerPlayer, pos: BlockPos): InteractionResult {
		val tree = owners[pos.asLong()] ?: return InteractionResult.PASS
		val level = player.level()
		if (level !== level.server.overworld()) return InteractionResult.PASS
		if (tree.phase != Phase.STANDING) {
			LOGGER.info("[TreeSim] {} hit {} #{} at {} while {}", player.plainTextName, tree.type.giftName, tree.id, pos.toShortString(), tree.phase)
			player.sendSystemMessage(Component.literal("§cYou cannot damage a tree while it is regenerating!"))
			return InteractionResult.FAIL
		}
		val index = tree.indexOf(pos)
		// Already removed by a chain or a leaf timer: nothing happens, vanilla resends the current state.
		if (index < 0 || !tree.present[index]) {
			LOGGER.info(
				"[TreeSim] {} hit {} #{} at {} ignored: index {} present {} world {}",
				player.plainTextName, tree.type.giftName, tree.id, pos.toShortString(), index, index >= 0 && tree.present[index],
				BlockStateParser.serialize(level.getBlockState(pos)),
			)
			return InteractionResult.FAIL
		}
		val now = level.server.tickCount
		if (tree.template.wood[index]) hitWood(level, tree, index, player, now) else hitLeaf(level, tree, index, now)
		// FAIL makes vanilla resend the block, which is already the previous state (air/water) for a wood hit.
		return InteractionResult.FAIL
	}

	private fun hitWood(level: ServerLevel, tree: Tree, index: Int, player: ServerPlayer, now: Int) {
		val first = !tree.hitOnce
		tree.hitOnce = true
		val sweep = SimSettings.TREE_SWEEP.value * if (first) SimSettings.TREE_FIRST_HIT_BONUS.value else 1.0
		val logs = SimSettings.TREE_LOGS_PER_HIT.value
		val penalised = isWrongStyle(tree, index)
		val gained = if (penalised) logs / 2 else logs
		val pos = tree.pos(index)
		removeWood(level, tree, index, player.uuid, null, now)
		sendDestruction(level, pos, nextWoodBreakerId++, STAGE_CLEAR)
		val sweepText = String.format(Locale.ROOT, "%.2f", sweep)
		val message = if (penalised) {
			"§2Sweep: §r§2$sweepText§7, §e${fmt1(logs)} logs §7(§r§c-50%§7) §7-> §a${fmt1(gained)} logs   §6Pro tip: §r§cCut the branches first!!"
		} else {
			"§2Sweep: §r§2$sweepText §7-> §a${fmt1(logs)} logs"
		}
		player.sendSystemMessage(Component.literal(message))
		if (first) spawnStands(level, tree, player)
		val extra = floor(gained).toInt() - 1
		if (extra > 0) tree.chains += Chain(player.uuid, index, extra, now + SimSettings.TREE_CHAIN_INTERVAL.value, penalised)
		LOGGER.info(
			"[TreeSim] {} hit {} #{} at {} ({} logs{}); {}/{} wood",
			player.plainTextName, tree.type.giftName, tree.id, pos.toShortString(), fmt1(gained), if (penalised) ", wrong style" else "",
			tree.woodRemoved, tree.required(),
		)
		checkCompletion(level, tree, now)
	}

	/**
	 * Assumption (not measured beyond the chat line): a Mangrove trunk hit (dy below [SimSettings.TREE_BRANCH_TIER])
	 * while branch wood remains is the "wrong style" and halves the logs. Off with `treeWrongStyle false`.
	 */
	/**
	 * Trunk or branch: a sweep chain stays in the part it started in. Measured on Hypixel: of 1339 Fig and 187
	 * Mangrove chain steps only 3% (Fig) and 2% (Mangrove) crossed between trunk and branches, which is the noise of
	 * telling parallel chains apart; a chain up the Fig trunk stops at its top although branches hang there.
	 * Mangrove: below [SimSettings.TREE_BRANCH_TIER] (prop roots and trunk) is trunk, like its wrong-style rule.
	 */
	private fun isTrunk(tree: Tree, index: Int): Boolean {
		val template = tree.template
		return when (tree.type) {
			TreeType.MANGROVE -> template.dy[index] < SimSettings.TREE_BRANCH_TIER.value
			TreeType.FIG -> template.dy[index] <= FIG_TRUNK_TOP || template.trunkColumn[index]
		}
	}

	private fun isWrongStyle(tree: Tree, index: Int): Boolean {
		if (!tree.type.wrongStyle || !SimSettings.TREE_WRONG_STYLE.value) return false
		val tier = SimSettings.TREE_BRANCH_TIER.value
		val template = tree.template
		if (template.dy[index] >= tier) return false
		return template.woodIndices.any { tree.present[it] && template.dy[it] >= tier }
	}

	/** Leaves crack to stage 4 under a negative fake breaker and vanish silently later (Mangrove behaviour). */
	private fun hitLeaf(level: ServerLevel, tree: Tree, index: Int, now: Int) {
		if (tree.leafHitPending[index]) return
		tree.leafHitPending[index] = true
		sendDestruction(level, tree.pos(index), nextLeafBreakerId--, LEAF_HIT_STAGE)
		tree.leafHits.addLast(Timed(index, now + SimSettings.TREE_LEAF_HIT_TICKS.value))
	}

	private fun removeWood(level: ServerLevel, tree: Tree, index: Int, playerId: UUID, pitch: Float?, now: Int) {
		val pos = tree.pos(index)
		setBlock(level, pos, tree.previous[index])
		tree.present[index] = false
		tree.woodRemoved++
		tree.contributors.merge(playerId, 1) { a, b -> a + b }
		if (pitch != null) {
			level.playSound(null, pos.x + 0.5, pos.y + 0.5, pos.z + 0.5, SoundEvents.WOOD_BREAK, SoundSource.BLOCKS, 1.0f, pitch)
		}
		if (!tree.type.leafDecay) return
		val due = now + SimSettings.TREE_LEAF_DECAY_TICKS.value
		for (leaf in tree.template.woodLeaves[index]) {
			if (--tree.leafWoodCount[leaf] == 0 && tree.present[leaf]) tree.leafDecays.addLast(Timed(leaf, due))
		}
	}

	private fun sendDestruction(level: ServerLevel, pos: BlockPos, breakerId: Int, stage: Int) {
		val packet = ClientboundBlockDestructionPacket(breakerId, pos, stage)
		val rangeSq = DESTRUCTION_RANGE * DESTRUCTION_RANGE
		for (player in level.players()) {
			if (player.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) < rangeSq) player.connection.send(packet)
		}
	}

	// ── Standing ────────────────────────────────────────────────────────

	private fun tickStanding(level: ServerLevel, tree: Tree, now: Int) {
		if (tree.chains.isNotEmpty() && tickChains(level, tree, now)) return
		while (tree.leafHits.isNotEmpty() && tree.leafHits.first().dueTick <= now) {
			val hit = tree.leafHits.removeFirst()
			tree.leafHitPending[hit.index] = false
			removeSilently(level, tree, hit.index)
		}
		while (tree.leafDecays.isNotEmpty() && tree.leafDecays.first().dueTick <= now) {
			val decay = tree.leafDecays.removeFirst()
			if (tree.leafWoodCount[decay.index] == 0) removeSilently(level, tree, decay.index)
		}
		if (tree.upperStand != null && now % STAND_REFRESH_INTERVAL == 0) refreshStands(level, tree)
	}

	/** One block per chain per step; returns true when the tree completed (the chains are gone then). */
	private fun tickChains(level: ServerLevel, tree: Tree, now: Int): Boolean {
		val iterator = tree.chains.iterator()
		while (iterator.hasNext()) {
			val chain = iterator.next()
			if (now < chain.nextTick) continue
			chain.nextTick = now + SimSettings.TREE_CHAIN_INTERVAL.value
			val next = pickChainBlock(tree, chain.last)
			if (next < 0) {
				iterator.remove()
				continue
			}
			removeWood(level, tree, next, chain.playerId, if (chain.penalised) PENALTY_PITCH else 1.0f, now)
			chain.last = next
			if (--chain.remaining <= 0) iterator.remove()
			if (checkCompletion(level, tree, now)) return true
		}
		return false
	}

	/**
	 * A present wood block touching [last] (26-neighbourhood) in the same part ([isTrunk]): a category by [Template.woodDepth] (deeper 45, same 42,
	 * shallower 13) is drawn among the non-empty ones, then a block uniformly within it, from the tree's seeded RNG.
	 */
	private fun pickChainBlock(tree: Tree, last: Int): Int {
		val template = tree.template
		val base = template.woodDepth[last]
		val trunk = isTrunk(tree, last)
		val farther = ArrayList<Int>(4)
		val same = ArrayList<Int>(4)
		val closer = ArrayList<Int>(4)
		for (candidate in template.woodNeighbors[last]) {
			if (!tree.present[candidate] || isTrunk(tree, candidate) != trunk) continue
			val depth = template.woodDepth[candidate]
			when {
				depth > base -> farther += candidate
				depth < base -> closer += candidate
				else -> same += candidate
			}
		}
		val wFar = if (farther.isEmpty()) 0 else WEIGHT_DEEPER
		val wSame = if (same.isEmpty()) 0 else WEIGHT_SAME
		val wClose = if (closer.isEmpty()) 0 else WEIGHT_SHALLOWER
		val total = wFar + wSame + wClose
		if (total == 0) return -1
		val roll = tree.random.nextInt(total)
		val bucket = when {
			roll < wFar -> farther
			roll < wFar + wSame -> same
			else -> closer
		}
		return bucket[tree.random.nextInt(bucket.size)]
	}

	private fun removeSilently(level: ServerLevel, tree: Tree, index: Int) {
		if (!tree.present[index]) return
		setBlock(level, tree.pos(index), tree.previous[index])
		tree.present[index] = false
	}

	// ── Progress stands ─────────────────────────────────────────────────

	private fun spawnStands(level: ServerLevel, tree: Tree, hitter: ServerPlayer) {
		val baseX = tree.foot.x + 0.5
		val baseZ = tree.foot.z + 0.5
		val towardX = hitter.x - baseX
		val towardZ = hitter.z - baseZ
		val length = hypot(towardX, towardZ)
		val scale = if (length > 1.0E-3) STAND_OFFSET / length else 0.0
		val anchor = Vec3(baseX + towardX * scale, tree.foot.y + STAND_HEIGHT, baseZ + towardZ * scale)
		tree.anchor = anchor
		tree.hitterName = hitter.plainTextName
		removeStands(level, tree)
		tree.upperStand = spawnStand(level, anchor, progressName(tree))
		tree.lowerStand = spawnStand(level, anchor.add(0.0, -STAND_LINE_GAP, 0.0), byName(tree))
	}

	private fun spawnStand(level: ServerLevel, pos: Vec3, name: Component): UUID? {
		val stand = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND) ?: return null
		stand.snapTo(pos.x, pos.y, pos.z, 0f, 0f)
		stand.setInvisible(true)
		stand.setNoGravity(true)
		stand.setSilent(true)
		// ArmorStand.setMarker is private; it only sets this client flag.
		val data = stand.getEntityData()
		data.set(ArmorStand.DATA_CLIENT_FLAGS, (data.get(ArmorStand.DATA_CLIENT_FLAGS).toInt() or ArmorStand.CLIENT_FLAG_MARKER).toByte())
		stand.setCustomName(name)
		stand.setCustomNameVisible(true)
		stand.addTag(STAND_TAG)
		knownEntities.add(stand.uuid)
		if (!level.addFreshEntity(stand)) {
			knownEntities.remove(stand.uuid)
			LOGGER.warn("[TreeSim] Could not spawn a progress stand at {}", pos)
			return null
		}
		return stand.uuid
	}

	private fun progressName(tree: Tree): Component =
		Component.literal("${tree.type.label} TREE ").withStyle(ChatFormatting.GREEN)
			.append(Component.literal("${tree.percent()}%").withStyle(ChatFormatting.YELLOW))

	private fun byName(tree: Tree): Component =
		Component.literal("by ").withStyle(ChatFormatting.GRAY).append(Component.literal(tree.hitterName).withStyle(ChatFormatting.WHITE))

	private fun refreshStands(level: ServerLevel, tree: Tree) {
		tree.upperStand?.let { level.getEntity(it)?.setCustomName(progressName(tree)) }
	}

	private fun removeStands(level: ServerLevel, tree: Tree) {
		for (id in listOfNotNull(tree.upperStand, tree.lowerStand)) {
			level.getEntity(id)?.discard()
			knownEntities.remove(id)
		}
		tree.upperStand = null
		tree.lowerStand = null
	}

	// ── Completion & fell ───────────────────────────────────────────────

	private fun checkCompletion(level: ServerLevel, tree: Tree, now: Int): Boolean {
		if (tree.phase != Phase.STANDING || tree.woodRemoved < tree.required()) return false
		complete(level, tree, now)
		return true
	}

	private fun complete(level: ServerLevel, tree: Tree, now: Int) {
		tree.phase = Phase.FELLED
		tree.completedTick = now
		tree.chains.clear()
		tree.leafHits.clear()
		tree.leafDecays.clear()
		tree.leafHitPending.fill(false)
		val anchor = tree.anchor ?: Vec3(tree.foot.x + 0.5, tree.foot.y + STAND_HEIGHT, tree.foot.z + 0.5)
		tree.anchor = anchor
		val total = tree.contributors.values.sum().coerceAtLeast(1)
		for ((playerId, count) in tree.contributors) {
			val player = level.server.playerList.getPlayer(playerId) ?: continue
			level.playSound(null, player.x, player.y, player.z, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 1.0f, XP_PITCH)
			val share = String.format(Locale.ROOT, "%.1f", 100.0 * count / total)
			player.sendSystemMessage(
				Component.literal("§9${tree.type.giftName} Tree Gift. §7You helped cut §a$share% §7and gained §e$GIFT_REWARDS rewards§a!"),
			)
		}
		level.playSound(null, anchor.x, anchor.y, anchor.z, SoundEvents.CREAKING_DEATH, SoundSource.MASTER, 1.0f, 1.0f)
		for (index in tree.template.woodIndices) removeSilently(level, tree, index)
		removeStands(level, tree)
		level.sendParticles(ParticleTypes.GUST, anchor.x, anchor.y, anchor.z, GUST_COUNT, 1.0, 1.0, 1.0, 0.0)
		tree.fellOrder = tree.template.nonWoodIndices.filter { tree.present[it] }.toIntArray().also { shuffle(it, tree.random) }
		tree.fellCursor = 0
		tree.poofDone = false
		LOGGER.info("[TreeSim] {} tree #{} felled ({} of {} wood cut)", tree.type.giftName, tree.id, tree.woodRemoved, tree.template.woodCount)
	}

	private fun tickFelled(level: ServerLevel, tree: Tree, now: Int) {
		if (tree.fellCursor < tree.fellOrder.size) {
			val end = minOf(tree.fellOrder.size, tree.fellCursor + SimSettings.TREE_FELL_LEAF_BATCH.value)
			while (tree.fellCursor < end) removeSilently(level, tree, tree.fellOrder[tree.fellCursor++])
		}
		if (!tree.poofDone && now >= tree.completedTick + POOF_DELAY) {
			tree.poofDone = true
			val anchor = tree.anchor ?: Vec3.atBottomCenterOf(tree.foot)
			level.playSound(null, anchor.x, anchor.y, anchor.z, SoundEvents.CREAKING_HEART_FALL, SoundSource.BLOCKS, HEART_FALL_VOLUME, 1.0f)
			level.sendParticles(ParticleTypes.POOF, anchor.x, anchor.y, anchor.z, POOF_COUNT, 0.5, 0.5, 0.5, 0.05)
			if (SimSettings.TREE_DROPS.value) spawnDrops(level, tree, anchor, now)
		}
		if (tree.drops.isNotEmpty() && now >= tree.dropsDiscardTick) discardDrops(level, tree)
		if (now >= tree.completedTick + SimSettings.TREE_REGROW_DELAY.value) startRegrow(level, tree, now)
	}

	/** Optional look-alike drops: 2–4 named items nobody can pick up, gone after [DROP_LIFETIME] ticks. */
	private fun spawnDrops(level: ServerLevel, tree: Tree, anchor: Vec3, now: Int) {
		val kinds = listOf(
			(if (tree.type == TreeType.FIG) Items.STRIPPED_SPRUCE_WOOD else Items.HONEY_BOTTLE) to tree.type.dropName,
			Items.SLIME_BALL to "Forest Essence",
			Items.STICK to "Stretching Sticks",
		)
		val count = 2 + tree.random.nextInt(3)
		for (i in 0 until count) {
			val (item, name) = kinds[i % kinds.size]
			val stack = ItemStack(item)
			stack.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle { it.withColor(ChatFormatting.GREEN).withItalic(false) })
			val drop = ItemEntity(level, anchor.x, anchor.y, anchor.z, stack)
			drop.setNeverPickUp()
			drop.addTag(DROP_TAG)
			knownEntities.add(drop.uuid)
			if (level.addFreshEntity(drop)) tree.drops += drop.uuid else knownEntities.remove(drop.uuid)
		}
		tree.dropsDiscardTick = now + DROP_LIFETIME
	}

	private fun discardDrops(level: ServerLevel, tree: Tree) {
		for (id in tree.drops) {
			level.getEntity(id)?.discard()
			knownEntities.remove(id)
		}
		tree.drops.clear()
	}

	// ── Regrow ──────────────────────────────────────────────────────────

	/**
	 * Wood first: the trunk phase places the lowest wood (by dy, then axis distance) in [SimSettings.TREE_REGROW_TRUNK_STEPS]
	 * steps of [SimSettings.TREE_REGROW_TRUNK_STEP]; the rest of the wood follows breadth-first outward from what is
	 * placed; then the leaves and dripleaf stems in random order.
	 */
	private fun startRegrow(level: ServerLevel, tree: Tree, now: Int) {
		while (tree.fellCursor < tree.fellOrder.size) removeSilently(level, tree, tree.fellOrder[tree.fellCursor++])
		discardDrops(level, tree)
		val template = tree.template
		val sorted = template.woodIndices.sortedWith(compareBy<Int>({ template.dy[it] }, { template.axisDistance[it] }))
		val trunkCount = minOf(sorted.size, SimSettings.TREE_REGROW_TRUNK_STEPS.value * SimSettings.TREE_REGROW_TRUNK_STEP.value)
		val order = IntArray(template.size)
		var cursor = 0
		val queued = BooleanArray(template.size)
		for (i in 0 until trunkCount) {
			order[cursor++] = sorted[i]
			queued[sorted[i]] = true
		}
		var head = 0
		for (seed in sorted) {
			if (!queued[seed]) {
				// Disconnected (or with no trunk phase) wood restarts the breadth-first search from its lowest block.
				queued[seed] = true
				order[cursor++] = seed
			}
			while (head < cursor) {
				for (neighbor in template.woodNeighbors[order[head++]]) {
					if (queued[neighbor]) continue
					queued[neighbor] = true
					order[cursor++] = neighbor
				}
			}
		}
		val leaves = template.nonWoodIndices.copyOf().also { shuffle(it, tree.random) }
		leaves.copyInto(order, cursor)
		tree.regrowOrder = order
		tree.regrowCursor = 0
		tree.regrowTrunkCount = trunkCount
		tree.nextRegrowTick = now
		tree.phase = Phase.REGROWING
		LOGGER.info("[TreeSim] {} tree #{} regrowing", tree.type.giftName, tree.id)
	}

	private fun tickRegrow(tree: Tree, level: ServerLevel, now: Int) {
		if (now < tree.nextRegrowTick) return
		tree.nextRegrowTick = now + SimSettings.TREE_REGROW_INTERVAL.value
		val cursor = tree.regrowCursor
		val woodCount = tree.template.woodCount
		val end = when {
			cursor < tree.regrowTrunkCount -> minOf(tree.regrowTrunkCount, cursor + SimSettings.TREE_REGROW_TRUNK_STEP.value)
			cursor < woodCount -> minOf(woodCount, cursor + SimSettings.TREE_REGROW_WOOD_STEP.value)
			else -> minOf(tree.regrowOrder.size, cursor + SimSettings.TREE_REGROW_LEAF_BATCH.value)
		}
		for (i in cursor until end) place(level, tree, tree.regrowOrder[i])
		tree.regrowCursor = end
		if (end >= tree.regrowOrder.size) {
			tree.resetStanding()
			LOGGER.info("[TreeSim] {} tree #{} standing again", tree.type.giftName, tree.id)
		}
	}

	private fun place(level: ServerLevel, tree: Tree, index: Int) {
		setBlock(level, tree.pos(index), tree.state(index))
		tree.present[index] = true
	}

	// ── Commands ────────────────────────────────────────────────────────

	fun treeIds(): List<Int> = trees.keys.toList()

	/** `/hlt tree spawn`: the stem foot is the block the player stands in. */
	fun spawn(player: ServerPlayer, type: TreeType, rotation: Int): String {
		val level = player.level()
		if (level !== level.server.overworld()) return "§cTrees only work in the overworld."
		val template = template(type) ?: return "§cThe ${type.giftName} template could not be loaded; see the log."
		val foot = player.blockPosition()
		val probe = Tree(0, type, template, foot, rotation, Array(template.size) { Blocks.AIR.defaultBlockState() })
		probe.positions.forEach { pos ->
			owners[pos]?.let { return "§cOverlaps tree #${it.id}; remove it first (/hlt tree remove ${it.id})." }
		}
		val tree = build(level, nextId++, type, template, foot, rotation, naturalPrevious(level, probe)) ?: return "§cCould not place the tree."
		save()
		LOGGER.info("[TreeSim] {} spawned {} tree #{} at {} (rotation {})", player.plainTextName, type.giftName, tree.id, foot.toShortString(), rotation)
		return "§aSpawned ${type.giftName} tree #${tree.id} at ${foot.toShortString()} (rotation $rotation, ${template.woodCount} wood)."
	}

	/**
	 * First start of a test world without [FILE_NAME]: turns the static Fig and Mangrove trees of the imported Bobby
	 * terrain into simulated ones. The template is placed over each recorded tree, so a tree captured mid-chop or
	 * mid-regrow stands complete again.
	 */
	private fun seedGalateaTrees(level: ServerLevel) {
		val stream = TreeSimulation::class.java.getResourceAsStream(GALATEA_TREES) ?: return
		val entries = try {
			stream.reader(Charsets.UTF_8).use { JsonParser.parseReader(it) }.asJsonObject.getAsJsonArray("trees")
		} catch (exception: Exception) {
			LOGGER.error("[TreeSim] Could not read {}", GALATEA_TREES, exception)
			return
		}
		var placed = 0
		for (element in entries) {
			val json = element.asJsonObject
			val type = TreeType.byId(json.get("type").asString)
			val rotation = json.get("rotation").asInt
			val footJson = json.getAsJsonArray("foot")
			val template = type?.let(::template)
			if (type == null || template == null || rotation !in ROTATIONS) {
				LOGGER.warn("[TreeSim] Skipping Galatea tree entry {}", json)
				continue
			}
			val foot = BlockPos(footJson[0].asInt, footJson[1].asInt, footJson[2].asInt)
			val probe = Tree(0, type, template, foot, rotation, Array(template.size) { Blocks.AIR.defaultBlockState() })
			build(level, nextId, type, template, foot, rotation, naturalPrevious(level, probe)) ?: continue
			nextId++
			placed++
		}
		save()
		LOGGER.info("[TreeSim] Placed {} of {} Galatea trees from {}", placed, entries.size(), GALATEA_TREES)
	}

	/**
	 * What each position of [probe] becomes once its block is chopped: real terrain stays, tree blocks and air become
	 * air, or water where the tree stands in water (Mangrove trunks; Hypixel refills them with water).
	 */
	private fun naturalPrevious(level: ServerLevel, probe: Tree): Array<BlockState> {
		val air = Blocks.AIR.defaultBlockState()
		val water = Blocks.WATER.defaultBlockState()
		val own = probe.positions.toHashSet()
		return Array(probe.template.size) { i ->
			val pos = probe.pos(i)
			val state = level.getBlockState(pos)
			when {
				!isTreeBlock(state) -> state
				state.fluidState.`is`(FluidTags.WATER) -> water
				probe.type == TreeType.MANGROVE && standsInWater(level, pos, own) -> water
				else -> air
			}
		}
	}

	private fun isTreeBlock(state: BlockState): Boolean =
		state.isAir || state.`is`(BlockTags.LOGS) || state.`is`(BlockTags.LEAVES) || state.`is`(Blocks.BIG_DRIPLEAF_STEM) ||
			state.`is`(Blocks.MANGROVE_ROOTS) || state.`is`(Blocks.VINE)

	/** Water at the same height sideways, looking past this tree's own blocks and other tree blocks. */
	private fun standsInWater(level: ServerLevel, pos: BlockPos, own: Set<Long>): Boolean {
		val cursor = BlockPos.MutableBlockPos()
		for (direction in Direction.Plane.HORIZONTAL) {
			cursor.set(pos)
			for (step in 1..WATER_SEARCH) {
				cursor.move(direction)
				val state = level.getBlockState(cursor)
				if (state.fluidState.`is`(FluidTags.WATER)) return true
				if (cursor.asLong() !in own && !isTreeBlock(state)) break
				if (state.isAir && cursor.asLong() !in own) break
			}
		}
		return false
	}

	/** Places a STANDING tree with the given previous states and registers its blocks; null on overlap. */
	private fun build(level: ServerLevel, id: Int, type: TreeType, template: Template, foot: BlockPos, rotation: Int, previous: Array<BlockState>): Tree? {
		val tree = Tree(id, type, template, foot, rotation, previous)
		if (tree.positions.any { it in owners }) {
			LOGGER.warn("[TreeSim] {} tree #{} at {} overlaps another tree; skipped", type.giftName, id, foot.toShortString())
			return null
		}
		for (i in 0 until template.size) place(level, tree, i)
		tree.positions.forEach { owners[it] = tree }
		trees[id] = tree
		return tree
	}

	fun listLines(): List<String> {
		if (trees.isEmpty()) return listOf("§7No trees. /hlt tree spawn <fig|mangrove> [rotation]")
		return trees.values.map { "§6#${it.id} §f${it.type.giftName} §7at ${it.foot.toShortString()} rotation ${it.rotation}" }
	}

	fun statusLines(server: MinecraftServer): List<String> {
		if (trees.isEmpty()) return listOf("§7No trees.")
		val now = server.tickCount
		return trees.values.map { tree ->
			val detail = when (tree.phase) {
				Phase.STANDING -> "${tree.chains.size} chains, ${tree.leafHits.size + tree.leafDecays.size} leaf timers"
				Phase.FELLED -> "regrow in ${max(0, tree.completedTick + SimSettings.TREE_REGROW_DELAY.value - now)} ticks"
				Phase.REGROWING -> "${tree.regrowCursor}/${tree.regrowOrder.size} placed"
			}
			"§6#${tree.id} §f${tree.type.giftName} §e${tree.phase.name} §f${tree.woodRemoved}/${tree.template.woodCount} wood §7(${tree.percent()}%, " +
				"done at ${tree.required()}) §8$detail"
		}
	}

	/** `/hlt tree regrow`: instantly back to STANDING; [id] null = all. */
	fun regrow(server: MinecraftServer, id: Int?): String {
		val targets = targets(id) ?: return "§cNo tree #$id."
		val level = server.overworld()
		for (tree in targets) {
			removeStands(level, tree)
			discardDrops(level, tree)
			for (i in 0 until tree.template.size) place(level, tree, i)
			tree.resetStanding()
		}
		return "§aRegrew ${targets.size} tree(s)."
	}

	/** `/hlt tree remove`: restores every position's previous state and forgets the tree; [id] null = all. */
	fun remove(server: MinecraftServer, id: Int?): String {
		val targets = targets(id) ?: return "§cNo tree #$id."
		val level = server.overworld()
		for (tree in targets) {
			removeStands(level, tree)
			discardDrops(level, tree)
			for (i in 0 until tree.template.size) {
				setBlock(level, tree.pos(i), tree.previous[i])
				tree.present[i] = false
			}
			tree.positions.forEach { if (owners[it] === tree) owners.remove(it) }
			trees.remove(tree.id)
		}
		if (!save()) return "§eRemoved ${targets.size} tree(s), but $FILE_NAME could not be saved; see the log."
		return "§aRemoved ${targets.size} tree(s)."
	}

	private fun targets(id: Int?): List<Tree>? = if (id == null) trees.values.toList() else trees[id]?.let(::listOf)

	// ── Persistence ─────────────────────────────────────────────────────

	/** Previous states as a small palette plus one index per template block, so removal works after a restart. */
	private fun save(): Boolean {
		val path = file ?: return false
		val root = JsonObject()
		root.addProperty("version", FORMAT_VERSION)
		root.addProperty("nextId", nextId)
		root.add("trees", JsonArray().apply {
			for (tree in trees.values) {
				val json = JsonObject()
				json.addProperty("id", tree.id)
				json.addProperty("type", tree.type.id)
				json.add("foot", JsonArray().apply { add(tree.foot.x); add(tree.foot.y); add(tree.foot.z) })
				json.addProperty("rotation", tree.rotation)
				val palette = LinkedHashMap<BlockState, Int>()
				val indices = JsonArray()
				tree.previous.forEach { indices.add(palette.getOrPut(it) { palette.size }) }
				json.add("previousPalette", JsonArray().apply { palette.keys.forEach { add(BlockStateParser.serialize(it)) } })
				json.add("previous", indices)
				add(json)
			}
			unbuilt.forEach { add(it) }
		})
		val temp = path.resolveSibling("$FILE_NAME.tmp")
		return try {
			Files.writeString(temp, GSON.toJson(root))
			try {
				Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
			}
			true
		} catch (exception: Exception) {
			LOGGER.error("[TreeSim] Failed to save trees to {}", path, exception)
			false
		}
	}

	private fun decodePrevious(json: JsonObject, size: Int): Array<BlockState> {
		val air = Blocks.AIR.defaultBlockState()
		val result = Array(size) { air }
		val palette = json.getAsJsonArray("previousPalette")?.map { parseState(it.asString) ?: air } ?: return result
		val indices = json.getAsJsonArray("previous") ?: return result
		if (indices.size() != size) {
			LOGGER.warn("[TreeSim] Tree {} has {} previous states for {} blocks; using air", json.get("id"), indices.size(), size)
			return result
		}
		for (i in 0 until size) result[i] = palette.getOrNull(indices[i].asInt) ?: air
		return result
	}

	// ── Helpers ─────────────────────────────────────────────────────────

	private fun setBlock(level: ServerLevel, pos: BlockPos, state: BlockState) {
		level.setBlock(pos, state, SET_FLAGS)
	}

	private fun shuffle(values: IntArray, random: Random) {
		for (i in values.size - 1 downTo 1) {
			val j = random.nextInt(i + 1)
			val swap = values[i]
			values[i] = values[j]
			values[j] = swap
		}
	}

	private fun fmt1(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
}
