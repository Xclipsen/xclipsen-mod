package de.xclipsen.ircbridge.effects

import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import net.minecraft.client.gui.screens.Screen

/** The Particle Manager's editor: every particle of the game and its mods, and the two kinds of block splinters. */
class ParticleManagerScreen(
	parent: Screen?,
	mod: XclipsenIrcBridgeClient,
	recentFirst: Boolean = false,
) : EffectLevelsScreen(parent, mod, ConfigSection.PARTICLE_MANAGER, ParticleIndex) {
	init {
		start(recentFirst)
	}

	override fun mapOf(levels: EffectLevels): LevelMap = levels.particles

	override fun recent(): List<Pair<String, String>> {
		val now = System.currentTimeMillis()
		return ParticleManagerFeature.recentParticles().map { it.id to "${ageText(now - it.lastSeenAt)} · seen ${if (it.seen == 1L) "once" else "${it.seen} times"}" }
	}
}

private object ParticleIndex : EffectIndex {
	override val noun = "particles"
	override val levelLabel = "Amount"

	override fun ids(): Collection<String> = ParticleManagerFeature.ids()

	override fun groupOf(id: String): String = ParticleGroups.groupOf(id)

	override fun groupTitle(group: String): String = ParticleGroups.groupTitle(group)

	override fun title(id: String): String = ParticleGroups.title(id)

	override fun fullTitle(id: String): String = ParticleGroups.title(id)

	override fun detail(id: String): String = when (id) {
		ParticleGroups.BLOCK_HIT -> "the splinters of any block while you mine it"
		ParticleGroups.BLOCK_BREAK -> "the cloud of any block that breaks"
		else -> super.detail(id)
	}
}
