package de.xclipsen.testmod

import com.mojang.blaze3d.platform.NativeImage
import de.xclipsen.testmod.mixin.LocalPlayerCrouchAccessor
import de.xclipsen.testmod.mixin.SectionOcclusionGraphAccessor
import de.xclipsen.testmod.mixin.WalkAnimationStateAccessor
import net.minecraft.client.CameraType
import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.gizmos.Gizmos
import net.minecraft.resources.Identifier
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.player.ChatVisiblity
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.io.path.name
import kotlin.math.abs

/**
 * Draws recorded trips picture by picture for a video (scripts/show-trip.sh). The client stays open and draws one job after
 * the other: `XCLIPSEN_SIM_VIDEO` names the folder of the jobs `<name>.job` that tools/sim-video/shots.py lists. Every picture
 * is drawn with the real game renderer until all its chunks are there and saved as `<name>.frames/<number>.jpg`; `<name>.done`
 * follows the last one. So software rendering takes its time and the video still runs smoothly. After
 * `XCLIPSEN_SIM_VIDEO_IDLE` seconds without a job, or once a file `stop` is there, the game closes. Client thread only.
 *
 * Lines of a job:
 * - `size <view> <width> <height>`; views: `F` what the player saw, `B` the player from behind and above, `C` from outside
 *   into a cave or building that is cut open. `B` and `C` show the way he walked and will walk as lines in the world.
 * - `way <way> <x> <y> <z>`: one line per tick.
 * - `cut <cut> <x> <y> <z> <x> <y> <z>`: blocks that are not there in the pictures of this cut.
 * - `block <tick> <x> <y> <z> <block>`, in the order of the ticks: what stands there from then on (mined and grown back).
 * - `shot <number> <view> <x> <y> <z> <yaw> <pitch> <slot> <sneak> <eye> <body yaw> <leg phase> <leg swing> <camera yaw>
 *   <camera pitch> <way> <tick> <cut> [<camera x> <y> <z>]`
 */
object SimVideo {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/video")

	/** How often the game looks for the chunks around a picture before it draws without them. */
	private const val MAX_WAITS = 6_000
	private const val CHUNKS_WAIT_MS = 5L
	/** The chunks a client gets lie in a circle: so much of the view distance is there to all corners. */
	private const val SEEN_SHARE = 0.7
	/** A tick with a step longer than this leads to another place: several pictures until the visible sections are found again, at most [NEW_PLACE_FRAMES]. */
	private const val NEW_PLACE = 2.0
	private const val NEW_PLACE_FRAMES = 8
	private const val SETTLED_FRAMES = 2
	private const val NEW_SIZE_FRAMES = 2
	private const val MESHES_WAIT_NANOS = 2_000_000_000L
	/** The server's player hangs above the way: chunks load around him, and lava, fire and falls do not reach him. */
	private const val PARKED_Y = 230.0
	private const val PARKED_STEP = 16.0

	/** Beside what the kit already has: for the pictures of a miner. */
	private const val DRILL_SLOT = 1

	/** Draw it again, no neighbours, no drops. */
	private const val SET_BLOCK = 2 or 16 or 32

	private const val WRITERS = 3
	private const val MAX_IN_MEMORY = 40
	private const val QUALITY = 0.93f

	private const val DEFAULT_IDLE_SECONDS = 300L
	private const val IDLE_WAIT_MS = 20L
	/** While there is nothing to draw: a frame after minutes without one crashes the software renderer. */
	private const val IDLE_FRAME_NANOS = 5_000_000_000L

	private const val BEHIND_BLOCKS = 7.5
	private const val BEHIND_PIVOT = 2.1
	private const val BEHIND_MARGIN = 0.25
	private const val BEHIND_GROWTH = 0.2
	private const val LINE_HEIGHT = 0.12
	private const val LINE_WIDTH = 5f
	private const val WALKED = 0xFFFFE600.toInt()
	private const val WARPED = 0xFFC864FF.toInt()
	private const val AHEAD = 0xB0FFFFFF.toInt()
	private const val LINE_BLOCKS = 70.0
	/** The leg angle comes from position * scale minus a part of the speed: a tiny scale leaves only the position. */
	private const val LEG_SCALE = 1.0e4f

