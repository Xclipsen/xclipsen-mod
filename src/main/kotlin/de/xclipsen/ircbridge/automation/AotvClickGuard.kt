package de.xclipsen.ircbridge.automation

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult

/**
 * Crosshair checks for a bot's AOTV use clicks. [blocker] says whether a click may be queued now; [guard] goes with the
 * click ([AutomationInput.clickAotv]) and checks the fresh crosshair again when vanilla consumes it on the next tick. With
 * the AOTV in hand an entity hit becomes the block-only pick ([AotvNoInteract]), so a player or NPC standing in the way,
 * or one the player stands inside, no longer blocks the teleport; what still takes the click is an entity the pick keeps
 * and an interactable block ([WarpBlocks.useClickTaker]: an open fence gate the aim passes through closes instead of the
 * AOTV being used).
 */
internal class AotvClickGuard(
	/** Entities a click may pass over: the Hideonleaf bot's tiny target shulker, whose box may be in the way. */
	private val passes: (Entity) -> Boolean = { false },
	/** Why no click may be queued near the player right now (a Hideonleaf bullet close by), or null. */
	private val nearby: (LocalPlayer) -> String? = { null },
) {
	/** The entity under the crosshair result [hit] that a use click would interact with instead, or null. */
	fun crosshairEntity(hit: HitResult?): Entity? = (hit as? EntityHitResult)?.entity?.takeUnless(passes)

	/** The crosshair result an AOTV click acts on ([AotvNoInteract.effectiveHit]). */
	fun effectiveHit(hit: HitResult?): HitResult? = AotvNoInteract.effectiveHit(hit, Minecraft.getInstance().player)

	/** Check of the fresh crosshair when vanilla consumes the click: what would take it instead, or null. */
	val guard: (HitResult?) -> String? = { raw ->
		val hit = effectiveHit(raw)
		crosshairEntity(hit)?.let { "AOTV held and ${entityName(it)} ${it.id} under the crosshair" }
			?: WarpBlocks.useClickTaker(Minecraft.getInstance().level, hit)?.let { "AOTV held and interactable $it under the crosshair" }
	}

	/** Why an AOTV click of [player] must wait now ("AOTV held and …"), or null when it may be queued. */
	fun blocker(client: Minecraft, player: LocalPlayer): String? {
		val hit = effectiveHit(client.hitResult)
		val onEntity = crosshairEntity(hit)
		if (onEntity != null) return "AOTV held and ${entityName(onEntity)} ${onEntity.id} under the crosshair"
		val onBlock = WarpBlocks.useClickTaker(client.level, hit)
		if (onBlock != null) return "AOTV held and interactable $onBlock under the crosshair would take the click"
		return nearby(player)?.let { "AOTV held and $it" }
	}

	private fun entityName(entity: Entity): String = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).path
}
