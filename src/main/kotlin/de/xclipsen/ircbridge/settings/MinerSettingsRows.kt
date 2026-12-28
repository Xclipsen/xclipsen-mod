package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.XclipsenSoundPickerRenderer
import de.xclipsen.ircbridge.autominer.AutoMinerOptions
import de.xclipsen.ircbridge.autominer.MinerFields
import de.xclipsen.ircbridge.autominer.SoundFields

/** Percent, second and minute steps of the miners' sliders. */
private const val MINER_SLIDER_STEP = 5

private fun percentLabel(percent: Int): String = "$percent %"

/** The rows every mining module has ([MinerFields]): how it picks and looks. */
internal fun SettingGroupBuilder.minerLook(fields: MinerFields) {
	intSlider(
		"Variation", 0, AutoMinerOptions.MAX_VARIATION_PERCENT, MINER_SLIDER_STEP,
		fields.variationPercent::get, fields.variationPercent::set, ::percentLabel,
		description = "How far the choice may stray from the best block, so the order is less predictable.",
	)
	intSlider(
		"Look Speed", AutoMinerOptions.MIN_LOOK_SPEED_PERCENT, AutoMinerOptions.MAX_LOOK_SPEED_PERCENT, MINER_SLIDER_STEP,
		fields.lookSpeedPercent::get, fields.lookSpeedPercent::set, ::percentLabel,
	)
}

internal fun SettingGroupBuilder.minerIdleTimeout(fields: MinerFields, description: String) = intSlider(
	"Idle Timeout", AutoMinerOptions.MIN_IDLE_TIMEOUT_SECONDS, AutoMinerOptions.MAX_IDLE_TIMEOUT_SECONDS, MINER_SLIDER_STEP,
	fields.idleTimeoutSeconds::get, fields.idleTimeoutSeconds::set, { seconds -> "$seconds s" },
	description = description,
)

/** Max Runtime, the failsafes with their alert, and the Status HUD. */
internal fun SettingsFormBuilder.minerSafetyAndDisplay(fields: MinerFields) {
	group("Safety") {
		intSlider(
			"Max Runtime", 0, AutoMinerOptions.MAX_RUNTIME_LIMIT_MINUTES, MINER_SLIDER_STEP,
			fields.maxRuntimeMinutes::get, fields.maxRuntimeMinutes::set, { minutes -> if (minutes == 0) "Off" else "$minutes min" },
		)
		toggle("Forced Rotation", fields.failsafeRotation::get, fields.failsafeRotation::set, description = "Stops when the server turns your camera.")
		toggle(
			"Staff Chat", fields.failsafeStaffChat::get, fields.failsafeStaffChat::set,
			description = "Stops on a chat line of Hypixel staff or a moderation message.",
		)
		toggle(
			"Name Mention", fields.failsafeNameMention::get, fields.failsafeNameMention::set,
			description = "Stops when another player writes your name or messages you.",
		)
		text(
			"Chat Words", fields.failsafeChatWords::get, fields.failsafeChatWords::set,
			placeholder = "macro, bot",
			description = "Stops when another player writes one of these words (separated by commas).",
		)
		toggle("Low Health", fields.failsafeLowHealth::get, fields.failsafeLowHealth::set)
		toggle("Failsafe Alert", fields.failsafeAlert::get, fields.failsafeAlert::set)
		soundWithPlay("Alert Sound", fields.failsafeSound, enabledWhen = fields.failsafeAlert::get)
	}
	group("Display") {
		toggle("Status HUD", fields.statusHud::get, fields.statusHud::set)
	}
}

/** A sound and the button that plays it. */
internal fun SettingGroupBuilder.soundWithPlay(label: String, fields: SoundFields, description: String? = null, enabledWhen: ConfigCondition? = null) {
	sound(
		label, fields.id::get, fields.id::set, fields.volume::get, fields.volume::set, fields.pitch::get, fields.pitch::set,
		description = description, enabledWhen = enabledWhen,
	)
	button("Play $label", enabledWhen = enabledWhen) { context ->
		XclipsenSoundPickerRenderer.preview(fields.id.get(context.config), fields.volume.get(context.config), fields.pitch.get(context.config))
	}
}
