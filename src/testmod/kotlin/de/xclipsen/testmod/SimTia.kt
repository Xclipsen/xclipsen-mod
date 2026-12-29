package de.xclipsen.testmod

import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.npc.villager.Villager
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level

/**
 * Tia the Fairy in the simulated Hub: a body with her name above it, and the menu in which [SimTiaTrade] takes the souls that wait, 5 a
 * click. Her place and the menu's title are the wiki's, the item and its line those of a public capture of September 2026; that she is a
 * villager, how her menu goes on after an exchange and what she says are assumed. Server thread.
 */
internal object SimTia {
	private class Body(level: Level) : Villager(EntityTypes.VILLAGER, level) {
		override fun shouldBeSaved() = false
	}

	private class Name(level: Level) : ArmorStand(EntityTypes.ARMOR_STAND, level) {
		init {
			isInvisible = true
			isNoGravity = true
			customName = Component.literal("§dTia the Fairy")
			isCustomNameVisible = true
			// setMarker is private: no hitbox, so that no click ends on the name.
			entityData.set(DATA_CLIENT_FLAGS, CLIENT_FLAG_MARKER.toByte())
		}

		override fun shouldBeSaved() = false
	}

	private var body: Body? = null
	private var name: Name? = null
	var trade: SimTiaTrade? = null
		private set
	private var talked = false
	private var lastClick = -1

	/** [waiting]: the souls found before the run that no exchange has taken yet. */
	fun start(waiting: Int) {
		trade = SimTiaTrade(waiting)
		talked = false
		lastClick = -1
	}

	fun clear() {
		listOfNotNull(body, name).forEach(Entity::discard)
		body = null
		name = null
		trade = null
	}

	/** She is there while the player is in the Hub and near. */
	fun tick(player: ServerPlayer) {
		if (trade == null) return
		val near = SimIslands.here?.island?.type == "HUB" && player.distanceToSqr(X, Y, Z) <= SEEN * SEEN
		if (near == (body != null)) return
		if (!near) {
			listOfNotNull(body, name).forEach(Entity::discard)
			body = null
			name = null
			return
		}
		val level = player.level()
		body = Body(level).also {
			it.isNoAi = true
			it.isSilent = true
			it.setPermanentlyInvulnerable(true)
			it.snapTo(X, Y, Z, 180.0f, 0.0f)
			level.addFreshEntity(it)
		}
		name = Name(level).also {
			it.snapTo(X, Y + NAME_UP, Z, 0.0f, 0.0f)
			level.addFreshEntity(it)
		}
	}

	/** A click on her: true when it was one. */
	fun onClick(player: ServerPlayer, entity: Entity): Boolean {
		if (entity !== body) return false
		val now = player.level().server.tickCount
		// One click may arrive as several packets of a tick.
		if (now == lastClick) return true
		lastClick = now
		InputLatency.submit(player, "Tia the Fairy", trace = false) { clicker, _ ->
			if (SimSettings.TIA_TALKS_FIRST.value && !talked) {
				talked = true
				log("CLICK: she only talks")
				clicker.sendSystemMessage(Component.literal("§e[NPC] §dTia the Fairy§f: §rHello! Bring me Fairy Souls and I will reward you."))
			} else {
				log("CLICK")
				SimFairySouls.later(clicker.level().server, SimSettings.SOUL_MENU_LAG.value, ::show)
			}
		}
		return true
	}

	private fun show(player: ServerPlayer) {
		val trade = trade ?: return
		val known = !SimSettings.TIA_FOREIGN_MENU.value
		log("MENU ${trade.waiting}/${SimTiaTrade.PRICE}")
		val lore = listOf("§7Trade §dFairy Souls §7for permanent stats.", "", "§7Fairy Souls: §e${trade.waiting}§7/§d${SimTiaTrade.PRICE}", "", if (trade.waiting >= SimTiaTrade.PRICE) "§eClick to exchange!" else "§cYou don't have enough Fairy Souls!")
		val items = mapOf(
			EXCHANGE to SimMenu.button(ItemStack(Items.PLAYER_HEAD), if (known) "§aExchange Fairy Souls" else "§aFairy Shop", lore),
			CLOSE to SimMenu.button(ItemStack(Items.BARRIER), "§cClose"),
		)
		SimMenu.open(player, if (known) "Fairy" else "Tia's Shop", ROWS, items) { clicker, slot ->
			// Not in here: the server is still at work on this menu's click.
			if (slot == CLOSE) SimFairySouls.later(clicker.level().server, 0) { it.closeContainer() }
			if (slot == EXCHANGE) exchange(clicker)
		}
	}

	private fun exchange(player: ServerPlayer) {
		val trade = trade ?: return
		val taken = trade.click()
		log("EXCHANGE ${if (taken) "5 souls" else "refused"}, ${trade.waiting} left")
		player.sendSystemMessage(Component.literal(if (taken) "§d§lFAIRY SOULS! §r§fTia took §d5 Fairy Souls§f!" else "§cYou don't have enough Fairy Souls!"))
		if (!taken) return
		val server = player.level().server
		if (SimSettings.TIA_MENU_CLOSES.value) SimFairySouls.later(server, 0) { it.closeContainer() } else SimFairySouls.later(server, SimSettings.SOUL_MENU_LAG.value, ::show)
	}

	private fun log(text: String) = TestWorld.LOGGER.info("[SimFairySouls] TIA {}", text)

	/** The wiki's place, since January 2026. */
	private const val X = 119.5
	private const val Y = 65.0
	private const val Z = 147.5
	private const val NAME_UP = 2.1
	private const val SEEN = 48.0
	private const val ROWS = 4
	private const val EXCHANGE = 13
	private const val CLOSE = 31
}

/** What Tia has taken: [waiting] souls found and not exchanged yet, 5 of them a click. Pure. */
class SimTiaTrade(waiting: Int) {
	var waiting = waiting
		private set
	var exchanged = 0
		private set
	var clicks = 0
		private set

	/** Clicks with fewer than 5 left: nothing on Hypixel, but the bot has to know better. */
	var vain = 0
		private set

	fun onFound() {
		waiting++
	}

	/** A click on the exchange; true when she took 5. */
	fun click(): Boolean {
		clicks++
		if (waiting < PRICE) {
			vain++
			return false
		}
		waiting -= PRICE
		exchanged += PRICE
		return true
	}

	fun report(): String = "tia: $exchanged souls exchanged with $clicks clicks, $vain of them with fewer than $PRICE left, $waiting left"

	/** [isDone]: the run came to its own end, so nothing may be left that she takes. */
	fun failures(isDone: Boolean): List<String> = buildList {
		if (vain > 0) add("$vain clicks at Tia with fewer than $PRICE souls left")
		if (isDone && waiting >= PRICE) add("$waiting souls still wait for Tia")
	}

	companion object {
		const val PRICE = 5

		/** What the exchanges so far must have left of the souls ever found. */
		fun left(inAll: Int): Int = inAll % PRICE
	}
}
