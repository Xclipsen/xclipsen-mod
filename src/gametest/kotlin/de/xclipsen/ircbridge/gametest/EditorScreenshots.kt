package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ActivityProfile
import de.xclipsen.ircbridge.PestTimerHudElement
import de.xclipsen.ircbridge.ProfilesScreen
import de.xclipsen.ircbridge.CommissionsHudElement
import de.xclipsen.ircbridge.CustomEspScreen
import de.xclipsen.ircbridge.DailiesCatalog
import de.xclipsen.ircbridge.DailiesFeature
import de.xclipsen.ircbridge.DailiesScreen
import de.xclipsen.ircbridge.EspCategory
import de.xclipsen.ircbridge.EspRule
import de.xclipsen.ircbridge.EspRuleTemplate
import de.xclipsen.ircbridge.EspTargetKind
import de.xclipsen.ircbridge.XclipsenHudEditorScreen
import de.xclipsen.ircbridge.XclipsenHudElement
import de.xclipsen.ircbridge.XclipsenHudManager
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.XclipsenNebulaList
import de.xclipsen.ircbridge.XclipsenNebulaScreen
import de.xclipsen.ircbridge.XclipsenNebulaSubScreen
import de.xclipsen.ircbridge.effects.EffectLevels
import de.xclipsen.ircbridge.effects.ParticleManagerScreen
import de.xclipsen.ircbridge.effects.SoundManagerFeature
import de.xclipsen.ircbridge.effects.SoundManagerScreen
import it.unimi.dsi.fastutil.ints.IntList
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.ChannelAccess
import net.minecraft.client.sounds.SoundEngine
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.item.component.FireworkExplosion
import net.minecraft.world.level.block.Blocks
import java.util.Locale
import org.lwjgl.openal.AL10
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The editors moved onto the Nebula sub-screen base: Custom ESP (a rule's page, the colour picker, a
 * category, the field that adds rules, an armed Delete and Escape back to the ClickGUI), the Dailies (the overview,
 * a task's form and Timer tab, Choose mode) and the full-canvas HUD editor (elements, a selection, scaling with the wheel,
 * a drag with the chrome hidden, an element's menu), the Sound Manager and the Particle Manager; the ESP, Dailies and sounds also in the compact layout (GUI scale 3 at
 * 1280x720). Everything is seeded into the local config only; nothing is sent.
 */
