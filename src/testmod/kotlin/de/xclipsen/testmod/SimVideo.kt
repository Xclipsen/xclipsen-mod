package de.xclipsen.testmod

import de.xclipsen.testmod.mixin.LocalPlayerCrouchAccessor
import de.xclipsen.testmod.mixin.WalkAnimationStateAccessor
import net.minecraft.client.CameraType
import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import net.minecraft.client.player.LocalPlayer
import net.minecraft.gizmos.Gizmos
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.player.ChatVisiblity
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Draws recorded trips picture by picture for a video (tools/sim-video/run.sh): the environment variable `XCLIPSEN_SIM_VIDEO`
 * names the list of pictures that tools/sim-video/shots.py made from a trip log. Each one is drawn with the real game renderer
 * until all its chunks are there and saved as `<file>.frames/<number>.png`, so software rendering takes its time and the
 * video still runs smoothly. A picture is either what the player saw or the player from behind and above, with the way he
 * walked and will walk as lines in the world. Client thread only.
 *
 * Lines of the list: `F|B <group> <x> <y> <z> <yaw> <pitch> <slot> <sneak> <eye> <body yaw> <leg phase> <leg swing> <camera yaw> <camera pitch> <way> <tick>`
 * (from the eyes or from behind; the ways of the lines are in `<file>.ways`: `<way> <x> <y> <z>`, one line per tick).
 * `C ... <camera x> <camera y> <camera z>` looks from outside into a building: the blocks of the box in `<file>.cut` are not there meanwhile.
 */
object SimVideo {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/video")

	/** Ticks for the chunks around a new group's start to load, and the most pictures drawn while waiting for chunks and meshes. */
	private const val SETTLE_TICKS = 60
	private const val MAX_WAIT_FRAMES = 150
	/** The Nether's fog ends at 96 blocks. */
	private const val SEEN_CHUNKS = 6
	/** A step longer than this shows another place: several pictures until the visible sections are found again. */
	private const val NEW_PLACE = 2.0
	private const val NEW_PLACE_FRAMES = 6
	/** The server's player hangs above the way: chunks load around him, and lava, fire and falls do not reach him. */
	private const val PARKED_Y = 230.0
	private const val PARKED_STEP = 16.0

	private const val WRITERS = 4
	private const val MAX_IN_MEMORY = 60

	private const val BEHIND_BLOCKS = 7.5
	private const val BEHIND_PIVOT = 2.1
	private const val BEHIND_MARGIN = 0.25
	private const val BEHIND_GROWTH = 0.12
	private const val LINE_HEIGHT = 0.12
	private const val LINE_WIDTH = 5f
	private const val WALKED = 0xFFFFE600.toInt()
	private const val WARPED = 0xFFC864FF.toInt()
	private const val AHEAD = 0xB0FFFFFF.toInt()
	private const val LINE_BLOCKS = 70.0
	/** The leg angle comes from position * scale minus a part of the speed: a tiny scale leaves only the position. */
	private const val LEG_SCALE = 1.0e4f

	private class Shot(
		val behind: Boolean, val group: Int, val at: Vec3, val yaw: Float, val pitch: Float, val slot: Int, val sneak: Boolean, val eye: Double,
		val body: Float, val legPhase: Float, val legSwing: Float, val cameraYaw: Float, val cameraPitch: Float, val way: Int, val tick: Double,
		/** Set for a look into the building that is cut open. */
		val outside: Vec3?,
	)

	/** Where the camera is instead of in the player's head. */
	class View(val at: Vec3, val yaw: Float, val pitch: Float)

	private var shots: List<Shot> = emptyList()
	private var ways: Map<Int, List<Vec3>> = emptyMap()
	private var out: Path? = null
	private var index = 0
	private var settle = 0
	private var waited = 0
	private var ready = 0
	private var needed = 0
	private var parkedAt: Vec3? = null
	private var cut: List<BlockPos> = emptyList()
	/** What stood in the [cut] while it is open. */
	private var taken: Map<BlockPos, BlockState> = emptyMap()
	/** How far behind the player the camera may be: shortened at once by a wall, given back slowly. */
	private var distance = BEHIND_BLOCKS
	/** Writing a PNG takes longer than drawing it; the game waits when too many are in memory. */
	private val writer = Executors.newFixedThreadPool(WRITERS) { Thread(it, "sim-video").apply { isDaemon = true } }
	private val inMemory = Semaphore(MAX_IN_MEMORY)

	var view: View? = null
		private set
	var finished = false
		private set

	val running: Boolean get() = shots.isNotEmpty() && !finished

