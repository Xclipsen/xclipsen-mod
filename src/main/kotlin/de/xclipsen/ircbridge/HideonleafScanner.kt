package de.xclipsen.ircbridge

import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import net.fabricmc.fabric.api.client.command.v2.ClientCommands as ClientCommandManager
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.ShulkerBullet
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * Dev diagnostics for the Hideonleaf bot and the Galatea simulator: `/xclipsen dev hideonleaf scan [radius]` logs
 * every shulker, shulker bullet and the entities stacked around them once; `/xclipsen dev hideonleaf record [seconds]`
 * traces the player, nearby shulker peeks and every bullet tick by tick so fight timings and bullet speeds can be
 * measured on Hypixel. Everything goes to latest.log with the prefixes `[HLSCAN]` and `[HLREC t=…]`.
 */
object HideonleafScanner {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf_scan")

	private const val DEFAULT_RADIUS = 256
	private const val MIN_RADIUS = 8
	private const val MAX_RADIUS = 512
	private const val DEFAULT_RECORD_SECONDS = 30
	private const val MAX_RECORD_SECONDS = 120
	private const val COMPANION_RADIUS = 3.0
	private const val RECORD_SHULKER_RADIUS = 24.0
	private const val RECORD_BULLET_RADIUS = 48.0
	private const val RECORD_PLAYER_INTERVAL = 5

	private var recordTicksLeft = 0
	private var recordTick = 0
	private val lastPeek = HashMap<Int, Float>()
	private val knownBullets = HashSet<Int>()

	fun devCommand(requireDevMode: (CommandContext<FabricClientCommandSource>) -> Boolean): LiteralArgumentBuilder<FabricClientCommandSource> =
		ClientCommandManager.literal("hideonleaf")
			.then(
				ClientCommandManager.literal("scan")
					.executes { context -> if (requireDevMode(context)) scan(context, DEFAULT_RADIUS) else 0 }
					.then(
						ClientCommandManager.argument("radius", IntegerArgumentType.integer(MIN_RADIUS, MAX_RADIUS))
							.executes { context ->
								if (requireDevMode(context)) scan(context, IntegerArgumentType.getInteger(context, "radius")) else 0
							},
					),
			)
			.then(
				ClientCommandManager.literal("record")
					.executes { context -> if (requireDevMode(context)) startRecording(context, DEFAULT_RECORD_SECONDS) else 0 }
					.then(
						ClientCommandManager.literal("stop").executes { context ->
							if (!requireDevMode(context)) 0 else {
								stopRecording("stopped by command")
								context.source.sendFeedback(Component.literal("Hideonleaf recording stopped."))
								1
							}
						},
					)
					.then(
						ClientCommandManager.argument("seconds", IntegerArgumentType.integer(1, MAX_RECORD_SECONDS))
							.executes { context ->
								if (requireDevMode(context)) startRecording(context, IntegerArgumentType.getInteger(context, "seconds")) else 0
							},
					),
			)

	// ── One-shot scan ───────────────────────────────────────────────────

	private fun scan(context: CommandContext<FabricClientCommandSource>, radius: Int): Int {
		val client = Minecraft.getInstance()
		val level = client.level
		val player = client.player
		if (level == null || player == null) {
			context.source.sendError(Component.literal("Hideonleaf scan requires an active world."))
			return 0
		}
		val maxSqr = radius.toDouble() * radius
		val entities = level.entitiesForRendering().filter { it.distanceToSqr(player) <= maxSqr }
		val shulkers = entities.filterIsInstance<Shulker>().sortedBy { it.distanceToSqr(player) }
		val beyond = level.entitiesForRendering().count { it is Shulker && it.distanceToSqr(player) > maxSqr }
		val bullets = entities.filterIsInstance<ShulkerBullet>().sortedBy { it.distanceToSqr(player) }

		LOGGER.info(
			"[HLSCAN] scan radius {}: {} shulkers, {} bullets | player feet {} eye {} yaw {} pitch {} onGround {} | island {} ({}) server {}",
			radius, shulkers.size, bullets.size, vec(player.position()), vec(player.eyePosition), f1(player.yRot), f1(player.xRot),
			player.onGround(), LocationTracker.currentIsland ?: "?", LocationTracker.currentIslandSource, LocationTracker.currentServerName.ifEmpty { "?" },
		)
		for ((index, shulker) in shulkers.withIndex()) {
			LOGGER.info("[HLSCAN] shulker #{} {}", index + 1, describeShulker(level, shulker, player.position()))
			val companions = entities.filter {
				it !== shulker && it !is Player && it.position().distanceTo(shulker.position()) <= COMPANION_RADIUS
			}
			for (companion in companions.sortedBy { it.position().distanceToSqr(shulker.position()) }) {
				LOGGER.info(
					"[HLSCAN]   near #{} ({} from it): {}",
					index + 1, f2(companion.position().distanceTo(shulker.position())), describeEntity(companion),
				)
			}
		}
		for (bullet in bullets) {
			LOGGER.info("[HLSCAN] bullet {} | eye distance {}", describeEntity(bullet), f2(bullet.boundingBox.center.distanceTo(player.eyePosition)))
		}

		val beyondText = if (beyond > 0) ", $beyond more beyond the radius" else ""
		context.source.sendFeedback(Component.literal("§b[Hideonleaf Scan] §f${shulkers.size} shulkers, ${bullets.size} bullets within $radius blocks$beyondText (details in latest.log, [HLSCAN])."))
		for ((index, shulker) in shulkers.take(8).withIndex()) {
			context.source.sendFeedback(
				Component.literal(
					"§7#${index + 1} §f${f1(shulker.x)}, ${f1(shulker.y)}, ${f1(shulker.z)} §7d=${f1(shulker.distanceTo(player).toDouble())} " +
						"peek=${f2(shulker.getClientPeekAmount(1f).toDouble())} size=${f2(shulker.bbWidth.toDouble())}",
				),
			)
		}
		return 1
	}