	private class Shot(
		val number: Int, val view: Char, val at: Vec3, val yaw: Float, val pitch: Float, val slot: Int, val sneak: Boolean, val eye: Double,
		val body: Float, val legPhase: Float, val legSwing: Float, val cameraYaw: Float, val cameraPitch: Float, val way: Int, val tick: Double, val cut: Int,
		/** Set for a look from outside. */
		val outside: Vec3?,
	) {
		val behind: Boolean get() = view != 'F'
	}

	private class Change(val tick: Double, val pos: BlockPos, val state: BlockState) {
		lateinit var before: BlockState
	}

	private class Job(
		val name: String, val out: Path, val shots: List<Shot>, val sizes: Map<Char, Pair<Int, Int>>, val ways: Map<Int, List<Vec3>>, val cuts: Map<Int, List<BlockPos>>,
		val changes: List<Change>,
	) {
		/** Pictures that are not saved yet. */
		val open = Semaphore(0)
	}

	/** Where the camera is instead of in the player's head. */
	class View(val at: Vec3, val yaw: Float, val pitch: Float)

	private val folder: Path? = System.getenv("XCLIPSEN_SIM_VIDEO")?.trim()?.takeIf(String::isNotEmpty)?.let(Path::of)
	private val readyFile: Path get() = folder!!.resolve("ready")
	private val idleNanos = TimeUnit.SECONDS.toNanos(System.getenv("XCLIPSEN_SIM_VIDEO_IDLE")?.toLongOrNull() ?: DEFAULT_IDLE_SECONDS)

	private var started = false
	private var job: Job? = null
	private var index = 0
	private var waited = 0
	private var ready = 0
	private var needed = 0
	private var idleSince = 0L
	private var lastFrame = 0L
	/** Pictures that are still on their way back from the graphics card: they only arrive in later frames. */
	private var inFlight = 0
	private var frames = 0
	/** As many as there are while no section is worked on. */
	private var idleBuffers = 0
	private var seenSections = 0
	/** Frames in a row that showed the same sections as the one before and asked for no mesh. */
	private var settled = 0
	private var ticked = false
	private var size: Pair<Int, Int>? = null
	private var parkedAt: Vec3? = null
	private var cut = 0
	/** What stood in the blocks of the open [cut]. */
	private var taken: Map<BlockPos, BlockState> = emptyMap()
	/** So many of the job's changes are in the world. */
	private var changed = 0
	/** How far behind the player the camera may be: shortened at once by a wall, given back slowly. */
	private var distance = BEHIND_BLOCKS
	/** Writing a picture takes longer than drawing it; the game waits when too many are in memory. */
	private val writer = Executors.newFixedThreadPool(WRITERS) { Thread(it, "sim-video").apply { isDaemon = true } }
	private val finisher = Executors.newSingleThreadExecutor { Thread(it, "sim-video-done").apply { isDaemon = true } }
	private val inMemory = Semaphore(MAX_IN_MEMORY)

	/** This client is there to draw jobs instead of walking trips. */
	val enabled: Boolean get() = folder != null

	var view: View? = null
		private set
	var finished = false
		private set

	val running: Boolean get() = started && !finished

	fun start(client: Minecraft): Boolean {
		val folder = folder ?: return false
		client.options.bobView().set(false)
		client.options.gamma().set(1.0)
		client.options.fov().set(70)
		client.options.fovEffectScale().set(0.0)
		client.options.chunkSectionFadeInTime().set(0.0)
		client.options.chatVisibility().set(ChatVisiblity.HIDDEN)
		onServer(client) { player ->
			SimSettings.applyPreset(checkNotNull(SimSettings.preset("p1")))
			// The same light in every client that draws a part of the video.
			SimSettings.TIME_LOCK.set(SimSettings.TimeLock.NOON)
			client.singleplayerServer?.let(TestWorld::applySettings)
			SkyblockItems.giveKit(player)
			player.inventory.setItem(DRILL_SLOT, SkyblockItems.miningDrill())
			player.abilities.invulnerable = true
			player.isNoGravity = true
			// Caves are dark, and the video is there to see him.
			player.addEffect(MobEffectInstance(MobEffects.NIGHT_VISION, MobEffectInstance.INFINITE_DURATION, 0, false, false, false))
		}
		started = true
		idleSince = System.nanoTime()
		return true
	}

