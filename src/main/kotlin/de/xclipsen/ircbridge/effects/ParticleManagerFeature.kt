package de.xclipsen.ircbridge.effects

import de.xclipsen.ircbridge.BridgeConfig
import net.minecraft.core.particles.ParticleType
import net.minecraft.core.registries.BuiltInRegistries
import java.util.IdentityHashMap
import java.util.concurrent.ThreadLocalRandom

/** A particle the player saw: when last, and how often since the game started. */
internal class RecentParticle(val id: String, val lastSeenAt: Long, val seen: Long)

/**
 * The Particle Manager: how many of a particle's appearances are shown, from 0 to 200 %, everywhere in the game. Below
 * 100 % each particle has that chance to appear, above it some appear twice. `ClientWorldMixin` asks [copies] for every
 * particle the server or the game adds and runs Minecraft's block splinters through [blockEffect]; `FireworkSparkMixin`
 * does the same for the sparks fireworks make on their own.
 *
 * Features that recognise particles read them before this, so a hidden particle is still seen by them. Everything here
 * runs on the client thread, where Minecraft adds its particles.
 */
object ParticleManagerFeature {
	private class Entry(val id: String) {
		val group = ParticleGroups.groupOf(id)
		var percent = EffectLevels.NORMAL
		var lastSeenAt = 0L
		var seen = 0L
	}

	private var types: Map<ParticleType<*>, Entry> = emptyMap()
	private val blockHit = Entry(ParticleGroups.BLOCK_HIT)
	private val blockBreak = Entry(ParticleGroups.BLOCK_BREAK)
	private var enabled = false
	private var setName: String? = null
	private var hidden = 0L
	private var added = 0L

	/** Set while a second copy is added: it is neither counted nor asked for a level of its own. */
	private var copying = false

	/** The chance of each splinter of the running block effect. */
	private var splinterChance = 1.0f

	/** Once every mod has registered its particle types. */
	fun onClientStarted(config: BridgeConfig) {
		types = BuiltInRegistries.PARTICLE_TYPE.entrySet().associateTo(IdentityHashMap()) { (key, type) -> type to Entry(key.identifier().toString()) }
		onConfigChanged(config)
	}

	fun onConfigChanged(config: BridgeConfig) {
		enabled = config.particleManagerModuleEnabled
		setName = EffectSets.active(config)?.name
		val layers = EffectSets.layers(config).map(EffectLevels::particles)
		for (entry in entries()) entry.percent = percent(layers, entry.id, entry.group)
	}

	/** The level of a particle; a group's level must not count twice for the ones that only make others of their group. */
	internal fun percent(layers: List<LevelMap>, id: String, group: String): Int {
		val percent = LevelRules.entry(layers, id, group)
		if (percent == 0 || id !in ParticleGroups.EMITTERS) return percent
		val own = layers.firstOrNull { id in it.entries || group in it.groups }?.entries?.containsKey(id) == true
		return if (own) percent else EffectLevels.NORMAL
	}

	/** How often a particle of [type] that is about to appear does: not at all, once or twice. */
	@JvmStatic
	fun copies(type: ParticleType<*>): Int {
		if (!enabled || copying) return 1
		val entry = types[type] ?: return 1
		val copies = copies(noticed(entry), if (entry.percent % EffectLevels.NORMAL == 0) 0.0f else ThreadLocalRandom.current().nextFloat())
		if (copies == 0) hidden++ else added += copies - 1
		return copies
	}

	/** Runs [add], which adds a second copy of a particle. */
	internal inline fun addCopy(add: () -> Unit) {
		beginCopy()
		try {
			add()
		} finally {
			endCopy()
		}
	}

	@PublishedApi
	internal fun beginCopy() {
		copying = true
	}

	@PublishedApi
	internal fun endCopy() {
		copying = false
	}

	/** A small random offset, so a second copy does not lie exactly on the first. */
	@JvmStatic
	fun jitter(): Double = ThreadLocalRandom.current().nextDouble(-COPY_OFFSET, COPY_OFFSET)

	/** Runs Minecraft's splinters for a block that was hit or [broken], with the player's level. */
	@JvmStatic
	fun blockEffect(broken: Boolean, splinters: Runnable) {
		if (!enabled) return splinters.run()
		val percent = noticed(if (broken) blockBreak else blockHit).percent
		if (percent > 0) runSplinters(percent.coerceAtMost(EffectLevels.NORMAL), splinters)
		if (percent > EffectLevels.NORMAL) runSplinters(percent - EffectLevels.NORMAL, splinters)
	}

	private fun runSplinters(percent: Int, splinters: Runnable) {
		splinterChance = percent.toFloat() / EffectLevels.NORMAL
		try {
			splinters.run()
		} finally {
			splinterChance = 1.0f
		}
	}

	/** Particle engine hook: true for a splinter of the running [blockEffect] that is left out. */
	@JvmStatic
	fun skipsSplinter(): Boolean = splinterChance < 1.0f && ThreadLocalRandom.current().nextFloat() >= splinterChance

	/** The particles seen since the game started, the latest first. */
	internal fun recentParticles(): List<RecentParticle> = entries()
		.filter { it.seen > 0 }
		.sortedByDescending { it.lastSeenAt }
		.map { RecentParticle(it.id, it.lastSeenAt, it.seen) }

	/** Every particle there is a level for. */
	internal fun ids(): List<String> = entries().map { it.id }

	fun statusLine(): String =
		"enabled=$enabled, set=${setName ?: EffectSets.DEFAULT_NAME}, changed=${entries().count { it.percent != EffectLevels.NORMAL }}, seen=${entries().count { it.seen > 0 }}, " +
			"hidden=$hidden, added=$added"

	/** [percent] as a number of copies; [roll] in 0..1 decides about the part below a whole 100 %. */
	internal fun copies(percent: Int, roll: Float): Int =
		percent / EffectLevels.NORMAL + if (roll * EffectLevels.NORMAL < percent % EffectLevels.NORMAL) 1 else 0

	private fun copies(entry: Entry, roll: Float): Int = copies(entry.percent, roll)

	private fun noticed(entry: Entry): Entry {
		entry.lastSeenAt = System.currentTimeMillis()
		entry.seen++
		return entry
	}

	private fun entries(): List<Entry> = listOf(blockHit, blockBreak) + types.values

	private const val COPY_OFFSET = 0.15
}
