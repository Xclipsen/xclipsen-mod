package de.xclipsen.ircbridge.minigame.client

import de.xclipsen.ircbridge.SoundCatalog
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient

/**
 * The fixed minigame sound cues (docs/minigames.md, section 8). They are intentionally not configurable beyond the
 * single `minigameSounds` toggle, so the ids are hard-coded vanilla sounds played through [SoundCatalog].
 */
object MinigameSounds {
	enum class Cue(val soundId: String, val pitch: Float, val volume: Float) {
		CLICK("minecraft:ui.button.click", 1.0f, 0.5f),
		PLACE("minecraft:block.note_block.hat", 1.4f, 0.8f),
		/** An online opponent moved and it is the local player's turn again. */
		TURN("minecraft:block.note_block.bell", 1.2f, 0.45f),
		WIN("minecraft:entity.player.levelup", 1.2f, 0.6f),
		LOSE("minecraft:block.note_block.bass", 0.6f, 0.8f),
		DRAW("minecraft:block.note_block.chime", 0.8f, 0.6f),
		INVITE("minecraft:block.note_block.pling", 1.4f, 0.8f),
	}

	fun enabled(): Boolean = XclipsenIrcBridgeClient.instance?.config()?.minigameSounds == true

	/** Plays [cue] on the client thread when minigame sounds are enabled. */
	fun play(cue: Cue) {
		if (enabled()) SoundCatalog.playMaster(cue.soundId, cue.pitch, cue.volume)
	}

	fun forOutcome(outcome: SeatOutcome): Cue = when (outcome) {
		SeatOutcome.WON -> Cue.WIN
		SeatOutcome.LOST -> Cue.LOSE
		SeatOutcome.DRAW -> Cue.DRAW
	}
}
