package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.AotvItems
import net.minecraft.ChatFormatting
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.CrossbowItem
import net.minecraft.world.item.ItemStack

/** What the fight slot may hold, and the health of the action bar. */
internal object HideonleafItems {
	var health = -1
		private set
	var maxHealth = -1
		private set
	private var healthAtMs = 0L

	/** Health / maximum from the last action bar (absorption can exceed 1), or -1 when unknown or stale. */
	fun healthFraction(): Double =
		if (health >= 0 && maxHealth > 0 && System.currentTimeMillis() - healthAtMs <= HEALTH_STALE_MS) health.toDouble() / maxHealth else -1.0

	fun onActionBar(message: Component) {
		HEALTH_PATTERN.find(message.string)?.let { found ->
			val value = found.groupValues[1].replace(",", "").toIntOrNull()
			val max = found.groupValues[2].replace(",", "").toIntOrNull()
			if (value != null && max != null) {
				health = value
				maxHealth = max
				healthAtMs = System.currentTimeMillis()
			}
		}
	}

	/**
	 * Why [stack] cannot return bullets from the fight slot, or null when it can. Bullets are returned with left clicks,
	 * so anything goes (an empty hand too) except the AOTV, a bow (a shortbow shoots on a left click) and an item with a
	 * left-click ability (every click would fire it). Right-click abilities no longer matter.
	 */
	fun fightItemProblem(stack: ItemStack): String? {
		val item = stack.item
		return when {
			AotvItems.isAotv(stack) -> "holds the Aspect of the Void (the bot never clicks bullets with it)"
			item is BowItem || item is CrossbowItem -> "holds a bow (a left click may shoot it)"
			hasLeftClickAbility(stack) -> "holds an item with a left-click ability (every bullet click would fire it)"
			else -> null
		}
	}

	/** SkyBlock ability lore ("Ability: ... LEFT CLICK"), or a shortbow ("Shortbow: Instantly shoots!"). */
	private fun hasLeftClickAbility(stack: ItemStack): Boolean {
		val lines = stack.get(DataComponents.LORE)?.lines() ?: return false
		return lines.any {
			val text = ChatFormatting.stripFormatting(it.string).orEmpty()
			text.contains(LEFT_CLICK_ABILITY) || text.startsWith(SHORTBOW)
		}
	}

	private val HEALTH_PATTERN = Regex("([\\d,]+)/([\\d,]+)❤")
	private const val LEFT_CLICK_ABILITY = "LEFT CLICK"
	private const val SHORTBOW = "Shortbow:"
	private const val HEALTH_STALE_MS = 4_000L
}
