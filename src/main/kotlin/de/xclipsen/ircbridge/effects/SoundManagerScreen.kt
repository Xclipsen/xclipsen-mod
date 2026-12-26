package de.xclipsen.ircbridge.effects

import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.XclipsenContextMenu
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.settings.SettingGroupBuilder
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import java.util.Locale

/**
 * The Sound Manager's editor: every sound of the game and the resource packs. A sound that was heard lists its latest
 * pitches; each can get a level of its own, because Hypixel often uses one sound for several things and only changes
 * the pitch. Play uses the level set here, even before it is saved.
 */
class SoundManagerScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
	recentFirst: Boolean = false,
) : EffectLevelsScreen(parent, mod, ConfigSection.SOUND_MANAGER, SoundIndex) {
	/** The sounds heard before the Recent list was read last, by id. */
	private val heard = HashMap<String, RecentSound>()
	private var pitchNote: String? = null

	init {
		start(recentFirst)
	}

	override fun mapOf(levels: EffectLevels): LevelMap = levels.sounds

	override fun recent(): List<Pair<String, String>> {
		val now = System.currentTimeMillis()
		return SoundManagerFeature.recentSounds().map { sound ->
			heard[sound.id] = sound
			sound.id to "${ageText(now - sound.lastHeardAt)} · pitch ${sound.pitches().joinToString(transform = ::pitchText)}"
		}
	}

	override fun otherChangedIds(): List<String> = levels.soundPitches.map(SoundPitchLevel::sound).distinct()

	override fun entryRemark(id: String): String? = when (val ranges = levels.soundPitches.count { it.sound == id }) {
		0 -> null
		1 -> "1 pitch range"
		else -> "$ranges pitch ranges"
	}

	override fun clearLevels() {
		super.clearLevels()
		levels.soundPitches.clear()
	}

	override fun clearOther(id: String) {
		levels.soundPitches.removeIf { it.sound == id }
	}

	override fun SettingGroupBuilder.entryActions(id: String) {
		button("Play", description = "Plays the sound at this volume.") { play(id) }
	}

	override fun SettingGroupBuilder.entryDetails(id: String) {
		caption("Pitch")
		note({ pitchNote })
		levels.soundPitches.filter { it.sound == id }.forEachIndexed { number, range ->
			caption("Pitch range ${number + 1}")
			slider(
				"From", SoundPitchLevel.MIN_PITCH.toDouble(), SoundPitchLevel.MAX_PITCH.toDouble(), SoundPitchLevel.PITCH_STEP,
				{ range.from.toDouble() }, { _, value -> range.from = SoundPitchLevel.roundPitch(value.toFloat()).coerceAtMost(range.to) },
			)
			slider(
				"To", SoundPitchLevel.MIN_PITCH.toDouble(), SoundPitchLevel.MAX_PITCH.toDouble(), SoundPitchLevel.PITCH_STEP,
				{ range.to.toDouble() }, { _, value -> range.to = SoundPitchLevel.roundPitch(value.toFloat()).coerceAtLeast(range.from) },
			)
			intSlider(
				"Volume", 0, EffectLevels.MAX, EffectLevels.STEP,
				{ range.percent }, { _, value -> range.percent = value },
				::percentText,
				description = "The volume of this sound at a pitch in the range; it beats the sound's own.",
			)
			button("Play range ${number + 1}", description = "Plays the sound at a pitch of this range.") {
				SoundManagerFeature.preview(id, range.percent, heardPitches(id).firstOrNull { it in range } ?: ((range.from + range.to) / 2f), heard[id])
			}
			button("Remove range ${number + 1}", danger = true, description = "Remove this pitch range.") { edit { levels.soundPitches.remove(range) } }
		}
		for (pitch in heardPitches(id)) {
			button(
				"Own volume for pitch ${pitchText(pitch)}",
				description = "Adds a range around this pitch with a volume of its own.",
				visibleWhen = { ownRangeOf(id, pitch) == null },
			) { edit { levels.soundPitches += SoundPitchLevel.around(id, pitch, rangeOf(id, pitch)?.percent ?: entryPercent(id)) } }
		}
	}

	override fun refreshEntryTexts(id: String?) {
		if (id == null) return
		val heard = when {
			heardPitches(id).isEmpty() -> "Once you hear this sound, its pitches appear here."
			else -> "Last heard at pitch ${heardPitches(id).joinToString(transform = ::pitchText)}."
		}
		// SoundLevels: Default's ranges still count for a sound the set has no level for.
		val fromDefault = followsDefault(id) && defaults.soundPitches.any { it.sound == id }
		pitchNote = if (fromDefault) "$heard Default's pitch ranges apply here too." else heard
	}

	override fun activateEntry(id: String) = play(id)

	override fun removed() {
		SoundManagerFeature.stopPreview()
		super.removed()
	}

	override fun entryMenu(id: String): List<XclipsenContextMenu.Entry> = listOf(XclipsenContextMenu.Action("Play") { play(id) })

	private fun heardPitches(id: String): List<Float> = heard[id]?.pitches().orEmpty()

	private fun followsDefault(id: String): Boolean = editsSet && !hasLevel(id)

	private fun ownRangeOf(id: String, pitch: Float): SoundPitchLevel? = levels.soundPitches.firstOrNull { it.sound == id && pitch in it }

	/** The range that applies to [pitch], also one of Default. */
	private fun rangeOf(id: String, pitch: Float): SoundPitchLevel? =
		ownRangeOf(id, pitch) ?: if (followsDefault(id)) defaults.soundPitches.firstOrNull { it.sound == id && pitch in it } else null

	/** Plays the sound's own level at the last pitch that has no range of its own. */
	private fun play(id: String) =
		SoundManagerFeature.preview(id, entryPercent(id), heardPitches(id).firstOrNull { rangeOf(id, it) == null } ?: 1.0f, heard[id])

	private fun pitchText(pitch: Float): String = String.format(Locale.ROOT, "%.2f", pitch)
}

private object SoundIndex : EffectIndex {
	override val noun = "sounds"
	override val levelLabel = "Volume"

	override fun ids(): Collection<String> = Minecraft.getInstance().soundManager.availableSounds.map { it.toString() }

	override fun groupOf(id: String): String = SoundGroups.groupOf(id)

	override fun groupTitle(group: String): String = SoundGroups.groupTitle(group)

	override fun groupKind(group: String): String = SoundGroups.kind(group)

	override fun title(id: String): String = SoundGroups.soundTitle(id)

	override fun fullTitle(id: String): String = SoundGroups.fullTitle(id)
}
