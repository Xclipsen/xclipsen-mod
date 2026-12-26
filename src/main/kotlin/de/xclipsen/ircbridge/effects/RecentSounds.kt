package de.xclipsen.ircbridge.effects

import net.minecraft.sounds.SoundSource

/** A sound the player heard: when last, how loud and on which channel, and its latest pitches (newest first). */
internal class RecentSound(val id: String) {
	var lastHeardAt = 0L
		private set
	var volume = 1.0f
		private set
	var source: SoundSource = SoundSource.MASTER
		private set
	private val pitches = ArrayList<Float>(MAX_PITCHES)

	fun pitches(): List<Float> = pitches

	fun heard(now: Long, volume: Float, pitch: Float, source: SoundSource) {
		lastHeardAt = now
		this.volume = volume.coerceIn(0.0f, 1.0f)
		this.source = source
		val rounded = SoundPitchLevel.roundPitch(pitch)
		if (pitches.firstOrNull() == rounded) return
		pitches.remove(rounded)
		pitches.add(0, rounded)
		if (pitches.size > MAX_PITCHES) pitches.removeAt(pitches.lastIndex)
	}

	fun copy(): RecentSound = RecentSound(id).also {
		it.lastHeardAt = lastHeardAt
		it.volume = volume
		it.source = source
		it.pitches += pitches
	}

	private companion object {
		const val MAX_PITCHES = 6
	}
}

/** The last [limit] different sounds, for the Sound Manager's Recent list. Sounds may start off the client thread. */
internal class RecentSounds(private val limit: Int = 100) {
	// Access order, so a sound heard again moves to the end and the eldest one drops out.
	private val sounds = object : LinkedHashMap<String, RecentSound>(16, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RecentSound>): Boolean = size > limit
	}

	@Synchronized
	fun heard(id: String, now: Long, volume: Float, pitch: Float, source: SoundSource) {
		sounds.getOrPut(id) { RecentSound(id) }.heard(now, volume, pitch, source)
	}

	/** Copies of the sounds, the latest first. */
	@Synchronized
	fun latestFirst(): List<RecentSound> = sounds.values.map(RecentSound::copy).asReversed()

	@Synchronized
	fun size(): Int = sounds.size
}