	private fun describeShulker(level: ClientLevel, shulker: Shulker, from: Vec3): String {
		val box = shulker.boundingBox
		val feet = shulker.blockPosition()
		return "id ${shulker.id} uuid ${shulker.uuid} pos ${vec(shulker.position())} d=${f2(shulker.position().distanceTo(from))} " +
			"box ${vec(Vec3(box.minX, box.minY, box.minZ))}..${vec(Vec3(box.maxX, box.maxY, box.maxZ))} " +
			"size ${f2(shulker.bbWidth.toDouble())}x${f2(shulker.bbHeight.toDouble())} scale ${f2(attributeScale(shulker))} " +
			"peek ${f2(shulker.getClientPeekAmount(1f).toDouble())} attach ${shulker.attachFace} color ${shulker.color ?: "default"} " +
			"invisible ${shulker.isInvisible} glowing ${shulker.isCurrentlyGlowing} name ${nameOf(shulker)} " +
			"vehicle ${shulker.vehicle?.let { typeId(it) } ?: "-"} passengers ${shulker.passengers.size} " +
			"block at ${blockText(level, feet)} below ${blockText(level, feet.below())} above ${blockText(level, feet.above())}"
	}

	private fun describeEntity(entity: Entity): String {
		val base = "${typeId(entity)} id ${entity.id} pos ${vec(entity.position())} motion ${vec(entity.deltaMovement)} " +
			"size ${f2(entity.bbWidth.toDouble())}x${f2(entity.bbHeight.toDouble())} invisible ${entity.isInvisible} name ${nameOf(entity)}"
		val extra = when (entity) {
			is ArmorStand -> " marker ${entity.isMarker} small ${entity.isSmall} head ${stackText(entity.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD))}"
			is Display.TextDisplay -> " text ${entity.textRenderState()?.text()?.string?.let(::clean) ?: "?"}"
			is Display.BlockDisplay -> " block ${entity.blockRenderState()?.blockState()?.let { BuiltInRegistries.BLOCK.getKey(it.block).toString() } ?: "?"}"
			is Display.ItemDisplay -> " item ${stackText(entity.getSlot(Entity.CONTENTS_SLOT_INDEX)?.get() ?: ItemStack.EMPTY)}"
			is LivingEntity -> " scale ${f2(attributeScale(entity))}"
			else -> ""
		}
		return base + extra
	}

	// ── Tick recording ──────────────────────────────────────────────────

	private fun startRecording(context: CommandContext<FabricClientCommandSource>, seconds: Int): Int {
		if (Minecraft.getInstance().level == null) {
			context.source.sendError(Component.literal("Hideonleaf recording requires an active world."))
			return 0
		}
		recordTicksLeft = seconds * 20
		recordTick = 0
		lastPeek.clear()
		knownBullets.clear()
		LOGGER.info("[HLREC t=0] recording started for {} s", seconds)
		context.source.sendFeedback(Component.literal("§b[Hideonleaf Scan] §frecording for $seconds s ([HLREC] in latest.log). /xclipsen dev hideonleaf record stop ends it."))
		return 1
	}

	private fun stopRecording(reason: String) {
		if (recordTicksLeft <= 0) return
		recordTicksLeft = 0
		lastPeek.clear()
		knownBullets.clear()
		LOGGER.info("[HLREC t={}] recording ended: {}", recordTick, reason)
	}