	fun start(client: Minecraft): Boolean {
		val file = Path.of(System.getenv("XCLIPSEN_SIM_VIDEO")?.trim()?.takeIf(String::isNotEmpty) ?: return false)
		shots = Files.readAllLines(file).filter(String::isNotBlank).map(::shot)
		if (shots.isEmpty()) return false
		ways = Files.readAllLines(Path.of("$file.ways")).filter(String::isNotBlank).map { it.trim().split(' ') }
			.groupBy({ it[0].toInt() }, { Vec3(it[1].toDouble(), it[2].toDouble() + LINE_HEIGHT, it[3].toDouble()) })
		out = Files.createDirectories(Path.of("$file.frames"))
		val box = Path.of("$file.cut")
		if (Files.exists(box)) {
			val (a, b) = Files.readString(box).trim().split(' ').map(String::toInt).chunked(3)
			cut = BlockPos.betweenClosed(a[0], a[1], a[2], b[0], b[1], b[2]).map { it.immutable() }
		}
		client.options.bobView().set(false)
		client.options.gamma().set(1.0)
		client.options.fov().set(70)
		client.options.fovEffectScale().set(0.0)
		client.options.chatVisibility().set(ChatVisiblity.HIDDEN)
		onServer(client) { player ->
			SimSettings.applyPreset(checkNotNull(SimSettings.preset("p1")))
			SkyblockItems.giveKit(player)
			player.abilities.invulnerable = true
			player.isNoGravity = true
		}
		newPlace(client, group = true)
		LOGGER.info("[Video] START shots={} window={}x{}", shots.size, client.window.width, client.window.height)
		return true
	}

	private fun shot(line: String): Shot {
		val part = line.trim().split(' ')
		fun number(index: Int) = part[index].toDouble()
		return Shot(
			part[0] != "F", part[1].toInt(), Vec3(number(2), number(3), number(4)), part[5].toFloat(), part[6].toFloat(), part[7].toInt(), part[8] == "1", number(9),
			part[10].toFloat(), part[11].toFloat(), part[12].toFloat(), part[13].toFloat(), part[14].toFloat(), part[15].toInt(), number(16),
			if (part[0] == "C") Vec3(number(17), number(18), number(19)) else null,
		)
	}

	fun onEndTick() {
		if (settle > 0) settle--
	}

	private fun onServer(client: Minecraft, work: (net.minecraft.server.level.ServerPlayer) -> Unit) {
		val server = client.singleplayerServer ?: return
		val id = client.player?.uuid ?: return
		server.execute { server.playerList.getPlayer(id)?.let(work) }
	}

	/** The next picture shows another place than the last one: chunks around it, and more pictures until it is saved. */
	private fun newPlace(client: Minecraft, group: Boolean) {
		val at = shots[index].at
		needed = NEW_PLACE_FRAMES
		distance = BEHIND_BLOCKS
		if (group) settle = SETTLE_TICKS
		park(client, at)
	}

	private fun park(client: Minecraft, at: Vec3) {
		if (parkedAt?.let { it.distanceTo(at) < PARKED_STEP } == true) return
		parkedAt = at
		onServer(client) { AotvSimulation.teleport(it, Vec3(at.x, PARKED_Y, at.z)) }
	}

	/** Before a picture: player and camera of the current shot, whatever the ticks in between did to them. */
	fun beforeFrame() {
		if (!running) return
		val client = Minecraft.getInstance()
		val player = client.player ?: return
		val shot = shots[index]
		openCut(client, shot.outside != null)
		player.setPos(shot.at)
		player.setDeltaMovement(Vec3.ZERO)
		player.yRot = shot.yaw
		player.xRot = shot.pitch
		player.setOldPosAndRot()
		player.inventory.selectedSlot = shot.slot
		pose(player, shot)
		client.options.cameraType = if (shot.behind) CameraType.THIRD_PERSON_BACK else CameraType.FIRST_PERSON
		if (client.gui.hud.isHidden != shot.behind) client.gui.hud.toggle()
		client.gui.toastManager().clear()
		view = if (shot.outside != null) View(shot.outside, shot.cameraYaw, shot.cameraPitch) else if (shot.behind) behind(client, player, shot) else View(shot.at.add(0.0, shot.eye, 0.0), shot.yaw, shot.pitch)
	}

	/** Takes the blocks of the [cut] out of the client's world, or puts them back. */
	private fun openCut(client: Minecraft, open: Boolean) {
		if (open == taken.isNotEmpty()) return
		val level = client.level ?: return
		val flags = 2 or 16 or 32 // draw it again, no neighbours, no drops
		if (open) {
			taken = cut.associateWith(level::getBlockState).filterValues { !it.isAir }
			taken.keys.forEach { level.setBlock(it, Blocks.AIR.defaultBlockState(), flags) }
		} else {
			taken.forEach { (pos, state) -> level.setBlock(pos, state, flags) }
			taken = emptyMap()
		}
		needed = NEW_PLACE_FRAMES
		LOGGER.info("[Video] cut {} at shot {}", if (open) "open, ${taken.size} blocks" else "closed", index)
	}