	/** At most one tick a picture: a slow one would otherwise carry up to ten, and smoke and fire run at the speed of the video. */
	fun skipsTick(): Boolean = running && ticked.also { ticked = true }

	/** The next job, or the end after a long time without one. */
	private fun nextJob(client: Minecraft): Job? {
		job?.let { return it }
		val folder = folder ?: return null
		val found = Files.newDirectoryStream(folder, "*.job").use { files -> files.minByOrNull { it.name } }
		if (found == null) {
			if (System.nanoTime() - idleSince > idleNanos || Files.exists(folder.resolve("stop"))) {
				finished = true
				view = null
				Files.deleteIfExists(readyFile)
				LOGGER.info("[Video] FINISHED")
			}
			return null
		}
		val taken = found.resolveSibling("${found.name.removeSuffix(".job")}.taken")
		Files.move(found, taken, StandardCopyOption.REPLACE_EXISTING)
		return read(taken).also {
			job = it
			index = 0
			expendable(false)
			newPlace(client)
			LOGGER.info("[Video] JOB {} shots={}", it.name, it.shots.size)
		}
	}

	private fun read(file: Path): Job {
		val shots = ArrayList<Shot>()
		val sizes = HashMap<Char, Pair<Int, Int>>()
		val ways = HashMap<Int, ArrayList<Vec3>>()
		val cuts = HashMap<Int, ArrayList<BlockPos>>()
		val changes = ArrayList<Change>()
		for (line in Files.readAllLines(file)) {
			val part = line.trim().split(' ')
			fun number(index: Int) = part[index].toDouble()
			when (part[0]) {
				"size" -> sizes[part[1][0]] = part[2].toInt() to part[3].toInt()
				"way" -> ways.getOrPut(part[1].toInt()) { ArrayList() } += Vec3(number(2), number(3) + LINE_HEIGHT, number(4))
				"cut" -> part.drop(2).map(String::toInt).let { b -> BlockPos.betweenClosed(b[0], b[1], b[2], b[3], b[4], b[5]).mapTo(cuts.getOrPut(part[1].toInt()) { ArrayList() }) { it.immutable() } }
				"block" -> changes += Change(number(1), BlockPos(part[2].toInt(), part[3].toInt(), part[4].toInt()), BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(part[5])).defaultBlockState())
				"shot" -> shots += Shot(
					part[1].toInt(), part[2][0], Vec3(number(3), number(4), number(5)), part[6].toFloat(), part[7].toFloat(), part[8].toInt(), part[9] == "1", number(10),
					part[11].toFloat(), part[12].toFloat(), part[13].toFloat(), part[14].toFloat(), part[15].toFloat(), part[16].toInt(), number(17), part[18].toInt(),
					if (part.size > 19) Vec3(number(19), number(20), number(21)) else null,
				)
			}
		}
		val name = file.name.removeSuffix(".taken")
		return Job(name, Files.createDirectories(file.resolveSibling("$name.frames")), shots, sizes, ways, cuts, changes)
	}

	private fun onServer(client: Minecraft, work: (net.minecraft.server.level.ServerPlayer) -> Unit) {
		val server = client.singleplayerServer ?: return
		val id = client.player?.uuid ?: return
		server.execute { server.playerList.getPlayer(id)?.let(work) }
	}

	/** The next picture shows another place than the last one: chunks around it, and more pictures until it is saved. */
	private fun newPlace(client: Minecraft) {
		needed = NEW_PLACE_FRAMES
		settled = 0
		distance = BEHIND_BLOCKS
		job?.shots?.getOrNull(index)?.let { park(client, it.at) }
	}

	private fun park(client: Minecraft, at: Vec3) {
		if (parkedAt?.let { it.distanceTo(at) < PARKED_STEP } == true) return
		parkedAt = at
		onServer(client) { AotvSimulation.teleport(it, Vec3(at.x, PARKED_Y, at.z)) }
	}

	/** Before a picture: player and camera of the current shot, whatever the ticks in between did to them. False: there is nothing to draw. */
	fun beforeFrame(): Boolean {
		if (!running) return true
		ticked = false
		val client = Minecraft.getInstance()
		val player = client.player ?: return true
		// The curtain in front of the new world.
		if (client.gui.screen() != null) return true
		if (!Files.exists(readyFile)) {
			Files.writeString(readyFile, "${ProcessHandle.current().pid()}\n")
			idleSince = System.nanoTime()
			LOGGER.info("[Video] READY for jobs in {}", folder)
		}
		val shot = nextJob(client)?.shots?.getOrNull(index)
		if (shot == null) {
			view = null
			val now = System.nanoTime()
			if (finished || inFlight > 0 || now - lastFrame > IDLE_FRAME_NANOS) {
				lastFrame = now
				return true
			}
			Thread.sleep(IDLE_WAIT_MS)
			return false
		}
		// Drawing without them would only take the time they need to come. The light of a chunk comes last, a few chunks a call.
		if (!chunksAround(client, shot) && waited++ < MAX_WAITS) {
			client.level?.update()
			Thread.sleep(CHUNKS_WAIT_MS)
			return false
		}
		turnTo(client, shot.tick)
		openCut(client, shot.cut)
		job?.sizes?.get(shot.view)?.takeIf { it != size }?.let { resize(client, it) }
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
		return true
	}

	/** As the game's own panorama picture does it: the window stays, what is drawn into gets another size. */
	private fun resize(client: Minecraft, wanted: Pair<Int, Int>) {
		size = wanted
		client.window.setWidth(wanted.first)
		client.window.setHeight(wanted.second)
		client.gameRenderer.resize(wanted.first, wanted.second)
		client.resizeGui()
		needed = maxOf(needed, NEW_SIZE_FRAMES)
		settled = 0
	}

	/** Takes the blocks of [wanted] out of the client's world, and puts those of the last cut back. */
	private fun openCut(client: Minecraft, wanted: Int) {
		if (wanted == cut) return
		val level = client.level ?: return
		taken.forEach { (pos, state) -> level.setBlock(pos, state, SET_BLOCK) }
		taken = job?.cuts?.get(wanted).orEmpty().associateWith(level::getBlockState).filterValues { !it.isAir }
		taken.keys.forEach { level.setBlock(it, Blocks.AIR.defaultBlockState(), SET_BLOCK) }
		cut = wanted
		needed = NEW_PLACE_FRAMES
		settled = 0
	}

	/** The world at [tick]: forwards the job's changes come in, backwards they go out again. A cut is closed first: they belong to the whole world. */
	private fun turnTo(client: Minecraft, tick: Double) {
		val level = client.level ?: return
		val changes = job?.changes ?: return
		if ((changed == changes.size || changes[changed].tick > tick) && (changed == 0 || changes[changed - 1].tick <= tick)) return
		openCut(client, 0)
		while (changed < changes.size && changes[changed].tick <= tick) changes[changed++].let {
			it.before = level.getBlockState(it.pos)
			level.setBlock(it.pos, it.state, SET_BLOCK)
		}
		while (changed > 0 && changes[changed - 1].tick > tick) changes[--changed].let { level.setBlock(it.pos, it.before, SET_BLOCK) }
		needed = NEW_PLACE_FRAMES
		settled = 0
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
			val shift = Vec3((corner and 1) * 0.2 - 0.1, (corner shr 1 and 1) * 0.2 - 0.1, (corner shr 2 and 1) * 0.2 - 0.1)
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
		val shot = job?.shots?.getOrNull(index)?.takeIf { it.behind } ?: return
		val way = job?.ways?.get(shot.way) ?: return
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

	/**
	 * At the end of a frame, once the meshes it lacked are asked for: waits for them here, so the next picture has them. A
	 * section that comes into view is late by one picture, which costs nothing; drawing every picture twice would.
	 */
	fun awaitMeshes(level: LevelRenderer) {
		val meshes = level.sectionRenderDispatcher()
		val shot = job?.shots?.getOrNull(index)
		if (shot == null || meshes == null) return
		val seen = level.sectionOcclusionGraph() as SectionOcclusionGraphAccessor
		fun working(): Boolean {
			idleBuffers = maxOf(idleBuffers, meshes.freeBufferCount)
			return !meshes.isQueueEmpty || meshes.freeBufferCount < idleBuffers || seen.xclipsenSimFullUpdate()?.isDone == false
		}
		val sections = level.visibleSections().size
		val still = sections == seenSections && !seen.xclipsenSimNeedsFullUpdate() && !working() && level.isSectionCompiledAndVisible(BlockPos.containing(shot.at), 0)
		settled = if (still) settled + 1 else 0
		seenSections = sections
		val until = System.nanoTime() + MESHES_WAIT_NANOS
		while (working() && System.nanoTime() < until) Thread.sleep(1)
	}

	/** After a picture: saves it once every chunk in it is there. */
	fun afterFrame() {
		if (!running) return
		val client = Minecraft.getInstance()
		val job = job?.takeIf { client.gui.screen() == null } ?: return
		val last = job.shots.getOrNull(index)
		frames++
		if (last != null) {
			if (++ready < needed && settled < SETTLED_FRAMES) return
			if (waited > MAX_WAITS) LOGGER.warn("[Video] {} shot {} drawn with chunks missing", job.name, last.number)
			save(client, job, last)
			waited = 0
			ready = 0
			needed = 1
			distance = minOf(BEHIND_BLOCKS, distance + BEHIND_GROWTH)
			index++
			val next = job.shots.getOrNull(index)
			if (next != null) return if (next.cut != last.cut || next.at.distanceTo(last.at) > NEW_PLACE * maxOf(1.0, abs(next.tick - last.tick))) newPlace(client) else park(client, next.at)
		}
		turnTo(client, Double.NEGATIVE_INFINITY)
		val drawn = frames
		frames = 0
		finisher.execute {
			job.open.acquireUninterruptibly(job.shots.size)
			Files.writeString(job.out.resolveSibling("${job.name}.done"), "${job.shots.size}\n")
			LOGGER.info("[Video] DONE {} after {} frames", job.name, drawn)
		}
		this.job = null
		expendable(true)
		idleSince = System.nanoTime()
	}

	/** While it only waits, this process is the first to go when the machine runs out of memory. */
	private fun expendable(yes: Boolean) {
		runCatching { Files.writeString(Path.of("/proc/self/oom_score_adj"), if (yes) "800" else "0") }
	}

	private fun save(client: Minecraft, job: Job, shot: Shot) {
		val path = job.out.resolve("%05d.jpg".format(shot.number))
		inFlight++
		Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget()) { image ->
			inFlight--
			inMemory.acquireUninterruptibly()
			writer.execute {
				try {
					image.use { write(it, path) }
				} catch (error: Exception) {
					LOGGER.error("[Video] {} is not saved", path, error)
				} finally {
					inMemory.release()
					job.open.release()
				}
			}
		}
	}

	private fun write(image: NativeImage, path: Path) {
		val picture = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
		picture.setRGB(0, 0, image.width, image.height, image.pixels, 0, image.width)
		val jpeg = ImageIO.getImageWritersByFormatName("jpg").next()
		val settings = jpeg.defaultWriteParam.apply {
			compressionMode = ImageWriteParam.MODE_EXPLICIT
			compressionQuality = QUALITY
		}
		ImageIO.createImageOutputStream(path.toFile().also { it.delete() }).use { file ->
			jpeg.output = file
			jpeg.write(null, IIOImage(picture, null, null), settings)
		}
		jpeg.dispose()
	}

	private fun chunksAround(client: Minecraft, shot: Shot): Boolean {
		val level = client.level ?: return false
		val x = BlockPos.containing(shot.at).x shr 4
		val z = BlockPos.containing(shot.at).z shr 4
		val seen = (client.options.renderDistance().get() * SEEN_SHARE).toInt() + 1
		return (-seen..seen).all { dx -> (-seen..seen).all { dz -> level.chunkSource.hasChunk(x + dx, z + dz) && level.lightEngine.lightOnInColumn(SectionPos.getZeroNode(x + dx, z + dz)) } }
	}

	fun close() {
		writer.shutdown()
		if (!writer.awaitTermination(60, TimeUnit.SECONDS)) LOGGER.warn("[Video] pictures left unsaved")
	}
}
