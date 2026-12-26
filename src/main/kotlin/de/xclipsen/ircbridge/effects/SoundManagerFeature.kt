package de.xclipsen.ircbridge.effects

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.mixin.AbstractSoundInstanceAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundEventListener
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundSource

/**
 * The Sound Manager: a level from 0 to 200 % for every sound, everywhere in the game. `SoundEngineMixin` asks
 * [adjust] for the volume of each sound that starts, ticks or is refreshed, after Minecraft limited it to full volume,
 * so a level also works on sounds sent louder than that. `AudioChannelMixin` lets a source pass full volume.
 *
 * Features that recognise sounds read them before the sound engine, so a muted sound is still seen by them. The levels
 * also apply to the mod's own alerts.
 */
object SoundManagerFeature {
	private val recent = RecentSounds()

	@Volatile
	private var levels = SoundLevels.NONE

	@Volatile
	private var enabled = false
	private var started = false
	private var setName: String? = null
	private var playing: Preview? = null

	private val listener = SoundEventListener { instance, _, _ ->
		if (enabled && instance !is Preview) {
			recent.heard(instance.identifier.toString(), System.currentTimeMillis(), volumeOf(instance), pitchOf(instance), instance.source)
		}
	}

	/** Once the sound engine exists; Minecraft reports every sound to the listener, also those at volume 0. */
	fun onClientStarted(client: Minecraft, config: BridgeConfig) {
		client.soundManager.addListener(listener)
		started = true
		onConfigChanged(config)
	}

	fun onConfigChanged(config: BridgeConfig) {
		enabled = config.soundManagerModuleEnabled
		setName = EffectSets.active(config)?.name
		levels = if (enabled) SoundLevels(EffectSets.layers(config)) else SoundLevels.NONE
		// Sounds that are playing (music, a minecart) take the new level at once.
		if (started) Minecraft.getInstance().soundManager.refreshCategoryVolume(SoundSource.MASTER)
	}

	/** [volume] of [instance] with its level; above 1.0 it is louder than Minecraft would play it. */
	@JvmStatic
	fun adjust(instance: SoundInstance, volume: Float): Float {
		if (instance is Preview) return volume * instance.percent / EffectLevels.NORMAL
		val current = levels
		if (current.isEmpty) return volume
		val percent = current.percent(instance.identifier.toString(), pitchOf(instance))
		return if (percent == EffectLevels.NORMAL) volume else volume * percent / EffectLevels.NORMAL
	}

	/** The level that applies right now to a sound of the mod or the server, e.g. to warn about a muted alert. */
	fun percent(id: String, pitch: Float): Int = levels.percent(id, pitch)

	/** Plays [id] at [percent], as loud and on the channel it was last [heard] with; the previous preview stops. */
	internal fun preview(id: String, percent: Int, pitch: Float, heard: RecentSound?) {
		val location = Identifier.tryParse(id) ?: return
		stopPreview()
		val preview = Preview(location, percent, pitch, heard?.volume ?: 1.0f, heard?.source ?: SoundSource.MASTER)
		playing = preview
		Minecraft.getInstance().soundManager.play(preview)
	}

	internal fun stopPreview() {
		playing?.let(Minecraft.getInstance().soundManager::stop)
		playing = null
	}

	internal fun recentSounds(): List<RecentSound> = recent.latestFirst()

	/** The volume the sound was asked for: its file's own share is added again when it is played. */
	private fun volumeOf(instance: SoundInstance): Float = (instance as? AbstractSoundInstanceAccessor)?.xclipsenRequestedVolume() ?: instance.volume

	/** The pitch the sound was asked for, without the random share of its sound file. */
	private fun pitchOf(instance: SoundInstance): Float = (instance as? AbstractSoundInstanceAccessor)?.xclipsenRequestedPitch() ?: instance.pitch

	fun statusLine(): String = "enabled=$enabled, set=${setName ?: EffectSets.DEFAULT_NAME}, changed=${!levels.isEmpty}, recentSounds=${recent.size()}"

	private class Preview(id: Identifier, val percent: Int, pitch: Float, volume: Float, source: SoundSource) : SimpleSoundInstance(
		id, source, volume, pitch, SoundInstance.createUnseededRandom(), false, 0, SoundInstance.Attenuation.NONE, 0.0, 0.0, 0.0, true,
	)
}