	private fun pose(player: LocalPlayer, shot: Shot) {
		player.yBodyRot = shot.body
		player.yBodyRotO = shot.body
		player.yHeadRot = shot.yaw
		player.yHeadRotO = shot.yaw
		player.pose = if (shot.sneak) Pose.CROUCHING else Pose.STANDING
		(player as LocalPlayerCrouchAccessor).xclipsenSimSetCrouching(shot.sneak)
		val legs = player.walkAnimation as WalkAnimationStateAccessor
		legs.xclipsenSimSetSpeedOld(shot.legSwing)
		legs.xclipsenSimSetSpeed(shot.legSwing)
		legs.xclipsenSimSetPosition(shot.legPhase * LEG_SCALE)
		legs.xclipsenSimSetPositionScale(1f / LEG_SCALE)
	}

	private fun behind(client: Minecraft, player: LocalPlayer, shot: Shot): View {
		val pivot = shot.at.add(0.0, BEHIND_PIVOT, 0.0)
		val back = Vec3.directionFromRotation(shot.cameraPitch, shot.cameraYaw).scale(-1.0)
		// From the head: a low ceiling above it must not hide the player.
		val head = shot.at.add(0.0, shot.eye, 0.0)
		var free = BEHIND_BLOCKS
		for (corner in 0 until 8) {
			val shift = Vec3((corner and 1) * 0.4 - 0.2, (corner shr 1 and 1) * 0.4 - 0.2, (corner shr 2 and 1) * 0.4 - 0.2)
			val from = head.add(shift)
			val hit = client.level!!.clip(ClipContext(from, pivot.add(back.scale(BEHIND_BLOCKS)).add(shift), ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player))
			if (hit.type != HitResult.Type.MISS) free = minOf(free, hit.location.distanceTo(from) - BEHIND_MARGIN)
		}
		// Several pictures are drawn of one shot while chunks load: only the saved one lets the camera back.
		distance = minOf(free.coerceAtLeast(0.6), distance)
		val share = distance / BEHIND_BLOCKS
		return View(head.lerp(pivot.add(back.scale(BEHIND_BLOCKS)), share), shot.cameraYaw, shot.cameraPitch)
	}

	/** While the camera is set, the frame collects lines: the way walked so far, its warps, and what lies ahead. */
	fun drawWay() {
		if (!running) return
		val shot = shots[index]
		if (!shot.behind) return
		val way = ways[shot.way] ?: return
		for (tick in 0 until way.size - 1) {
			val from = way[tick]
			var to = way[tick + 1]
			if (from.distanceTo(shot.at) > LINE_BLOCKS && to.distanceTo(shot.at) > LINE_BLOCKS || from.distanceToSqr(to) < 1.0e-6) continue
			val warp = from.distanceTo(to) > NEW_PLACE
			val done = shot.tick - tick
			if (done > 0.0 && done < 1.0 && !warp) {
				to = shot.at.add(0.0, LINE_HEIGHT, 0.0)
				Gizmos.line(to, way[tick + 1], AHEAD, LINE_WIDTH / 2)
			}
			if (done <= 0.0) {
				if (!warp) Gizmos.line(from, to, AHEAD, LINE_WIDTH / 2)
			} else {
				Gizmos.line(from, to, if (warp) WARPED else WALKED, LINE_WIDTH)
			}
		}
	}

	/** After a picture: saves it once every chunk in it is there. */
	fun afterFrame() {
		if (!running || settle > 0) return
		val client = Minecraft.getInstance()
		ready = if (client.levelRenderer.hasRenderedAllSections() && chunksAround(client)) ready + 1 else 0
		if (ready < needed && ++waited < MAX_WAIT_FRAMES) return
		if (waited >= MAX_WAIT_FRAMES) LOGGER.warn("[Video] shot {} drawn with chunks missing", index)
		val path = checkNotNull(out).resolve("%05d.png".format(index))
		Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget()) { image ->
			inMemory.acquireUninterruptibly()
			writer.execute { try { image.use { it.writeToFile(path) } } finally { inMemory.release() } }
		}
		waited = 0
		ready = 0
		needed = 1
		distance = minOf(BEHIND_BLOCKS, distance + BEHIND_GROWTH)
		val last = shots[index]
		index++
		if (index % 100 == 0) LOGGER.info("[Video] {} of {}", index, shots.size)
		if (index >= shots.size) {
			// The last pictures come back from the graphics card a few frames later; the game closes a second after this.
			finished = true
			view = null
			LOGGER.info("[Video] FINISHED")
			return
		}
		val next = shots[index]
		if (next.group != last.group || next.at.distanceTo(last.at) > NEW_PLACE) newPlace(client, next.group != last.group) else park(client, next.at)
	}

	private fun chunksAround(client: Minecraft): Boolean {
		val level = client.level ?: return false
		val x = shots[index].at.x.toInt() shr 4
		val z = shots[index].at.z.toInt() shr 4
		return (-SEEN_CHUNKS..SEEN_CHUNKS).all { dx -> (-SEEN_CHUNKS..SEEN_CHUNKS).all { dz -> level.chunkSource.hasChunk(x + dx, z + dz) } }
	}

	fun close() {
		writer.shutdown()
		if (!writer.awaitTermination(60, TimeUnit.SECONDS)) LOGGER.warn("[Video] pictures left unsaved")
	}
}
