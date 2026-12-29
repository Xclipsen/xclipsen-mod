package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.NamedNpc
import de.xclipsen.ircbridge.automation.safety.BotChat
import de.xclipsen.ircbridge.automation.travel.TravelGoal
import de.xclipsen.ircbridge.automation.travel.Traveler
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity

/** [TiaBody] in the game: her place by the wiki, she herself by the name above her. Client thread. */
internal class TiaInGame(walk: WalkBody, private val traveler: Traveler, override val exchange: TiaExchange) : TiaBody, WalkBody by walk {
	private var tia: Entity? = null

	override fun goToTia() {
		val place = TiaVisit.PLACE.place ?: return
		traveler.goTo(TravelGoal.Near(place.x, place.y, place.z, NEAR_RADIUS), NAME)
	}

	override val seesTia: Boolean get() = find() != null

	override fun goToTiaStand(without: Set<Long>): Boolean {
		val client = Minecraft.getInstance()
		val level = client.level ?: return false
		val player = client.player ?: return false
		val entity = find() ?: return false
		val cells = EtherwarpRays.levelCells(level)
		val sight = EntityClick.sight(level, player)
		val stands = SoulStands.find(cells, sight, entity.boundingBox, without).ifEmpty { SoulStands.find(cells, sight, entity.boundingBox, without, clear = false) }
		if (stands.isEmpty()) return false
		traveler.goTo(TravelGoal.AnyOf(stands), NAME)
		return true
	}

	override fun clickTia(): SoulBody.Click = EntityClick.tick(Minecraft.getInstance(), find() ?: return SoulBody.Click.NO_STAND)

	private fun find(): Entity? {
		val level = Minecraft.getInstance().level ?: return null
		tia?.takeIf { it.isAlive && level.getEntity(it.id) === it }?.let { return it }
		return NamedNpc.find(level) { BotChat.plain(it) == NAME }.also { tia = it }
	}

	private companion object {
		const val NAME = "Tia the Fairy"
		const val NEAR_RADIUS = 3.0
	}
}
