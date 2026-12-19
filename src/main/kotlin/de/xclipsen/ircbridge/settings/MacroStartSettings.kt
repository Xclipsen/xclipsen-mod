package de.xclipsen.ircbridge.settings

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.MousematFarmingKeybinds
import de.xclipsen.ircbridge.ProfilesFeature
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft

/** One choice of "Profile on Start": a profile of the working copy, or [KEEP]. */
private data class ProfileChoice(val id: String, val name: String) {
	companion object {
		val KEEP = ProfileChoice("", KEEP_CURRENT)
	}
}

private const val KEEP_CURRENT = "Keep current"

private val loadoutChoices: List<Int> = (0..ProfilesFeature.LOADOUT_SLOT_COUNT).toList()

/**
 * A macro module's "Profile on Start" and "Loadout on Start". Every start of the macro (Macro Launcher, its key or its
 * command) activates the profile and equips the loadout through /loadouts first; the profile stays after the stop.
 */
internal fun SettingGroupBuilder.macroStartSetup(
	getProfile: (BridgeConfig) -> String,
	setProfile: (BridgeConfig, String) -> Unit,
	getLoadout: (BridgeConfig) -> Int,
	setLoadout: (BridgeConfig, Int) -> Unit,
) {
	// The panel reads the value every frame: reuse the last choice while its profile is unchanged.
	var current = ProfileChoice.KEEP
	dropdown(
		"Profile on Start",
		{ config -> listOf(ProfileChoice.KEEP) + config.activityProfiles.map { ProfileChoice(it.id, it.name) } },
		ProfileChoice::name,
		{ config ->
			val id = getProfile(config)
			val profile = config.activityProfiles.firstOrNull { it.id == id }
			when {
				profile == null -> ProfileChoice.KEEP
				current.id == profile.id && current.name == profile.name -> current
				else -> ProfileChoice(profile.id, profile.name).also { current = it }
			}
		},
		{ config, choice -> setProfile(config, choice.id) },
		description = "Makes this Profiles profile active once the macro has started (Profiles module on); it stays active after the stop.",
	)
	dropdown(
		"Loadout on Start",
		loadoutChoices,
		{ slot -> if (slot == 0) KEEP_CURRENT else "Loadout $slot" },
		getLoadout,
		setLoadout,
		description = "Equips this loadout (Loadouts page 1) through /loadouts before every start; if that fails, the macro does not start.",
	)
}

/**
 * A macro's "Start/Stop Key": the macro's own vanilla [KeyMapping] (also listed in Controls › Xclipsen), so this row and
 * the Controls screen show and change the same binding, which Minecraft's options file keeps. Left, right and middle
 * click are refused: they would toggle the macro on every dig or use.
 */
internal fun SettingGroupBuilder.macroToggleKey(mapping: () -> KeyMapping) {
	keybind(
		"Start/Stop Key",
		{ mapping().saveString() },
		{ _, name ->
			mapping().setKey(runCatching { InputConstants.getKey(name) }.getOrDefault(InputConstants.UNKNOWN))
			KeyMapping.resetMapping()
			Minecraft.getInstance().options.save()
		},
		MousematFarmingKeybinds::keyDisplayName,
		{ key -> MousematFarmingKeybinds.bindableKeyName(key)?.takeUnless { key.type == InputConstants.Type.MOUSE && key.value <= InputConstants.MOUSE_BUTTON_MIDDLE } },
		MousematFarmingKeybinds.UNBOUND_KEY,
		description = "Starts the macro (with its profile and loadout) or stops it; any keyboard key, e.g. ^, or a side mouse button. " +
			"Backspace or a right-click unbinds it. The same key as in Controls › Xclipsen.",
		rejectMessage = "Failed: use a keyboard key or a side mouse button. Esc cancels.",
	)
}
