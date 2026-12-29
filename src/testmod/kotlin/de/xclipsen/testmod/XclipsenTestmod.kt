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
 * Server side of the dev testmod: a fake Hypixel SkyBlock server inside the `galatea_test` (Hideonleaf),
 * `dwarven_test` (mining) and `travel_<island>` (travel, mobs) singleplayer worlds. Every handler is a no-op in other worlds.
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
			MiningSimulation.onServerStarted(server)
		}
		ServerLifecycleEvents.SERVER_STOPPING.register { server ->
			MiningSimulation.onServerStopping(server)
			SimPickobulus.restoreAll(server)
			MobSimulation.stop(server)
			SimFairySouls.stop(server)
		}
		ServerLifecycleEvents.SERVER_STOPPED.register { _ ->
			if (TestWorld.active) LocationBridge.publish(null, "")
			HideonleafSimulation.onServerStopped()
			MiningSimulation.onServerStopped()
			SimPickaxeAbility.reset()
			AotvSimulation.reset()
			TravelSimulation.reset()
			SimDivan.reset()
			SimFairySouls.reset()
			MobSimulation.reset()
			SimPlayers.reset()
			InputLatency.reset()
			SimSettings.onServerStopped()
			TestWorld.onServerStopped()
		}
		ServerTickEvents.END_SERVER_TICK.register { server ->
			HideonleafSimulation.tick(server)
			MiningSimulation.tick(server)
			SimPickobulus.tick(server)
			SimPickaxeAbility.tick(server)
			SimPlayers.tickAttributes(server)
			TravelSimulation.tick(server)
			SimDivan.tick(server)
			SimFairySouls.tick(server)
			MobSimulation.tick(server)
		}
		ServerEntityEvents.ENTITY_LOAD.register { entity, _ -> HideonleafSimulation.onEntityLoad(entity) }
		ServerPlayConnectionEvents.JOIN.register { handler, _, _ ->
			HideonleafSimulation.onPlayerJoin(handler.player)
			MiningSimulation.onPlayerJoin(handler.player)
			TravelSimulation.onPlayerJoin(handler.player)
		}
		ServerPlayConnectionEvents.DISCONNECT.register { handler, _ -> MiningSimulation.onPlayerLeave(handler.player) }
		ServerPlayerEvents.AFTER_RESPAWN.register { _, newPlayer, alive -> SimPlayers.onRespawn(newPlayer, alive) }
		ServerLivingEntityEvents.ALLOW_DAMAGE.register { entity, source, _ -> SimPlayers.allowDamage(entity, source) }
		ServerLivingEntityEvents.AFTER_DAMAGE.register { entity, source, _, _, _ -> if (entity is ServerPlayer) MobSimulation.onDamage(entity, source) }
		ServerLivingEntityEvents.ALLOW_DEATH.register { entity, _, _ -> entity !is ServerPlayer || TravelSimulation.allowDeath(entity) }
		CommandRegistrationCallback.EVENT.register { dispatcher, _, _ ->
			TestCommands.register(dispatcher)
			SlayerSimulation.register(dispatcher)
		}

		UseItemCallback.EVENT.register { player, level, hand -> useAspectOfTheVoid(player, level, hand) }
		// Right-clicking a block with the AOTV (a shovel) must teleport too and never make dirt paths.
		UseBlockCallback.EVENT.register { player, level, hand, hit ->
			if (player is ServerPlayer && SimDivan.onUseBlock(player, hit.blockPos)) InteractionResult.SUCCESS else useAspectOfTheVoid(player, level, hand)
		}
		UseEntityCallback.EVENT.register { player, level, _, entity, _ ->
			if (level.isClientSide() || !TestWorld.active || player !is ServerPlayer) return@register InteractionResult.PASS
			if (SimDivan.onUseEntity(player, entity) || SimFairySouls.onClick(player, entity) || SimTia.onClick(player, entity)) return@register InteractionResult.SUCCESS
			if (SimSettings.RIGHT_CLICK_DEFLECTS.value && HideonleafSimulation.onBulletInteract(player, entity)) InteractionResult.SUCCESS else InteractionResult.PASS
		}
		// Hypixel takes a left click on the bullet as a deflect (same range/cone rules); a left click on the shulker only
		// with shulkerHitDeflects. Nothing ever takes damage.
		AttackEntityCallback.EVENT.register { player, level, _, entity, _ ->
			if (level.isClientSide() || !TestWorld.active) return@register InteractionResult.PASS
			if (entity is SimMob && player is ServerPlayer) {
				MobSimulation.onAttack(player, entity)
				return@register InteractionResult.FAIL
			}
			if (player is ServerPlayer && SimFairySouls.onClick(player, entity)) return@register InteractionResult.FAIL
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
		// One right click with the drill arrives as a use on the block and a use of the item; the ability takes it once.
		if (hand == InteractionHand.MAIN_HAND && SimPickaxeAbility.onUse(player)) return InteractionResult.SUCCESS
		val stack = player.getItemInHand(hand)
		if (MobSimulation.onUse(player, stack)) return InteractionResult.SUCCESS
		if (SkyblockItems.skyblockId(stack) != SkyblockItems.ASPECT_OF_THE_VOID) {
			val deflects = SimSettings.RIGHT_CLICK_DEFLECTS.value && hand == InteractionHand.MAIN_HAND && HideonleafSimulation.onUseClick(player)
			return if (deflects) InteractionResult.SUCCESS else InteractionResult.PASS
		}
		AotvSimulation.use(player, stack)
		return InteractionResult.SUCCESS
	}
}
