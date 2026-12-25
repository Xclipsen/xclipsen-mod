package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult

/**
 * Pickaxe Cooldown's option "Block Abilities in Mineshaft": in a Glacite Mineshaft the player's right click with a
 * mining tool that has a right-click ability does nothing, so a near miss next to a Frozen Corpse no longer wastes the
 * ability. A click on a corpse goes through: vanilla sends only the entity interact for it, never an item use.
 */
object MineshaftAbilityBlock {
	private val ABILITY_LINE = Regex("""Ability:\s+(.+?)\s+RIGHT CLICK""")

	/** Since the game started; for the dev status only. */
	private var blockedClicks = 0
	private var lastBlocked = "none"

	/** Called for each right click vanilla is about to perform; true drops it before any packet is sent. */
	fun shouldBlockUse(client: Minecraft): Boolean {
		// A macro's own clicks are aimed and guarded by the macro.
		if (!isActive() || AutomationInput.active) return false
		val ability = client.player?.mainHandItem?.let(::rightClickAbility) ?: return false
		val hit = client.hitResult
		if (isOnCorpse(hit)) return false
		blockedClicks++
		lastBlocked = "$ability on ${describe(hit)}"
		return true
	}

	fun statusLine(): String {
		val client = Minecraft.getInstance()
		return "mineshaftBlock=${isActive()}, inMineshaft=${LocationTracker.isInMineshaft}, " +
			"heldAbility=${client.player?.mainHandItem?.let(::rightClickAbility) ?: "none"}, " +
			"crosshair=${describe(client.hitResult)}, onCorpse=${isOnCorpse(client.hitResult)}, " +
			"blocked=$blockedClicks, lastBlocked=$lastBlocked"
	}

	private fun isActive(): Boolean {
		val config = XclipsenIrcBridgeClient.instance?.config() ?: return false
		return config.pickaxeAbilityCooldownModuleEnabled && config.pickaxeAbilityBlockInMineshaftEnabled &&
			LocationTracker.isInMineshaft
	}

	private fun isOnCorpse(hit: HitResult?): Boolean =
		hit is EntityHitResult && FrozenCorpseDetector.isCorpseClick(hit.entity)

	private fun describe(hit: HitResult?): String = when (hit) {
		is EntityHitResult -> hit.entity.type.toShortString()
		is BlockHitResult -> if (hit.type == HitResult.Type.MISS) "air" else "block"
		else -> "air"
	}

	private fun rightClickAbility(stack: ItemStack): String? =
		stack.get(DataComponents.LORE)?.lines()?.let { lines -> rightClickAbility(lines.map { it.string }) }

	/** The right-click ability in the lore of a mining tool (a "Breaking Power" item), or null. */
	internal fun rightClickAbility(lore: List<String>): String? {
		if (lore.none { it.contains("Breaking Power") }) return null
		return lore.firstNotNullOfOrNull { line ->
			ABILITY_LINE.find(ChatFormatting.stripFormatting(line) ?: line)?.groupValues?.get(1)
		}
	}
}
