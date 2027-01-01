package de.xclipsen.ircbridge.effects

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.XclipsenContextMenu
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.settings.ChipAction
import de.xclipsen.ircbridge.settings.SettingsFormBuilder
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
	/** The pitch range whose ends are being edited. */
	private var openRange: SoundPitchLevel? = null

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

	override fun entryActions(id: String): List<ChipAction> = listOf(ChipAction({ "Play" }) { play(id) })

	override fun SettingsFormBuilder.entryDetails(id: String) = group("Pitch") {
		paragraph { pitchNote }
		for (range in levels.soundPitches.filter { it.sound == id }) {
			val open: (BridgeConfig) -> Boolean = { range === openRange }
			actions(
				ChipAction({ "${pitchText(range.from)} to ${pitchText(range.to)}" }, isOn = { range === openRange }) { openRange = range.takeIf { it !== openRange } },
				ChipAction({ "Play" }) { playRange(id, range) },
				ChipAction({ "Remove" }, danger = true) { edit { levels.soundPitches.remove(range) } },
				label = "Pitch",
				description = "This range of pitches has a volume of its own, which beats the sound's. Click the range to change where it begins and ends.",
			)
			slider(
				"From", SoundPitchLevel.MIN_PITCH.toDouble(), SoundPitchLevel.MAX_PITCH.toDouble(), SoundPitchLevel.PITCH_STEP,
				{ range.from.toDouble() }, { _, value -> range.from = SoundPitchLevel.roundPitch(value.toFloat()).coerceAtMost(range.to) },
				visibleWhen = open,
			)
			slider(
				"To", SoundPitchLevel.MIN_PITCH.toDouble(), SoundPitchLevel.MAX_PITCH.toDouble(), SoundPitchLevel.PITCH_STEP,
				{ range.to.toDouble() }, { _, value -> range.to = SoundPitchLevel.roundPitch(value.toFloat()).coerceAtLeast(range.from) },
				visibleWhen = open,
			)
			intSlider("Volume", 0, EffectLevels.MAX, EffectLevels.STEP, { range.percent }, { _, value -> range.percent = value }, ::percentText)
		}
		val isFree = { pitch: Float -> ownRangeOf(id, pitch) == null }
		actions(
			*heardPitches(id).map { pitch -> ChipAction({ pitchText(pitch) }, adds = true, isVisible = { isFree(pitch) }) { addRange(id, pitch) } }.toTypedArray(),
			label = "Own volume at",
			description = "Gives the sound a volume of its own around this pitch.",
			visibleWhen = { heardPitches(id).any(isFree) },
		)
	}

	private fun addRange(id: String, pitch: Float) = edit {
		levels.soundPitches += SoundPitchLevel.around(id, pitch, rangeOf(id, pitch)?.percent ?: entryPercent(id))
	}

	private fun playRange(id: String, range: SoundPitchLevel) =
		SoundManagerFeature.preview(id, range.percent, heardPitches(id).firstOrNull { it in range } ?: ((range.from + range.to) / 2f), heard[id])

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
