package de.xclipsen.testmod

import de.xclipsen.ircbridge.XclipsenIrcBridgeClient
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.mobkill.MobKillingBot
import de.xclipsen.ircbridge.mobkill.MobKillingRule
import de.xclipsen.ircbridge.mobkill.MobTemplate
import net.minecraft.client.Minecraft

/** The mod's own Mob Killing, set up for the mobs of a [MobRun]. The mod calls it every tick and frame itself. */
internal object ModFighter : MobBot {
	/** `1`: a warp may take the mana kept for the melon at nearly full health. */
	private val WARPS = System.getenv("XCLIPSEN_SIM_HEAL_WARPS") == "1"

	override val isRunning: Boolean get() = MobKillingBot.isRunning

	override fun start(client: Minecraft): String? {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return "no config"
		config.mobKillingModuleEnabled = true
		config.mobKillingBreaksEnabled = false
		config.mobKillingWarpWithHealMana = WARPS
		config.mobKillingWeaponSlot = SkyblockItems.SWORD_SLOT + 1
		val inRift = TestWorld.world?.travel?.name == "rift"
		config.mobKillingHealSlot = if (inRift) SkyblockItems.MELON_SLOT + 1 else 0
		val tier = if (inRift) 0 else SlayerSimulation.TIER
		config.mobKillingSlayerEnabled = tier > 0
		config.mobKillingSlayerTier = maxOf(1, tier)
		config.mobKillingMinibossWeaponSlot = if (tier > 0) SkyblockItems.FALCHION_SLOT + 1 else 0
		config.mobKillingBossWeaponSlot = if (tier == 5) SkyblockItems.FALCHION_SLOT + 1 else 0
		config.mobKillingRules = rules(MobRun.kinds(if (inRift) "rift" else "hub"))
		return MobKillingBot.start(client)
	}

	/** As the player would have them: the vampires of the template, with its priorities, and the others by name. */
	private fun rules(kinds: List<MobKind>): MutableList<MobKillingRule> {
		val template = mutableListOf<MobKillingRule>().also(MobTemplate.RIFT_VAMPIRES::addTo)
		return kinds.map { kind -> template.firstOrNull { it.name == kind.label } ?: MobKillingRule.named(kind.label) }.toMutableList()
	}

	override fun stop(reason: String) = MobKillingBot.stop(reason, BotStopCause.USER)

	override fun statusLine(): String = MobKillingBot.statusLine()

	override val doing: String get() = MobKillingBot.doing
}
