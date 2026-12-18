package de.xclipsen.testmod

import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.fabricmc.fabric.api.event.player.UseBlockCallback
import net.fabricmc.fabric.api.event.player.UseEntityCallback
import net.fabricmc.fabric.api.event.player.UseItemCallback
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level

/**
 * Server side of the dev testmod: a fake Hypixel SkyBlock server inside the `galatea_test` or `hub_test` singleplayer
 * world ([TestWorld]). Every handler is a no-op in other worlds.
 */
class XclipsenTestmod : ModInitializer {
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
			MobSimulation.onServerStarted(server)
			SlayerSimulation.onServerStarted(server)
			SimSidebar.onServerStarted(server)
		}
		// Before the final save: the world (and a template made from it) keeps no ghouls, board or forced chunks.
		ServerLifecycleEvents.SERVER_STOPPING.register { server ->
			MobSimulation.onServerStopping(server)
			SlayerSimulation.onServerStopping(server)
			SimSidebar.onServerStopping(server)
		}
		ServerLifecycleEvents.SERVER_STOPPED.register { _ ->
			if (TestWorld.active) LocationBridge.publish(null, "")
			HideonleafSimulation.onServerStopped()
			MobSimulation.onServerStopped()
			SlayerSimulation.onServerStopped()
			SimSidebar.onServerStopped()
			AotvSimulation.reset()
			InputLatency.reset()
			SimPlayers.reset()
			SimSettings.onServerStopped()
			TestWorld.onServerStopped()
		}
		ServerTickEvents.END_SERVER_TICK.register { server ->
			HideonleafSimulation.tick(server)
			MobSimulation.tick(server)
			SlayerSimulation.tick(server)
			SimSidebar.tick(server)
		}
		ServerEntityEvents.ENTITY_LOAD.register { entity, _ ->
			HideonleafSimulation.onEntityLoad(entity)
			MobSimulation.onEntityLoad(entity)
			SlayerSimulation.onEntityLoad(entity)
		}
		ServerPlayConnectionEvents.JOIN.register { handler, _, _ -> HideonleafSimulation.onPlayerJoin(handler.player) }
		ServerPlayerEvents.AFTER_RESPAWN.register { _, newPlayer, alive -> SimPlayers.onRespawn(newPlayer, alive) }
		ServerLivingEntityEvents.ALLOW_DAMAGE.register { entity, source, amount ->
			SimPlayers.allowDamage(entity, source).also { if (it) MobSimulation.onAllowedDamage(entity, source, amount) }
		}
		ServerLivingEntityEvents.AFTER_DAMAGE.register { entity, source, _, _, _ -> MobSimulation.onDamaged(entity, source) }
		ServerLivingEntityEvents.AFTER_DEATH.register { entity, source ->
			MobSimulation.onDeath(entity, source)
			SlayerSimulation.onDeath(entity, source)
		}
		CommandRegistrationCallback.EVENT.register { dispatcher, _, _ ->
			TestCommands.register(dispatcher)
			SlayerSimulation.register(dispatcher)
		}

		UseItemCallback.EVENT.register { player, level, hand -> useAspectOfTheVoid(player, level, hand) }
		// Right-clicking a block with the AOTV (a shovel) must teleport too and never make dirt paths.
		UseBlockCallback.EVENT.register { player, level, hand, _ -> useAspectOfTheVoid(player, level, hand) }
		UseEntityCallback.EVENT.register { player, level, _, entity, _ ->
			if (level.isClientSide() || !TestWorld.active || player !is ServerPlayer) return@register InteractionResult.PASS
			if (SimSettings.RIGHT_CLICK_DEFLECTS.value && HideonleafSimulation.onBulletInteract(player, entity)) InteractionResult.SUCCESS else InteractionResult.PASS
		}
		// Hypixel takes a left click on the bullet as a deflect (same range/cone rules); a left click on the shulker only
		// with shulkerHitDeflects. Nothing ever takes damage.
		AttackEntityCallback.EVENT.register { player, level, _, entity, _ ->
			if (level.isClientSide() || !TestWorld.active) return@register InteractionResult.PASS
			if (player is ServerPlayer) SlayerSimulation.onAttack(player, entity)
			val tags = entity.entityTags()
			if (HideonleafSimulation.BULLET_TAG in tags && player is ServerPlayer) HideonleafSimulation.onUseClick(player)
			if (HideonleafSimulation.SHULKER_TAG in tags && player is ServerPlayer && SimSettings.SHULKER_HIT_DEFLECTS.value) {
				HideonleafSimulation.onUseClick(player)
			}
			if (HideonleafSimulation.BULLET_TAG in tags || HideonleafSimulation.SHULKER_TAG in tags) InteractionResult.FAIL else InteractionResult.PASS
		}
	}

	private fun useAspectOfTheVoid(player: Player, level: Level, hand: InteractionHand): InteractionResult {
		if (level.isClientSide() || !TestWorld.active || player !is ServerPlayer) return InteractionResult.PASS
		val stack = player.getItemInHand(hand)
		if (SkyblockItems.skyblockId(stack) != SkyblockItems.ASPECT_OF_THE_VOID) {
			val deflects = SimSettings.RIGHT_CLICK_DEFLECTS.value && hand == InteractionHand.MAIN_HAND && HideonleafSimulation.onUseClick(player)
			return if (deflects) InteractionResult.SUCCESS else InteractionResult.PASS
		}
		AotvSimulation.use(player, stack)
		return InteractionResult.SUCCESS
	}
}