object EditorScreenshots : ScreenshotProvider {
	private const val SETTLE_TICKS = 3
	private const val ENDERMAN = "minecraft:entity.enderman"
	private const val LAYER_TICKS = 8
	/** Longer than the ESP editor waits after an edit before it saves. */
	private const val SAVE_TICKS = 15
	private const val FIRST_MOB_ID = 1_900_000_000
	/** The rows of the seeded ESP list: the Uncategorized group, two rules, Mining with two rules, Garden with one. */
	private const val GOBLINS_ROW = 4
	/** The incomplete rule, still visible in the compact list. */
	private const val TREASURE_ROW = 2
	private const val MINING_ROW = 3
	private const val PLAYERS_ROW = 1
	/** The rule in Garden once a third one was added to Mining. */
	private const val PESTS_ROW = 8
	/** From the left of a rule's row to the middle of its checkbox. */
	private const val CHECK_LEFT = 24.0
	/** The Honey Trees task in the seeded Dailies overview (below Garden, Pest Traps and the Galatea group). */
	private const val HONEY_TREES_ROW = 3

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "esp",
			description = "Custom ESP: a rule's page with the list of islands, More and the colour picker, a category, what is around, a " +
				"search, a rule added with Enter, several marked, dragged and undone, and Escape back to the ClickGUI",
			needsWorld = true,
			script = { espTour() },
		) { openEsp() }

		screens.register(
			name = "esp-compact",
			description = "Custom ESP in the compact layout (run at GUI scale 3 at 1280x720): the list, what is around, a rule's detail layer",
			needsWorld = true,
			script = { espCompactTour() },
		) { openEsp() }

		screens.register(
			name = "dailies",
			description = "Dailies: the overview with a task's Status form; another task with its Timer tab, Choose mode and Escape back to the ClickGUI",
			needsWorld = true,
			script = { dailiesTour() },
		) { openDailies() }

		screens.register(
			name = "dailies-compact",
			description = "Dailies in the compact layout (run at GUI scale 3 at 1280x720): the list, then a task's detail layer",
			needsWorld = true,
			script = { compactDetail(HONEY_TREES_ROW) },
		) { openDailies() }

		screens.register(
			name = "sounds",
			description = "Sound Manager on the sounds just heard: a group muted, a pitch range, the changed list, a search and Escape back; " +
				"checks the gain of a playing sound at 200%, 50% and 0%",
			needsWorld = true,
			script = { soundsTour() },
		) { client -> openSounds(client) }

		screens.register(
			name = "sounds-compact",
			description = "Sound Manager in the compact layout (run at GUI scale 3 at 1280x720): the recent sounds, then one's detail layer",
			needsWorld = true,
			script = { compactDetail(0) },
		) { client -> openSounds(client) }

		screens.register(
			name = "particles",
			description = "Particle Manager on the particles just seen: a group hidden, the changed list, every group; " +
				"checks how many particles appear at 0%, 100% and 200%",
			needsWorld = true,
			script = { particlesTour() },
		) { client -> openParticles(client) }

		screens.register(
			name = "effect-sets",
			description = "A named set made in the Sound Manager and chosen in a profile: the Sets view, a sound muted in the set only, the " +
				"profile's choice; checks which level applies with and without the profile, and after the set is deleted",
			needsWorld = true,
			script = { effectSetsTour() },
		) { client -> openEffectSets(client) }

		screens.register(
			name = "effect-sets-compact",
			description = "The Sets view in the compact layout (run at GUI scale 3 at 1280x720): its footer, then a set's detail layer",
			needsWorld = true,
			script = {
				clickFooter("Set: Default")
				parkAndCapture("list")
				compactDetail(0)
			},
		) { client -> openEffectSets(client) }

		screens.register(
			name = "hud-editor",
			description = "HUD editor over a world: the enabled elements, one selected, scaled with the wheel, dragged (tabs hidden), " +
				"its menu, scaled at a corner, two moved together, both undone, and Escape back to the ClickGUI on Interface",
			needsWorld = true,
			script = { hudEditorTour() },
		) { openHudEditor() }

		screens.register(
			name = "hud-resize",
			description = "HUD editor: an element dragged to the bottom right stays there in a smaller window, and is back in its place in the old one",
			needsWorld = true,
			script = { hudResizeTour() },
		) { openHudEditor() }

		screens.register(
			name = "hud-spotify-lyrics",
			description = "HUD editor with the Spotify Lyrics card's sample song: 5 lines, 2 s later, then 7 lines, then 3 lines without the cover",
			needsWorld = true,
			script = { spotifyLyricsTour() },
		) { openSpotifyLyricsEditor() }
	}

	// ── Seeds ───────────────────────────────────────────────────────────────

	private fun mod(): XclipsenIrcBridgeClient = checkNotNull(XclipsenIrcBridgeClient.instance) { "Xclipsen client is not initialized" }

	/** Two categories (Garden switched off), rules in and outside them, one incomplete; opened without a parent, as the command does. */
	private fun openEsp(): Screen {
		addMobs()
		val mod = mod()
		val config = mod.config().copy()
		config.espModuleEnabled = true
		val categories = mutableListOf(EspCategory.named("Mining"), EspCategory.named("Garden").also { it.enabled = false })
		val rules = mutableListOf(
			EspRuleTemplate.PLAYERS.create(),
			EspRule.newRule(EspTargetKind.NAME).also {
				it.name = "Treasure chest"
				it.enabled = false
			},
			EspRuleTemplate.GOBLINS.create().also {
				it.category = "Mining"
				it.tracerEnabled = true
			},
			EspRuleTemplate.TITANIUM.create().also { it.category = "Mining" },
			EspRuleTemplate.PESTS.create().also { it.category = "Garden" },
		)
		config.espCategories = categories
		config.espRules = EspCategory.ordered(EspRule.normalizeRules(rules), categories)
		mod.saveAndApplyConfig(config)
		return CustomEspScreen(null, mod)
	}

	/** Eight chosen dailies, two of them done and one partly; opened without a parent. */
	private fun openDailies(): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.dailiesModuleEnabled = true
		config.dailiesHudEnabled = true
		config.dailiesSelectedTasks = mutableListOf(
			DailiesCatalog.EXPERIMENT, DailiesCatalog.COMMISSIONS, DailiesCatalog.PUZZLER, DailiesCatalog.FETCHUR,
			DailiesCatalog.STARLYN, DailiesCatalog.HONEY_TREES, DailiesCatalog.PEST_TRAPS, DailiesCatalog.UBIK,
		)
		mod.saveAndApplyConfig(config)
		for (id in config.dailiesSelectedTasks) DailiesFeature.task(id)?.let(DailiesFeature::clearProgress)
		DailiesFeature.task(DailiesCatalog.PUZZLER)?.let { DailiesFeature.toggleComplete(it) }
		DailiesFeature.task(DailiesCatalog.FETCHUR)?.let { DailiesFeature.toggleComplete(it) }
		DailiesFeature.task(DailiesCatalog.COMMISSIONS)?.let { DailiesFeature.setProgress(it, 2) }
		return DailiesScreen(null, mod)
	}

	/** Commissions, the pickaxe cooldown and the pest timer at their default places (not the Dailies HUD, which shares the commissions' place). */
	private fun openHudEditor(): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.commissionsModuleEnabled = true
		config.commissionsHudEnabled = true
		config.pickaxeAbilityCooldownModuleEnabled = true
		config.pestTimerModuleEnabled = true
		config.pestTimerHudEnabled = true
		config.dailiesHudEnabled = false
		config.autoFairySoulsModuleEnabled = true
		config.hudElements = mutableMapOf()
		mod.saveAndApplyConfig(config)
		return XclipsenHudEditorScreen(null, mod)
	}

	/** The Sound Manager as `/xclipsen sounds` opens it, after an Enderman and two pitches of a note block were heard. */
	private fun openSounds(client: Minecraft): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.soundManagerModuleEnabled = true
		config.effectLevels = EffectLevels()
		mod.saveAndApplyConfig(config)
		client.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.ENDERMAN_TELEPORT, 1.0f, 1.0f))
		client.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 1.0f))
		client.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING.value(), 2.0f, 1.0f))
		return SoundManagerScreen(null, mod, recentFirst = true)
	}

	/** The Particle Manager as `/xclipsen particles` opens it, after a block broke and a few particles appeared. */
	private fun openParticles(client: Minecraft): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.particleManagerModuleEnabled = true
		config.effectLevels = EffectLevels()
		mod.saveAndApplyConfig(config)
		val level = checkNotNull(client.level) { "The particles need a world" }
		val at = checkNotNull(client.player).blockPosition()
		level.addDestroyBlockEffect(at, Blocks.STONE.defaultBlockState())
		level.addParticle(ParticleTypes.CRIT, at.x + 0.5, at.y + 1.0, at.z + 0.5, 0.0, 0.0, 0.0)
		level.addAlwaysVisibleParticle(ParticleTypes.CAMPFIRE_COSY_SMOKE, at.x + 0.5, at.y + 1.0, at.z + 0.5, 0.0, 0.05, 0.0)
		return ParticleManagerScreen(null, mod, recentFirst = true)
	}

	/** The Sound Manager with every Enderman sound at half volume in Default, no set yet and one active profile. */
	private fun openEffectSets(client: Minecraft): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.soundManagerModuleEnabled = true
		config.profilesModuleEnabled = true
		config.effectLevels = EffectLevels().also { it.sounds.groups[ENDERMAN] = 50 }
		config.effectSets = mutableListOf()
		config.activityProfiles = mutableListOf(ActivityProfile().also {
			it.id = "00000000-0000-4000-8000-000000000001"
			it.name = "Dungeons"
		})
		config.activeActivityProfileId = config.activityProfiles.single().id
		mod.saveAndApplyConfig(config)
		return SoundManagerScreen(null, mod)
	}

	// ── Scripts ─────────────────────────────────────────────────────────────

	private fun ScreenshotDriver.effectSetsTour() {
		clickFooter("Set: Default")
		if (view() != "SETS") throw AssertionError("The set button did not show the sets")
		clickChip("", "New set")
		parkAndCapture("set")

		// In the set only: every Enderman sound off, over Default's 50%.
		clickFooter("Set: Set 1")
		if (view() != "ALL") throw AssertionError("The set button did not go back to every sound")
		sub { (Reflect.get(it.screen, "list") as XclipsenNebulaList).searchField!!.value = "enderman teleport" }
		waitTicks(SETTLE_TICKS)
		clickRow(1)
		parkAndCapture("from-default")
		val slider = sub { it.panel().railBox("All Enderman sounds") }
		click(slider.left.toDouble(), slider.centerY)
		waitTicks(SETTLE_TICKS)
		parkAndCapture("muted-in-set")
		// Escape would only clear the search first.
		sub { (Reflect.get(it.screen, "list") as XclipsenNebulaList).searchField!!.value = "" }
		waitTicks(1)
		escapeToClickGui("SOUND_MANAGER")
		expectEndermanLevel("a set no profile uses", 50)

		// The set's own page chooses its profiles; Ctrl+Z takes that back.
		onClient { client -> client.gui.setScreen(SoundManagerScreen(null, mod())) }
		waitTicks(SETTLE_TICKS)
		clickFooter("Set: Default")
		clickRow(1)
		clickChip("Profiles", "Add")
		pressKey(InputConstants.KEY_DOWN)
		pressKey(InputConstants.KEY_RETURN)
		waitTicks(SETTLE_TICKS)
		parkAndCapture("set-profiles")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(SETTLE_TICKS)
		expectEndermanLevel("the set chosen for the active profile", 0)
		undo()
		expectEndermanLevel("that choice undone", 50)
		clickChip("", "Delete")
		undo()
		if (sub { it.panel().chipBox("", "Delete") }.right <= 0) throw AssertionError("Undo did not bring the set back")
		escapeToClickGui("SOUND_MANAGER")

		// The profile's screen, then the choice as its dropdown stores it.
		onClient { client ->
			val config = mod().config().copy()
			config.activityProfiles.single().effectSetId = config.effectSets.single().id
			mod().saveAndApplyConfig(config)
			client.gui.setScreen(ProfilesScreen(null, mod()))
		}
		waitTicks(SETTLE_TICKS)
		parkAndCapture("profile")
		expectEndermanLevel("the active profile's set", 0)
		escapeToClickGui("PROFILES")

		onClient {
			val config = mod().config().copy()
			config.activeActivityProfileId = ""
			mod().saveAndApplyConfig(config)
		}
		expectEndermanLevel("no active profile", 50)
		onClient {
			val config = mod().config().copy()
			config.activeActivityProfileId = config.activityProfiles.single().id
			config.effectSets.clear()
			mod().saveAndApplyConfig(config)
			if (mod().config().activityProfiles.single().effectSetId.isNotEmpty()) throw AssertionError("The profile kept its deleted set")
		}
		expectEndermanLevel("a deleted set", 50)
	}

	private fun ScreenshotDriver.expectEndermanLevel(what: String, expected: Int) {
		val percent = onClient { SoundManagerFeature.percent("$ENDERMAN.teleport", 1.0f) }
		if (percent != expected) throw AssertionError("With $what an Enderman teleports at $percent% instead of $expected%")
	}

	private fun ScreenshotDriver.particlesTour() {
		if (view() != "RECENT") throw AssertionError("The particles just seen did not open first")
		parkAndCapture("recent")
		sub { (Reflect.get(it.screen, "list") as XclipsenNebulaList).searchField!!.value = "campfire cosy" }
		waitTicks(1)
		clickRow(0)
		val slider = sub { it.panel().railBox("All Fire and smoke particles") }
		click(slider.left.toDouble(), slider.centerY)
		waitTicks(SETTLE_TICKS)
		sub { (Reflect.get(it.screen, "list") as XclipsenNebulaList).searchField!!.value = "" }
		waitTicks(SETTLE_TICKS)
		parkAndCapture("group-hidden")
		clickFooter("Changed")
		parkAndCapture("changed")
		clickFooter("Changed")
		if (view() != "ALL") throw AssertionError("Changed did not switch back to every particle")
		clickRow(0)
		parkAndCapture("all")

		escapeToClickGui("PARTICLE_MANAGER")
		val saved = onClient { mod().config().effectLevels.particles.groups.toMap() }
		if (saved != mapOf("fire" to 0)) throw AssertionError("The group's level was not saved: $saved")
		checkParticleCounts()
	}

	/** Adds particles through every path Minecraft has and counts what reaches the particle engine. */
	private fun ScreenshotDriver.checkParticleCounts() {
		for (percent in listOf(0, 100, 200)) {
			onClient {
				val config = mod().config().copy()
				config.effectLevels = EffectLevels()
				for (group in listOf("blocks", "combat", "explosions")) config.effectLevels.particles.groups[group] = percent
				mod().saveAndApplyConfig(config)
			}
			val copies = percent / 100
			expectParticles("a broken block at $percent%", 64 * copies) { client ->
				client.level!!.addDestroyBlockEffect(client.player!!.blockPosition(), Blocks.STONE.defaultBlockState())
			}
			expectParticles("a crit at $percent%", copies) { client ->
				client.level!!.addParticle(ParticleTypes.CRIT, client.player!!.x, client.player!!.y, client.player!!.z, 0.0, 0.0, 0.0)
			}
			expectParticles("a particle without a level at $percent%", 1) { client ->
				client.level!!.addParticle(ParticleTypes.HEART, client.player!!.x, client.player!!.y, client.player!!.z, 0.0, 0.0, 0.0)
			}
			// The rocket's sparks are made while the engine ticks; a hidden one must not crash the game.
			onClient { client ->
				val explosion = FireworkExplosion(FireworkExplosion.Shape.LARGE_BALL, IntList.of(0xFF8800), IntList.of(), true, true)
				client.level!!.createFireworks(client.player!!.x, client.player!!.y + 3, client.player!!.z, 0.0, 0.0, 0.0, listOf(explosion), false)
			}
			waitTicks(5)
		}
		onClient {
			val config = mod().config().copy()
			config.effectLevels = EffectLevels()
			mod().saveAndApplyConfig(config)
		}
	}

	private fun ScreenshotDriver.expectParticles(what: String, expected: Int, add: (Minecraft) -> Unit) = onClient { client ->
		val queue = Reflect.get(client.particleEngine, "particlesToAdd") as Collection<*>
		val before = queue.size
		add(client)
		val appeared = queue.size - before
		if (appeared != expected) throw AssertionError("$what made $appeared particles instead of $expected")
	}

	private fun ScreenshotDriver.soundsTour() {
		if (view() != "RECENT") throw AssertionError("The sounds just heard did not open first")
		clickChip("Own volume at", "2.00")
		// Until it was saved.
		waitTicks(15)
		clickChip("Pitch", shownRange())
		parkAndCapture("pitch")

		// The left end of the group's slider: every Note Block sound is off, the pitch range keeps its own level.
		val slider = sub { it.panel().railBox("All Note Block sounds") }
		click(slider.left.toDouble(), slider.centerY)
		waitTicks(SETTLE_TICKS)
		parkAndCapture("group-muted")

		clickFooter("Changed")
		if (view() != "CHANGED") throw AssertionError("Changed did not switch the list")
		parkAndCapture("changed")
		clickFooter("Changed")
		if (view() != "ALL") throw AssertionError("Changed did not switch back to every sound")
		clickRow(0)
		parkAndCapture("all")
		sub { (Reflect.get(it.screen, "list") as XclipsenNebulaList).searchField!!.value = "enderman" }
		waitTicks(SETTLE_TICKS)
		parkAndCapture("search")
		sub { (Reflect.get(it.screen, "list") as XclipsenNebulaList).searchField!!.value = "" }
		waitTicks(1)

		escapeToClickGui("SOUND_MANAGER")
		val saved = onClient { mod().config().effectLevels }
		if (saved.sounds.groups["minecraft:block.note_block"] != 0) throw AssertionError("The group's level was not saved: ${saved.sounds.groups}")
		if (saved.soundPitches.single().percent != 100) throw AssertionError("The pitch range did not keep its level")
		checkGains()
	}

	/** The only pitch range, which was saved right after it was added, as its chip shows it. */
	private fun ScreenshotDriver.shownRange(): String = onClient {
		val range = mod().config().effectLevels.soundPitches.single()
		"%.2f to %.2f".format(Locale.ROOT, range.from, range.to)
	}

	/** Plays a sound through the real engine and reads the gain OpenAL got; 200 % must also raise the source's cap. */
	private fun ScreenshotDriver.checkGains() {
		val id = SoundEvents.ENDER_DRAGON_GROWL.location()
		setSoundLevel(id.toString(), 200)
		val sound = SimpleSoundInstance(
			id, SoundSource.MASTER, 1.0f, 1.0f, SoundInstance.createUnseededRandom(), false, 0, SoundInstance.Attenuation.NONE, 0.0, 0.0, 0.0, true,
		)
		onClient { it.soundManager.play(sound) }
		waitTicks(2)
		expectGain(sound, 2.0f)
		setSoundLevel(id.toString(), 50)
		waitTicks(2)
		expectGain(sound, 0.5f)
		onClient { it.soundManager.stop(sound) }
		setSoundLevel(id.toString(), 0)
		val muted = onClient { it.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.ENDER_DRAGON_GROWL, 1.0f, 1.0f)) }
		if (muted != SoundEngine.PlayResult.NOT_STARTED) throw AssertionError("A sound at 0% still started: $muted")
		setSoundLevel(id.toString(), 100)
	}

	private fun ScreenshotDriver.setSoundLevel(id: String, percent: Int) = onClient {
		val config = mod().config().copy()
		config.effectLevels.sounds.entries[id] = percent
		mod().saveAndApplyConfig(config)
	}

	private fun ScreenshotDriver.expectGain(sound: SoundInstance, expected: Float) {
		val gains = CompletableFuture<Pair<Float, Float>>()
		onClient { client ->
			val engine = Reflect.get(client.soundManager, "soundEngine") ?: throw AssertionError("No sound engine")
			val handle = (Reflect.get(engine, "instanceToChannel") as Map<*, *>)[sound] as? ChannelAccess.ChannelHandle
				?: throw AssertionError("The sound is not playing (did the sound engine start? ALSOFT_DRIVERS=null gives it a silent device)")
			handle.execute { channel ->
				val source = Reflect.get(channel, "source") as Int
				gains.complete(AL10.alGetSourcef(source, AL10.AL_GAIN) to AL10.alGetSourcef(source, AL10.AL_MAX_GAIN))
			}
		}
		val (gain, cap) = gains.get(5, TimeUnit.SECONDS)
		if (abs(gain - expected) > 0.01f) throw AssertionError("The sound plays at gain $gain instead of $expected")
		if (cap < expected) throw AssertionError("The source is capped at $cap, below its gain $expected")
	}

	private fun ScreenshotDriver.espTour() {
		clickRow(GOBLINS_ROW)
		parkAndCapture("rule")

		clickChip("Islands", "Add")
		if (sub { Reflect.get(it.panelObject, "listRow") } == null) throw AssertionError("Add opened no list of islands")
		type("park")
		waitTicks(1)
		pressKey(InputConstants.KEY_RETURN)
		type("gar")
		waitTicks(1)
		pressKey(InputConstants.KEY_RETURN)
		waitTicks(1)
		if (sub { Reflect.get(it.panelObject, "listRow") } == null) throw AssertionError("The list of islands closed after a pick")
		parkAndCapture("islands")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		val islands = selectedRule().islands
		if (!islands.containsAll(listOf("THE_PARK", "GARDEN"))) throw AssertionError("The islands were not added: $islands")
		clickChip("Islands", "Garden")
		if ("GARDEN" in selectedRule().islands) throw AssertionError("Pressing a chosen island did not remove it")

		clickChip("", "Commission")
		clickChip("", "Event")
		clickChip("", "Sound")
		clickChip("", "Title")
		val more = sub { it.panel().revealRow("More") }
		click(more.centerX, more.centerY)
		waitTicks(SETTLE_TICKS)
		parkAndCapture("more")

		val color = sub { it.panel().revealRow("Color") }
		click(color.centerX, color.centerY)
		waitTicks(SETTLE_TICKS)
		if (sub { Reflect.get(it.panelObject, "colorRow") } == null) throw AssertionError("Clicking Color opened no colour picker")
		parkAndCapture("color-picker")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		if (sub { Reflect.get(it.panelObject, "colorRow") } != null) throw AssertionError("Escape did not close the colour picker")

		clickFooter("Delete")
		waitTicks(SETTLE_TICKS)
		if (espRules().any { it.shownName() == "Goblins" }) throw AssertionError("Delete did not delete the rule")
		parkAndCapture("deleted")
		undo()
		if (selectedRule().shownName() != "Goblins") throw AssertionError("Undo did not bring the rule back selected")

		clickRow(MINING_ROW)
		parkAndCapture("category")

		clickRow(GOBLINS_ROW)
		clickTopField()
		parkAndCapture("around")
		type("stone")
		waitTicks(SETTLE_TICKS)
		parkAndCapture("search")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(SETTLE_TICKS)
		if (field("finding") != false || selectedRule().shownName() != "Goblins") throw AssertionError("Escape did not lead back to the rule")

		clickTopField()
		type("crypt")
		waitTicks(SETTLE_TICKS)
		pressKey(InputConstants.KEY_RETURN)
		waitTicks(SETTLE_TICKS)
		val added = selectedRule()
		if (added.shownName() != "Crypt Ghoul" || added.name.isNotEmpty() || added.category != "Mining") throw AssertionError("Enter added ${added.shownName()} in ${added.category}")
		parkAndCapture("added")
		waitTicks(SAVE_TICKS)
		if (onClient { mod().config().espRules.none { it.id == added.id } }) throw AssertionError("The new rule was not saved on its own")

		espGestures()
		escapeToClickGui("CUSTOM_ESP")
	}

	/** Several rules marked, switched, moved and undone; a colour and a result dragged to their place. */
	private fun ScreenshotDriver.espGestures() {
		fun goblins() = rule("Goblins")
		clickRow(GOBLINS_ROW)
		val titanium = sub { it.listItemBox(GOBLINS_ROW + 1) }
		clickWith(InputConstants.MOD_CONTROL, titanium.centerX, titanium.centerY)
		waitTicks(SETTLE_TICKS)
		parkAndCapture("marked")
		click(titanium.left + CHECK_LEFT, titanium.centerY)
		waitTicks(SETTLE_TICKS)
		if (goblins().enabled || rule("Titanium").enabled) throw AssertionError("The checkbox did not switch both marked rules off")
		undo()
		if (!goblins().enabled || !rule("Titanium").enabled) throw AssertionError("Undo did not switch both rules on again")

		clickRow(GOBLINS_ROW)
		clickWith(InputConstants.MOD_CONTROL, titanium.centerX, titanium.centerY)
		val from = sub { it.listItemBox(GOBLINS_ROW) }
		val pests = sub { it.listItemBox(PESTS_ROW) }
		drag(from.centerX to from.centerY, from.centerX to pests.top - 1.0) { capture("drag") }
		waitTicks(SETTLE_TICKS)
		if (goblins().category != "Garden" || rule("Titanium").category != "Garden") throw AssertionError("The marked rules did not move to Garden")
		undo()
		if (goblins().category != "Mining") throw AssertionError("Undo did not move the rules back")

		val players = sub { it.listItemBox(PLAYERS_ROW) }
		val swatch = sub { Reflect.int(Reflect.get(it.screen, "list")!!, "swatchLeft") } + 4.0
		val color = goblins().colorHex
		drag(swatch to from.centerY, players.centerX to players.centerY) { capture("color-drag") }
		waitTicks(SETTLE_TICKS)
		if (rule("Players").colorHex != color || goblins().category != "Mining") throw AssertionError("The colour did not go to the other rule")
		undo()
		if (rule("Players").colorHex == color) throw AssertionError("Undo kept the colour")

		clickTopField()
		type("bat")
		waitTicks(SETTLE_TICKS)
		val area = sub { Reflect.get(it.screen, "canvasArea")!! }
		val resultX = Reflect.int(area, "left") + 40.0
		drag(resultX to Reflect.int(area, "top") + 20.0, pests.centerX to pests.top - 1.0) { capture("result-drag") }
		waitTicks(SETTLE_TICKS)
		if (rule("Bat").category != "Garden") throw AssertionError("The result did not land in Garden: ${rule("Bat").category}")
		if (field("finding") != true) throw AssertionError("Dropping a result closed the results")
		undo()
		if (espRules().any { it.shownName() == "Bat" }) throw AssertionError("Undo kept the dropped rule")
		click(resultX, Reflect.int(area, "top") + 20.0)
		waitTicks(SETTLE_TICKS)
		if (selectedRule().shownName() != "Bat") throw AssertionError("A click on the result added ${selectedRule().shownName()}")
		undo()
		waitTicks(SETTLE_TICKS)
	}

	private fun ScreenshotDriver.undo() {
		pressKeyWith(InputConstants.MOD_CONTROL, InputConstants.KEY_Z, 'z')
		waitTicks(SETTLE_TICKS)
	}

	@Suppress("UNCHECKED_CAST")
	private fun ScreenshotDriver.espRules(): List<EspRule> = sub { (Reflect.get(it.screen, "rules") as List<EspRule>).toList() }

	private fun ScreenshotDriver.rule(name: String): EspRule = espRules().firstOrNull { it.shownName() == name } ?: throw AssertionError("No rule $name")

	private fun ScreenshotDriver.espCompactTour() {
		clickTopField()
		waitTicks(LAYER_TICKS)
		parkAndCapture("around")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(LAYER_TICKS)
		if (field("detailOpen") == true) throw AssertionError("Escape did not close the results")
		compactDetail(TREASURE_ROW)
	}

	private fun ScreenshotDriver.selectedRule(): EspRule =
		sub { (Reflect.get(it.screen, "list") as XclipsenNebulaList).selected?.key as? EspRule } ?: throw AssertionError("No rule is selected")

	private fun ScreenshotDriver.clickTopField() {
		val box = sub {
			val field = Reflect.get(it.screen, "topField") as EditBox
			Box(field.x, field.y, field.x + field.width, field.y + field.height)
		}
		click(box.centerX, box.centerY)
		waitTicks(SETTLE_TICKS)
		if (field("finding") != true) throw AssertionError("The field on top opened no results")
	}

	/** Clicks the chip [chip] in the row labelled [row]; an empty label means the first row without one that has the chip. */
	private fun ScreenshotDriver.clickChip(row: String, chip: String) {
		val box = sub { it.panel().chipBox(row, chip) }
		click(box.centerX, box.centerY)
		waitTicks(SETTLE_TICKS)
	}

	/** Mobs that exist only in the client, so the scan around the player finds something. */
	private fun addMobs() {
		val client = Minecraft.getInstance()
		val level = client.level ?: return
		val player = client.player ?: return
		if (level.entitiesForRendering().any { it.customName?.string == "[Lv30] Crypt Ghoul 2,000/2,000❤" }) return
		for ((type, name, distance) in listOf(
			Triple(EntityTypes.ZOMBIE, "[Lv30] Crypt Ghoul 2,000/2,000❤", 4.0),
			Triple(EntityTypes.ZOMBIE, "[Lv30] Crypt Ghoul 2,000/2,000❤", 9.0),
			Triple(EntityTypes.PIG, null, 6.0),
			Triple(EntityTypes.SPIDER, "[Lv5] Splitter Spider 180/180❤", 12.0),
		)) {
			val mob = type.create(level, EntitySpawnReason.COMMAND) ?: continue
			// Far from the ids the server gives out.
			mob.setId(FIRST_MOB_ID + distance.toInt())
			mob.setPos(player.x + distance, player.y, player.z)
			name?.let { mob.customName = Component.literal(it) }
			level.addEntity(mob)
		}
	}

	private fun ScreenshotDriver.dailiesTour() {
		clickRow(HONEY_TREES_ROW)
		parkAndCapture("task")
		clickTab("Timer")
		clickChip("", "30m")
		val honey = DailiesCatalog.HONEY_TREES
		fun cooldown() = onClient { mod().config().dailiesCooldownOverrides[honey] }
		if (cooldown() != 30) throw AssertionError("The chip set the cooldown to ${cooldown()}")
		parkAndCapture("task-timer")
		undo()
		if (cooldown() != null) throw AssertionError("Undo left the cooldown at ${cooldown()}")

		val add = sub { it.toolBox("Create your own task") }
		click(add.centerX, add.centerY)
		waitTicks(SETTLE_TICKS)
		type("Feed the cat")
		clickChip("Comes back", "Cooldown")
		parkAndCapture("own-task")
		fun own() = onClient { mod().config().dailiesCustomTasks.map { it.name } }
		if (own() != listOf("Feed the cat")) throw AssertionError("The task was not named: ${own()}")
		clickFooter("Delete")
		if (own().isNotEmpty()) throw AssertionError("Delete left ${own()}")
		undo()
		if (own().size != 1) throw AssertionError("Undo did not bring the task back")
		clickFooter("Delete")

		clickFooter("Choose")
		if ((field("mode") as Enum<*>).name != "CHOOSE") throw AssertionError("Choose did not switch the mode")
		parkAndCapture("choose")
		clickRow(0)
		parkAndCapture("group")
		escapeToClickGui("DAILIES")
	}

	private fun ScreenshotDriver.compactDetail(row: Int) {
		if (field("compact") != true) throw AssertionError("The window is not compact; run this target at a larger GUI scale")
		clickRow(row)
		waitTicks(LAYER_TICKS)
		if (field("detailOpen") != true) throw AssertionError("Clicking a row opened no detail layer")
		parkAndCapture("detail")
	}

	/** The Spotify Lyrics card (module on, default settings) at its default place in the HUD editor; the sample song plays. */
	private fun openSpotifyLyricsEditor(): Screen {
		val mod = mod()
		val config = mod.config().copy()
		config.spotifyLyricsModuleEnabled = true
		config.spotifyLyricsVisibleLines = 5
		config.spotifyLyricsShowCover = true
		config.commissionsHudEnabled = false
		config.pestTimerHudEnabled = false
		config.dailiesHudEnabled = false
		config.hudElements = mutableMapOf()
		mod.saveAndApplyConfig(config)
		return XclipsenHudEditorScreen(null, mod)
	}

	private fun ScreenshotDriver.spotifyLyricsTour() {
		waitTicks(40)
		parkAndCapture("later")
		setSpotifyLyrics(visibleLines = 7, showCover = true)
		parkAndCapture("seven")
		setSpotifyLyrics(visibleLines = 3, showCover = false)
		parkAndCapture("three-nocover")
		// The next GUI scale and target start from the defaults again.
		setSpotifyLyrics(visibleLines = 5, showCover = true)
	}

	private fun ScreenshotDriver.setSpotifyLyrics(visibleLines: Int, showCover: Boolean) {
		onClient {
			val mod = mod()
			val config = mod.config().copy()
			config.spotifyLyricsVisibleLines = visibleLines
			config.spotifyLyricsShowCover = showCover
			mod.saveAndApplyConfig(config)
		}
		// The card morphs to the new height over 400 ms.
		waitTicks(12)
	}

	private fun ScreenshotDriver.hudEditorTour() {
		val element = PestTimerHudElement
		val box = elementBox(element)
		click(box.centerX, box.centerY)
		waitTicks(SETTLE_TICKS)
		if (field("selected") !== element) throw AssertionError("Clicking ${element.displayName} did not select it")
		parkAndCapture("selected")

		hover(box.centerX, box.centerY)
		repeat(3) {
			context.input.scroll(1.0)
			waitTicks(1)
		}
		val scale = onClient { element.editorPlacement(lastContext()).scale }
		if (scale < 1.25f) throw AssertionError("The wheel did not scale ${element.displayName} (scale $scale)")
		capture("scaled")

		val scaled = elementBox(element)
		hover(scaled.centerX, scaled.centerY)
		context.input.holdMouse(InputConstants.MOUSE_BUTTON_LEFT)
		waitTicks(1)
		repeat(4) {
			context.input.moveCursor(24.0, 16.0)
			waitTicks(1)
		}
		if (!onClient { element.isDragging }) throw AssertionError("Holding the mouse on ${element.displayName} started no drag")
		capture("dragging")
		context.input.releaseMouse(InputConstants.MOUSE_BUTTON_LEFT)
		waitTicks(SETTLE_TICKS)

		val moved = elementBox(element)
		click(moved.centerX, moved.centerY, InputConstants.MOUSE_BUTTON_RIGHT)
		waitTicks(SETTLE_TICKS)
		if (!menuOpen()) throw AssertionError("Right-clicking an element opened no menu")
		capture("menu")
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)

		resizeAtCorner(element)
		moveSeveral(element, CommissionsHudElement)

		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(1)
		escapeToClickGui("INTERFACE")
	}

	/** A window that is small for a while must move no element, neither on the screen nor in the config. */
	/** The bottom right corner makes [element] smaller, its top left corner stays, and Ctrl+Z takes it back. */
	private fun ScreenshotDriver.resizeAtCorner(element: XclipsenHudElement) {
		val before = elementBox(element)
		drag(before.right.toDouble() to before.bottom.toDouble(), before.right - 40.0 to before.bottom - 20.0) { capture("corner") }
		waitTicks(SETTLE_TICKS)
		val after = elementBox(element)
		if (after.right - after.left >= before.right - before.left) throw AssertionError("The corner did not scale ${element.displayName}: $before became $after")
		if (abs(after.left - before.left) > 1 || abs(after.top - before.top) > 1) throw AssertionError("Scaling at the corner moved ${element.displayName}: $before became $after")
		undo()
		if (elementBox(element) != before) throw AssertionError("Ctrl+Z did not take the scaling back: $before became ${elementBox(element)}")
	}

	/** Two marked elements move together, and one Ctrl+Z brings both back. */
	private fun ScreenshotDriver.moveSeveral(first: XclipsenHudElement, second: XclipsenHudElement) {
		val before = elementBoxes()
		val start = elementBox(first)
		val other = elementBox(second)
		click(start.centerX, start.centerY)
		clickWith(InputConstants.MOD_CONTROL, other.centerX, other.centerY)
		waitTicks(SETTLE_TICKS)
		parkAndCapture("marked")
		drag(start.centerX to start.centerY, start.centerX + 30 to start.centerY + 12) { capture("marked-drag") }
		waitTicks(SETTLE_TICKS)
		val after = elementBoxes()
		val moved = after.filter { (id, box) -> box != before.getValue(id) }.keys
		if (!moved.containsAll(listOf(first.id, second.id))) throw AssertionError("Two elements were marked, but only these moved: $moved")
		val way = after.getValue(first.id).left - start.left
		if (abs(after.getValue(second.id).left - other.left - way) > 1) throw AssertionError("The marked elements moved apart: $before became $after")
		undo()
		if (elementBoxes() != before) throw AssertionError("Ctrl+Z did not bring the elements back: $before became ${elementBoxes()}")
	}

	private fun ScreenshotDriver.hudResizeTour() {
		val dragged = PestTimerHudElement
		val start = elementBox(dragged)
		hover(start.centerX, start.centerY)
		context.input.holdMouse(InputConstants.MOUSE_BUTTON_LEFT)
		waitTicks(1)
		val (guiWidth, guiHeight) = onClient { it.window.guiScaledWidth to it.window.guiScaledHeight }
		hover(guiWidth - 60.0, guiHeight - 50.0)
		waitTicks(2)
		context.input.releaseMouse(InputConstants.MOUSE_BUTTON_LEFT)
		parkAndCapture("placed")

		val (windowWidth, windowHeight) = onClient { it.window.screenWidth to it.window.screenHeight }
		val shown = elementBoxes()
		val saved = savedHudPlaces()
		if (saved.keys != setOf(dragged.id)) throw AssertionError("Only ${dragged.id} was moved, but these are saved: ${saved.keys}")
		try {
			context.input.resizeWindow(windowWidth * 5 / 8, windowHeight * 3 / 4)
			waitTicks(SETTLE_TICKS)
			parkAndCapture("small")
			val small = elementBoxes().getValue(dragged.id)
			val (smallWidth, smallHeight) = onClient { it.window.guiScaledWidth to it.window.guiScaledHeight }
			val box = shown.getValue(dragged.id)
			if (abs((smallWidth - small.right) - (guiWidth - box.right)) > 1 || abs((smallHeight - small.bottom) - (guiHeight - box.bottom)) > 1) {
				throw AssertionError("${dragged.id} left the bottom right corner: $box on ${guiWidth}x$guiHeight, $small on ${smallWidth}x$smallHeight")
			}
		} finally {
			context.input.resizeWindow(windowWidth, windowHeight)
			waitTicks(SETTLE_TICKS)
		}
		parkAndCapture("restored")
		if (elementBoxes() != shown) throw AssertionError("The smaller window moved elements: $shown became ${elementBoxes()}")
		if (savedHudPlaces() != saved) throw AssertionError("The smaller window changed the config: $saved became ${savedHudPlaces()}")
	}

	private fun ScreenshotDriver.elementBoxes(): Map<String, Box> {
		val config = onClient { mod().config() }
		return XclipsenHudManager.elements.filter { it.isEnabled(config) }.associate { it.id to elementBox(it) }
	}

	private fun ScreenshotDriver.savedHudPlaces(): Map<String, List<Any?>> = onClient {
		mod().config().hudElements.mapValues { (_, place) -> listOf(place.x, place.y, place.scale, place.anchorX, place.anchorY) }
	}

	// ── Helpers ─────────────────────────────────────────────────────────────

	/** The on-screen box of [element] in the HUD editor, from the frame context the editor keeps. */
	private fun ScreenshotDriver.elementBox(element: XclipsenHudElement): Box = onClient {
		val placement = element.editorPlacement(lastContext())
		Box(
			placement.x.toInt(),
			placement.y.toInt(),
			(placement.x + element.width * placement.scale).toInt(),
			(placement.y + element.height * placement.scale).toInt(),
		)
	}

	private fun lastContext(): GuiGraphicsExtractor {
		val screen = Minecraft.getInstance().gui.screen() ?: throw AssertionError("No screen open")
		return Reflect.get(screen, "lastContext") as GuiGraphicsExtractor? ?: throw AssertionError("The HUD editor has drawn no frame yet")
	}

	private fun ScreenshotDriver.escapeToClickGui(section: String) {
		pressKey(InputConstants.KEY_ESCAPE)
		waitTicks(LAYER_TICKS)
		val back = onClient { client -> client.gui.screen() }
		if (back !is XclipsenNebulaScreen) throw AssertionError("Escape went to ${back?.javaClass?.name}, not the ClickGUI")
		val selected = onClient { (Reflect.get(back, "openSection") as Enum<*>?)?.name }
		if (selected != section) throw AssertionError("The ClickGUI opened on $selected, not on $section")
		parkAndCapture("back")
	}

	private fun ScreenshotDriver.clickRow(index: Int) {
		val row = sub { it.listItemBox(index) }
		click(row.centerX, row.centerY)
		waitTicks(SETTLE_TICKS)
	}

	/** Scrolls the form to its group [label]. */
	private fun ScreenshotDriver.clickTab(label: String) {
		sub { it.panel().revealGroup(label) }
		waitTicks(2)
	}

	private fun ScreenshotDriver.clickFooter(label: String) {
		val box = sub { it.footerBox(label) }
		click(box.centerX, box.centerY)
		waitTicks(SETTLE_TICKS)
	}

	private fun ScreenshotDriver.view(): String = sub { (Reflect.get(it.screen, "view") as Enum<*>).name }

	private fun ScreenshotDriver.field(name: String): Any? = sub { Reflect.get(it.screen, name) }

	private fun ScreenshotDriver.menuOpen(): Boolean = sub { Reflect.get(Reflect.get(it.screen, "contextMenu")!!, "isOpen") == true }

	private fun ScreenshotDriver.parkAndCapture(label: String) {
		context.input.setCursorPos(-1.0, -1.0)
		waitTicks(2)
		capture(label)
	}

	private fun <T> ScreenshotDriver.sub(block: (SubScreenProbe) -> T): T = onClient { client ->
		val screen = client.gui.screen() as? XclipsenNebulaSubScreen
			?: throw AssertionError("Expected a Nebula sub-screen, found ${client.gui.screen()?.javaClass?.name}")
		block(SubScreenProbe(screen))
	}
}
