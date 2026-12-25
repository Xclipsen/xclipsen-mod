package de.xclipsen.testmod

import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.player.ChatVisiblity
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Draws a recorded walk picture by picture (scripts/sim-video.sh): `video=<file>` in `walker-sim.properties` names a list
 * of camera positions, one line per picture (`clip x y z yaw pitch slot`). Each one is drawn with the real game renderer until all
 * its chunks are there and saved as `<file>.frames/<number>.png`, so software rendering takes its time and the video still
 * runs smoothly. Client thread only.
 */
object SimVideo {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/video")

	/** Ticks for the chunks around a new clip's start to load, and the most pictures drawn while waiting for a chunk mesh. */
	private const val SETTLE_TICKS = 80
	private const val MAX_WAIT_FRAMES = 60

	private class Shot(val clip: Int, val at: Vec3, val yaw: Float, val pitch: Float, val slot: Int)

	private var shots: List<Shot> = emptyList()
	private var out: Path? = null
	private var index = 0
	private var settle = 0
	private var waited = 0
	private var ready = 0
	private val writer = Executors.newSingleThreadExecutor { Thread(it, "sim-video").apply { isDaemon = true } }

	var finished = false
		private set

	val running: Boolean get() = shots.isNotEmpty() && !finished

	fun start(properties: Properties): Boolean {
		val file = Path.of(properties.getProperty("video") ?: return false)
		shots = Files.readAllLines(file).filter { it.isNotBlank() }.map { line ->
			val part = line.trim().split(' ')
			Shot(part[0].toInt(), Vec3(part[1].toDouble(), part[2].toDouble(), part[3].toDouble()), part[4].toFloat(), part[5].toFloat(), part[6].toInt())
		}
		if (shots.isEmpty()) return false
		out = Files.createDirectories(Path.of("$file.frames"))
		val client = Minecraft.getInstance()
		client.options.bobView().set(false)
		client.options.gamma().set(1.0)
		client.options.chatVisibility().set(ChatVisiblity.HIDDEN)
		settle = SETTLE_TICKS
		moveServerPlayer(client)
		LOGGER.info("[Video] START shots={}", shots.size)
		return true
	}

	fun onEndTick() {
		if (settle > 0) settle--
	}

	private fun moveServerPlayer(client: Minecraft) {
		val server = client.singleplayerServer ?: return
		val id = client.player?.uuid ?: return
		val at = shots[index].at
		server.execute { server.playerList.getPlayer(id)?.let { AotvSimulation.teleport(it, at) } }
	}

	/** Before a picture: the camera of the current shot, whatever the ticks in between did to the player. */
	fun beforeFrame() {
		if (!running) return
		val player = Minecraft.getInstance().player ?: return
		val shot = shots[index]
		player.setPos(shot.at)
		player.setDeltaMovement(Vec3.ZERO)
		player.yRot = shot.yaw
		player.xRot = shot.pitch
		player.setOldPosAndRot()
		player.inventory.selectedSlot = shot.slot
		if (!player.hasEffect(MobEffects.NIGHT_VISION)) player.addEffect(MobEffectInstance(MobEffects.NIGHT_VISION, -1, 0, false, false, false))
	}

	/** After a picture: saves it once every chunk in it is there. */
	fun afterFrame() {
		if (!running || settle > 0) return
		val client = Minecraft.getInstance()
		ready = if (client.levelRenderer.hasRenderedAllSections()) ready + 1 else 0
		if (ready < 2 && ++waited < MAX_WAIT_FRAMES) return
		if (waited >= MAX_WAIT_FRAMES) LOGGER.info("[Video] shot {} drawn with chunks missing", index)
		val path = out!!.resolve("%05d.png".format(index))
		Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget()) { image -> writer.execute { image.use { it.writeToFile(path) } } }
		waited = 0
		// The next picture is nearly this one: one more drawn is enough unless a warp lies in between.
		ready = 0
		val clip = shots[index].clip
		index++
		if (index % 100 == 0) LOGGER.info("[Video] {} of {}", index, shots.size)
		if (index < shots.size) {
			if (shots[index].clip != clip) {
				settle = SETTLE_TICKS
				moveServerPlayer(client)
			} else if (shots[index].at.distanceTo(shots[index - 1].at) < 2.0) {
				ready = 1
			}
			return
		}
		// The last pictures come back from the graphics card a few frames later; the game closes some seconds after this.
		finished = true
		LOGGER.info("[Video] FINISHED")
	}

	fun close() {
		writer.shutdown()
		writer.awaitTermination(20, TimeUnit.SECONDS)
	}
}