	/** Called once per client end tick; does nothing unless a recording runs. */
	fun onEndTick(client: Minecraft) {
		if (recordTicksLeft <= 0) return
		val level = client.level
		val player = client.player
		if (level == null || player == null) {
			stopRecording("world left")
			return
		}
		recordTick++
		if (--recordTicksLeft == 0) {
			LOGGER.info("[HLREC t={}] recording ended: time is up", recordTick)
			lastPeek.clear()
			knownBullets.clear()
			return
		}

		val eye = player.eyePosition
		if (recordTick % RECORD_PLAYER_INTERVAL == 0 || !player.onGround()) {
			LOGGER.info(
				"[HLREC t={}] player feet {} motion {} yaw {} pitch {} onGround {} sneak {} slot {} held {}",
				recordTick, vec(player.position()), vec(player.deltaMovement), f1(player.yRot), f1(player.xRot), player.onGround(),
				player.isShiftKeyDown, player.inventory.selectedSlot, stackText(player.mainHandItem),
			)
		}

		val seenBullets = HashSet<Int>()
		val seenShulkers = HashSet<Int>()
		val shulkerCenters = level.entitiesForRendering().filterIsInstance<Shulker>().map { it.boundingBox.center }
		for (entity in level.entitiesForRendering()) {
			when (entity) {
				is Shulker -> {
					if (entity.position().distanceTo(player.position()) > RECORD_SHULKER_RADIUS) continue
					seenShulkers += entity.id
					val peek = entity.getClientPeekAmount(1f)
					val previous = lastPeek.put(entity.id, peek)
					if (previous == null || kotlin.math.abs(previous - peek) > 0.01f) {
						LOGGER.info(
							"[HLREC t={}] shulker id {} at {} peek {} -> {} | player feet {} inside footprint {}",
							recordTick, entity.id, vec(entity.position()), previous?.let { f2(it.toDouble()) } ?: "new", f2(peek.toDouble()),
							vec(player.position()), insideFootprint(player.position(), entity),
						)
					}
				}
				is ShulkerBullet -> {
					val center = entity.boundingBox.center
					if (center.distanceTo(eye) > RECORD_BULLET_RADIUS) continue
					seenBullets += entity.id
					if (knownBullets.add(entity.id)) {
						LOGGER.info("[HLREC t={}] bullet appeared {}", recordTick, describeEntity(entity))
					}
					val shulkerDistance = shulkerCenters.minOfOrNull { it.distanceTo(center) }
					LOGGER.info(
						"[HLREC t={}] bullet id {} at {} motion {} eye distance {} shulker distance {} crosshair-angle {}",
						recordTick, entity.id, vec(center), vec(entity.deltaMovement), f2(center.distanceTo(eye)),
						shulkerDistance?.let(::f2) ?: "?", f1(crosshairAngle(player.lookAngle, center.subtract(eye))),
					)
				}
				else -> Unit
			}
		}
		val goneBullets = knownBullets - seenBullets
		for (id in goneBullets) LOGGER.info("[HLREC t={}] bullet id {} gone", recordTick, id)
		knownBullets.retainAll(seenBullets)
		val goneShulkers = lastPeek.keys - seenShulkers
		for (id in goneShulkers) LOGGER.info("[HLREC t={}] shulker id {} gone or out of range", recordTick, id)
		lastPeek.keys.retainAll(seenShulkers)
	}

	fun reset() {
		stopRecording("reset")
	}

	// ── Helpers ─────────────────────────────────────────────────────────

	private fun insideFootprint(feet: Vec3, shulker: Shulker): Boolean {
		val box = shulker.boundingBox
		return feet.x >= box.minX && feet.x <= box.maxX && feet.z >= box.minZ && feet.z <= box.maxZ &&
			feet.y >= box.minY - 0.05 && feet.y <= box.maxY + 0.1
	}

	private fun crosshairAngle(look: Vec3, toTarget: Vec3): Double {
		val length = toTarget.length()
		if (length < 1.0E-6) return 0.0
		val cos = (look.dot(toTarget) / length).coerceIn(-1.0, 1.0)
		return Math.toDegrees(kotlin.math.acos(cos))
	}

	private fun attributeScale(entity: LivingEntity): Double =
		entity.getAttribute(Attributes.SCALE)?.value ?: 1.0

	private fun typeId(entity: Entity): String = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).path

	private fun nameOf(entity: Entity): String = entity.customName?.string?.let { "\"${clean(it)}\"" } ?: "-"

	private fun stackText(stack: ItemStack): String =
		if (stack.isEmpty) "-" else "${BuiltInRegistries.ITEM.getKey(stack.item).path} \"${clean(stack.hoverName.string)}\""

	private fun blockText(level: ClientLevel, pos: BlockPos): String =
		"${pos.x},${pos.y},${pos.z}=${BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).block).path}"

	/** Strips control characters and caps the length so names never break or flood the log. */
	private fun clean(text: String): String = text.replace(Regex("[\\p{Cntrl}]"), " ").take(120)

	private fun vec(v: Vec3): String = String.format(Locale.ROOT, "(%.2f, %.2f, %.2f)", v.x, v.y, v.z)

	private fun f1(value: Number): String = String.format(Locale.ROOT, "%.1f", value.toDouble())

	private fun f2(value: Number): String = String.format(Locale.ROOT, "%.2f", value.toDouble())
}
