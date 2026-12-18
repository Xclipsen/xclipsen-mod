package de.xclipsen.testmod

import de.xclipsen.ircbridge.spotfarm.SpotFarmBot
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.Vec3

/** The farm bot as the `spotfarm` scenario drives it (`docs/spot-farming.md`, "Contracts between the parts"). */
interface FarmBotDriver {
	/** Starts the bot; null when it started, else why not. */
	fun start(client: Minecraft): String?

	fun stop(reason: String)

	val isRunning: Boolean

	fun statusLine(): String
}

/** The travel layer as the `travel` scenario drives it: one trip at a time to a feet position. */
interface TravelDriver {
	/** Starts a trip; null when it is under way, else why not. */
	fun start(client: Minecraft, player: LocalPlayer, target: Vec3, radius: Double, allowTeleports: Boolean, label: String): String?

	/** Every client tick while a trip is under way. */
	fun tick(client: Minecraft, player: LocalPlayer)

	fun cancel(reason: String)

	/** True while a trip is under way. */
	val active: Boolean

	/** Why the last trip failed; null while under way or after arriving. */
	val failure: String?

	val status: String
}

/** What the scenarios drive: the farm bot ([SpotFarmBotDriver]) and the shared travel layer ([TravelTripDriver]). */
object AutoTestHooks {
	private val farmBot: FarmBotDriver by lazy { SpotFarmBotDriver() }

	private val travel: TravelDriver by lazy { TravelTripDriver() }

	fun farmBot(): FarmBotDriver = farmBot

	fun travel(): TravelDriver = travel
}

/** The Spot Farming bot of the main mod. */
private class SpotFarmBotDriver : FarmBotDriver {
	override fun start(client: Minecraft): String? = SpotFarmBot.start(client)

	override fun stop(reason: String) = SpotFarmBot.stop(reason)

	override val isRunning: Boolean get() = SpotFarmBot.isRunning

	override fun statusLine(): String = SpotFarmBot.statusLine()
}
