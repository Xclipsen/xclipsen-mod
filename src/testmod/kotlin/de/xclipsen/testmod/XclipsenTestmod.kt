package de.xclipsen.testmod

import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents
import net.fabricmc.fabric.api.event.Event
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.event.player.AttackBlockCallback
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.fabricmc.fabric.api.event.player.UseBlockCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import net.fabricmc.fabric.api.event.player.UseItemCallback
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level

/**
 * Server side of the dev testmod: a fake Hypixel SkyBlock server inside the `galatea_test` singleplayer world.
 * Every handler is a no-op in other worlds.
 */
class XclipsenTestmod : ModInitializer {
	private companion object {
		val TREE_HIT_PHASE: Identifier = Identifier.fromNamespaceAndPath("xclipsen_testmod", "tree_hits")
	}

	override fun onInitialize() {
		ServerLifecycleEvents.SERVER_STARTING.register { server -> TestWorld.onServerStarting(server) }
		ServerLifecycleEvents.SERVER_STARTED.register { server ->
			TestWorld.onServerStarted(server)
			// Settings first: the first lobby already rolls its Hideonleaf count from them.
			if (TestWorld.active) {
				SimSettings.load(server)
				SimSettings.applyLive(server)
			}
			HideonleafSimulation.onServerStarted(server)
			TreeSimulation.onServerStarted(server)
		}
		ServerLifecycleEvents.SERVER_STOPPED.register { _ ->
			if (TestWorld.active) LocationBridge.publish(null, "")
			HideonleafSimulation.onServerStopped()
			TreeSimulation.onServerStopped()
			AotvSimulation.reset()
			InputLatency.reset()
			SimSettings.onServerStopped()
			TestWorld.onServerStopped()
		}
		ServerTickEvents.END_SERVER_TICK.register { server ->
			HideonleafSimulation.tick(server)
			TreeSimulation.tick(server)
		}
		ServerEntityEvents.ENTITY_LOAD.register { entity, _ ->
			HideonleafSimulation.onEntityLoad(entity)
			TreeSimulation.onEntityLoad(entity)
		}
		ServerPlayConnectionEvents.JOIN.register { handler, _, _ -> HideonleafSimulation.onPlayerJoin(handler.player) }
		ServerPlayerEvents.AFTER_RESPAWN.register { _, newPlayer, alive -> SimPlayers.onRespawn(newPlayer, alive) }
		ServerLivingEntityEvents.ALLOW_DAMAGE.register { entity, source, _ -> SimPlayers.allowDamage(entity, source) }
		CommandRegistrationCallback.EVENT.register { dispatcher, _, _ -> TestCommands.register(dispatcher) }

		UseItemCallback.EVENT.register { player, level, hand -> useAspectOfTheVoid(player, level, hand) }
		// Right-clicking a block with the AOTV (a shovel) must teleport too and never make dirt paths.
		UseBlockCallback.EVENT.register { player, level, hand, _ -> useAspectOfTheVoid(player, level, hand) }
		UseEntityCallback.EVENT.register { player, level, _, entity, _ ->
			if (level.isClientSide() || !TestWorld.active || player !is ServerPlayer) return@register InteractionResult.PASS
			if (HideonleafSimulation.onBulletInteract(player, entity)) InteractionResult.SUCCESS else InteractionResult.PASS
		}
		// Hypixel also takes a left-click on the bullet as a deflect (same range/cone rules); nothing ever takes damage.
		AttackEntityCallback.EVENT.register { player, level, _, entity, _ ->
			if (level.isClientSide() || !TestWorld.active) return@register InteractionResult.PASS
			val tags = entity.entityTags()
			if (HideonleafSimulation.BULLET_TAG in tags && player is ServerPlayer) HideonleafSimulation.onUseClick(player)
			if (HideonleafSimulation.BULLET_TAG in tags || HideonleafSimulation.SHULKER_TAG in tags) InteractionResult.FAIL else InteractionResult.PASS
		}
		// Tree hits (START_DESTROY_BLOCK); creative and spectator players keep vanilla behaviour except on tree blocks,
		// which a vanilla break would corrupt (leaf distance updates, drops).
		// Own phase before the default one: client mods' listeners also run on the integrated server, and skyblock-api
		// (bundled with SkyBlockPv) answers FAIL there before the default-phase sim listener ever sees the hit.
		AttackBlockCallback.EVENT.addPhaseOrdering(TREE_HIT_PHASE, Event.DEFAULT_PHASE)
		AttackBlockCallback.EVENT.register(TREE_HIT_PHASE) { player, level, _, pos, _ ->
			if (level.isClientSide() || !TestWorld.active || player !is ServerPlayer) return@register InteractionResult.PASS
			if (player.isCreative || player.isSpectator) {
				return@register if (TreeSimulation.ownsBlock(pos)) InteractionResult.FAIL else InteractionResult.PASS
			}
			TreeSimulation.onAttackBlock(player, pos)
		}
	}

	private fun useAspectOfTheVoid(player: Player, level: Level, hand: InteractionHand): InteractionResult {
		if (level.isClientSide() || !TestWorld.active || player !is ServerPlayer) return InteractionResult.PASS
		val stack = player.getItemInHand(hand)
		if (SkyblockItems.skyblockId(stack) == SkyblockItems.SIM_MENU) {
			SimMenu.open(player)
			return InteractionResult.SUCCESS
		}
		if (SkyblockItems.skyblockId(stack) != SkyblockItems.ASPECT_OF_THE_VOID) {
			return if (hand == InteractionHand.MAIN_HAND && HideonleafSimulation.onUseClick(player)) InteractionResult.SUCCESS else InteractionResult.PASS
		}
		AotvSimulation.use(player, stack)
		return InteractionResult.SUCCESS
	}
}
