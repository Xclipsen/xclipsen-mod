package de.xclipsen.ircbridge.automation.travel.cross

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import java.util.SplittableRandom

/** Clock, luck and client of the walks in one [CrossLoader]: the mod's own calls for them end up here. */
object CrossClock {
	private const val START = 1_000_000_000_000L
	private var nanos = START
	private var seed = 1L
	/** One for each class that draws: another class with luck of its own does not change what the others get. */
	private val random = HashMap<String, SplittableRandom>()
	internal var minecraft: Minecraft? = null

	internal fun forward(nanos: Long) {
		this.nanos += nanos
	}

	/** The next walk begins at the same time as every other one, and all its random draws follow from [seed]. */
	internal fun restart(seed: Long) {
		nanos = START
		this.seed = seed
		random.clear()
	}

	@JvmStatic
	fun nanoTime(): Long = nanos

	@JvmStatic
	fun millis(): Long = nanos / 1_000_000L

	/** Seed of the next `java.util.Random()` the class [owner] makes. */
	@JvmStatic
	fun seed(owner: String): Long = random.getOrPut(owner) { SplittableRandom(seed * 31 + owner.hashCode()) }.nextLong()

	@JvmStatic
	fun client(): Minecraft = minecraft!!

	private val noKey: InputConstants.Key by lazy { blank() }

	/** No keyboard: every key mapping is unbound, so clicks go through the mod's own queue ([de.xclipsen.ircbridge.automation.AutomationInput]) only. */
	@JvmStatic
	fun boundKey(@Suppress("UNUSED_PARAMETER") mapping: KeyMapping): InputConstants.Key = noKey

	@JvmStatic
	fun unbound(): InputConstants.Key = noKey
}
