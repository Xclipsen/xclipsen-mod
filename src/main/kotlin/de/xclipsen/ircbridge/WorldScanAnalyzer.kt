package de.xclipsen.ircbridge

import com.google.gson.GsonBuilder
import com.mojang.serialization.JsonOps
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.TextColor
import net.minecraft.network.chat.Style
import net.minecraft.world.Container
import net.minecraft.world.Nameable
import net.minecraft.world.entity.Display
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Optional
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.sqrt

object WorldScanAnalyzer {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_world_scan")
	private val GSON = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
	private val FILE_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT).withZone(ZoneOffset.UTC)
	private val outputDir: Path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("scans")
	private val guiOutputDir: Path = FabricLoader.getInstance().configDir.resolve("Xclipsen").resolve("gui-scans")
	private val writer: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
		Thread(runnable, "xclipsen-world-scan-writer").apply { isDaemon = true }
	}

	@Volatile
	private var active: ActiveScan? = null
	@Volatile
	private var lastReportPath: Path? = null
	@Volatile
	private var activeGuiScan: ActiveGuiScan? = null
	@Volatile
	private var lastGuiReportPath: Path? = null

	fun start(client: Minecraft, radius: Int, callback: (Event) -> Unit): StartResult {
		if (radius !in MIN_RADIUS..MAX_RADIUS) return StartResult.INVALID_RADIUS
		if (active != null) return StartResult.ALREADY_RUNNING
		val world = client.level ?: return StartResult.NO_WORLD
		val player = client.player ?: return StartResult.NO_WORLD
		val origin = player.position()
		val center = player.blockPosition()
		val componentBudget = ComponentBudget(MAX_COMPONENT_CHARS_TOTAL)
		val scan = ActiveScan(
			radius = radius,
			startedAt = Instant.now(),
			generation = ClientSessionLifecycle.snapshot(),
			worldIdentity = world,
			origin = origin,
			center = center,
			minY = maxOf(world.minY, center.y - radius),
			maxY = minOf(world.maxY - 1, center.y + radius),
			entities = captureEntities(client, radius, origin, componentBudget),
			inventories = captureInventories(client, componentBudget),
			context = captureContext(client, center),
			componentBudget = componentBudget,
			callback = callback,
		)
		active = scan
		return StartResult.STARTED
	}

	fun startGuiScan(client: Minecraft, sourceScreen: AbstractContainerScreen<*>, callback: (GuiEvent) -> Unit): GuiStartResult {
		if (activeGuiScan != null) return GuiStartResult.ALREADY_RUNNING
		client.level ?: return GuiStartResult.NO_WORLD
		val player = client.player ?: return GuiStartResult.NO_WORLD
		val screen = client.gui.screen() as? AbstractContainerScreen<*> ?: return GuiStartResult.NO_CONTAINER
		if (screen !== sourceScreen) return GuiStartResult.NO_CONTAINER

		val startedAt = Instant.now()
		val componentBudget = ComponentBudget(MAX_COMPONENT_CHARS_TOTAL)
		val inventories = captureInventories(client, componentBudget)
		val containerSlots = openContainerSlotCount(inventories)
		val scan = ActiveGuiScan(
			startedAt = startedAt,
			generation = ClientSessionLifecycle.snapshot(),
			title = cleanText(screen.title.string).ifBlank { "unknown" },
			containerSlots = containerSlots,
			inventorySlots = countInventorySlots(inventories),
			items = componentBudget.itemCount,
			callback = callback,
		)
		val report: MutableMap<String, Any?> = linkedMapOf(
			"schemaVersion" to GUI_SCHEMA_VERSION,
			"reportType" to "gui",
			"generatedAt" to startedAt.toString(),
			"generator" to generatorInfo(),
			"guiScan" to linkedMapOf(
				"completionState" to "complete",
				"counts" to linkedMapOf(
					"menuSlots" to containerSlots,
					"inventorySlots" to scan.inventorySlots,
					"items" to scan.items,
				),
				"componentDataTruncated" to componentBudget.truncated,
			),
			"context" to captureContext(client, player.blockPosition()),
			"inventories" to inventories,
		)
		activeGuiScan = scan
		writer.execute { writeGuiReport(client, scan, report) }
		return GuiStartResult.STARTED
	}

	fun onTick(client: Minecraft) {
		val scan = active ?: return
		if (scan.cancelled || client.level !== scan.worldIdentity || !ClientSessionLifecycle.isCurrent(scan.generation)) {
			cancel()
			return
		}
		if (scan.phase != Phase.SCANNING) return

		repeat(BLOCK_POSITIONS_PER_TICK) {
			if (!scanNextPosition(scan)) {
				finishCollection(client, scan)
				return
			}
		}
	}

	fun cancel() {
		active?.cancelled = true
		active = null
		activeGuiScan?.cancelled = true
		activeGuiScan = null
	}

	fun shutdown() {
		cancel()
		writer.shutdownNow()
	}

	fun statusLine(): String {
		val scan = active
		if (scan == null) return "state=idle, last=${lastReportPath?.toAbsolutePath() ?: "none"}"
		return "state=${scan.phase.name.lowercase(Locale.ROOT)}, radius=${scan.radius}, " +
			"positions=${scan.processedPositions}/${scan.totalPositions}, last=${lastReportPath?.toAbsolutePath() ?: "none"}"
	}

	fun guiStatusLine(): String =
		"writeState=${if (activeGuiScan == null) "idle" else "writing"}, last=${lastGuiReportPath?.toAbsolutePath() ?: "none"}"

	fun isGuiScanRunning(): Boolean = activeGuiScan != null

	internal fun formattedComponent(component: Component): String = cleanText(formattedText(component))

	internal fun contextSnapshot(client: Minecraft): Map<String, Any?> =
		client.player?.let { captureContext(client, it.blockPosition()) }.orEmpty()

	internal fun generatorSnapshot(): Map<String, String> = generatorInfo()

	/** Writes a [GuiRecorder] report next to the GUI scans on the shared writer thread. */
	internal fun writeGuiRecording(client: Minecraft, startedAt: Instant, report: Map<String, Any?>, onDone: (Path?) -> Unit) {
		writer.execute {
			var temporary: Path? = null
			val written = try {
				Files.createDirectories(guiOutputDir)
				val target = uniqueReportPath(guiOutputDir, "gui-recording", startedAt)
				temporary = target.resolveSibling(".${target.fileName}.tmp")
				Files.writeString(temporary, GSON.toJson(report), StandardCharsets.UTF_8)
				try {
					Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE)
				} catch (_: AtomicMoveNotSupportedException) {
					Files.move(temporary, target)
				}
				temporary = null
				LOGGER.info("GUI recording written: {}", target)
				target
			} catch (exception: Exception) {
				LOGGER.error("Failed to write GUI recording", exception)
				null
			} finally {
				temporary?.let { runCatching { Files.deleteIfExists(it) } }
			}
			client.execute { onDone(written) }
		}
	}

	private fun scanNextPosition(scan: ActiveScan): Boolean {
		if (scan.processedPositions >= scan.totalPositions) return false
		val index = scan.processedPositions++
		val side = scan.side
		val xOffset = index % side - scan.radius
		val yOffset = (index / side) % side - scan.radius
		val zOffset = index / (side * side) - scan.radius
		val y = scan.center.y + yOffset
		if (y !in scan.minY..scan.maxY) return true
		val pos = BlockPos(scan.center.x + xOffset, y, scan.center.z + zOffset)
		val distanceSquared = Vec3.atCenterOf(pos).distanceToSqr(scan.origin)
		if (distanceSquared > scan.radius.toDouble() * scan.radius) return true
		val world = scan.worldIdentity
		val chunk = world.chunkSource.getChunk(pos.x shr 4, pos.z shr 4, ChunkStatus.FULL, false)
		if (chunk == null) {
			scan.unloadedPositions++
			return true
		}
		scan.scannedPositions++
		val state = chunk.getBlockState(pos)
		if (state.isAir) return true
		val descriptor = blockDescriptor(state)
		val signature = descriptor.id + descriptor.properties.entries.joinToString(prefix = "[", postfix = "]") { "${it.key}=${it.value}" }
		val distance = sqrt(distanceSquared)
		val aggregate = scan.blocks.getOrPut(signature) { BlockAggregate(descriptor.id, descriptor.properties) }
		aggregate.count++
		if (distance < aggregate.nearestDistance) aggregate.nearestDistance = distance
		if (aggregate.samples.size < MAX_BLOCK_SAMPLES) aggregate.samples += positionMap(Vec3.atCenterOf(pos), scan.origin)
		chunk.getBlockEntity(pos)?.let { scan.blockEntities += captureBlockEntity(it, scan.origin, scan.componentBudget) }
		return true
	}

	private fun finishCollection(client: Minecraft, scan: ActiveScan) {
		if (active !== scan || scan.cancelled) return
		scan.phase = Phase.WRITING
		val report: MutableMap<String, Any?> = linkedMapOf(
			"schemaVersion" to SCHEMA_VERSION,
			"generatedAt" to scan.startedAt.toString(),
			"generator" to generatorInfo(),
			"scan" to linkedMapOf(
				"requestedRadius" to scan.radius,
				"completionState" to "complete",
				"processedBlockPositions" to scan.processedPositions,
				"scannedLoadedBlockPositions" to scan.scannedPositions,
				"unloadedBlockPositions" to scan.unloadedPositions,
				"counts" to linkedMapOf(
					"entities" to scan.entities.size,
					"blockSignatures" to scan.blocks.size,
					"blockEntities" to scan.blockEntities.size,
					"items" to scan.componentBudget.itemCount,
					"inventorySlots" to countInventorySlots(scan.inventories),
				),
				"componentDataTruncated" to scan.componentBudget.truncated,
			),
			"context" to scan.context,
			"entities" to scan.entities,
			"blocks" to linkedMapOf(
				"signatures" to scan.blocks.values.map(BlockAggregate::toReport),
				"blockEntities" to scan.blockEntities,
			),
			"inventories" to scan.inventories,
		)
		writer.execute { writeReport(client, scan, report) }
	}

	private fun writeReport(client: Minecraft, scan: ActiveScan, report: MutableMap<String, Any?>) {
		var temporary: Path? = null
		try {
			if (scan.cancelled || active !== scan) return
			Files.createDirectories(outputDir)
			val target = uniqueReportPath(outputDir, "scan", scan.startedAt)
			temporary = target.resolveSibling(".${target.fileName}.tmp")
			val json = serializeBoundedReport(report)
			Files.writeString(temporary, json, StandardCharsets.UTF_8)
			if (scan.cancelled || active !== scan || !ClientSessionLifecycle.isCurrent(scan.generation)) return
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporary, target)
			}
			temporary = null
			lastReportPath = target
			LOGGER.info("World scan completed: {} entities, {} block signatures, report={}", scan.entities.size, scan.blocks.size, target)
			client.execute {
				if (active === scan && ClientSessionLifecycle.isCurrent(scan.generation)) {
					active = null
					scan.callback(Event.Completed(target, scan.entities.size, scan.blocks.size, scan.componentBudget.itemCount, countInventorySlots(scan.inventories)))
				}
			}
		} catch (exception: Exception) {
			LOGGER.error("Failed to write world scan report", exception)
			client.execute {
				if (active === scan) {
					active = null
					scan.callback(Event.Failed("Could not write the world scan report."))
				}
			}
		} finally {
			temporary?.let { runCatching { Files.deleteIfExists(it) } }
		}
	}

	private fun writeGuiReport(client: Minecraft, scan: ActiveGuiScan, report: MutableMap<String, Any?>) {
		var temporary: Path? = null
		try {
			if (scan.cancelled || activeGuiScan !== scan) return
			Files.createDirectories(guiOutputDir)
			val target = uniqueReportPath(guiOutputDir, "gui-scan", scan.startedAt)
			temporary = target.resolveSibling(".${target.fileName}.tmp")
			val json = serializeBoundedReport(report)
			Files.writeString(temporary, json, StandardCharsets.UTF_8)
			if (scan.cancelled || activeGuiScan !== scan || !ClientSessionLifecycle.isCurrent(scan.generation)) return
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporary, target)
			}
			temporary = null
			lastGuiReportPath = target
			LOGGER.info("GUI scan completed: title='{}', slots={}, items={}, report={}", scan.title, scan.containerSlots, scan.items, target)
			client.execute {
				if (activeGuiScan === scan && ClientSessionLifecycle.isCurrent(scan.generation)) {
					activeGuiScan = null
					scan.callback(GuiEvent.Completed(target, scan.title, scan.containerSlots, scan.items))
				}
			}
		} catch (exception: Exception) {
			LOGGER.error("Failed to write GUI scan report", exception)
			client.execute {
				if (activeGuiScan === scan) {
					activeGuiScan = null
					scan.callback(GuiEvent.Failed("Could not write the GUI scan report."))
				}
			}
		} finally {
			temporary?.let { runCatching { Files.deleteIfExists(it) } }
			if (activeGuiScan === scan && (scan.cancelled || !ClientSessionLifecycle.isCurrent(scan.generation))) {
				activeGuiScan = null
			}
		}
	}

	private fun captureEntities(client: Minecraft, radius: Int, origin: Vec3, budget: ComponentBudget): List<Map<String, Any?>> {
		val world = client.level ?: return emptyList()
		val player = client.player ?: return emptyList()
		val maxDistanceSquared = radius.toDouble() * radius
		return world.entitiesForRendering().asSequence()
			.filter { it !== player && it.distanceToSqr(player) <= maxDistanceSquared }
			.sortedBy { it.distanceToSqr(player) }
			.map { captureEntity(it, origin, budget) }
			.toList()
	}

	private fun captureEntity(entity: Entity, origin: Vec3, budget: ComponentBudget): Map<String, Any?> {
		val box = entity.boundingBox
		val result = linkedMapOf<String, Any?>(
			"runtimeId" to entity.id,
			"type" to BuiltInRegistries.ENTITY_TYPE.getId(entity.type).toString(),
			"class" to entity.javaClass.name,
			"position" to positionMap(entity.position(), origin),
			"distance" to rounded(sqrt(entity.position().distanceToSqr(origin))),
			"boundingBox" to linkedMapOf("width" to rounded(box.xsize), "height" to rounded(box.ysize), "depth" to rounded(box.zsize)),
			"name" to componentMap(entity.name),
			"customName" to entity.customName?.let(::componentMap),
			"alive" to entity.isAlive,
			"invisible" to entity.isInvisible,
			"glowing" to entity.isCurrentlyGlowing,
			"removed" to entity.isRemoved,
			"tags" to entity.entityTags().asSequence().take(MAX_TAGS).map(::cleanText).toList(),
			"vehicleRuntimeId" to entity.vehicle?.id,
			"passengerRuntimeIds" to entity.passengers.map(Entity::getId),
		)
		if (entity is LivingEntity) {
			result["equipment"] = EquipmentSlot.entries.mapNotNull { slot ->
				entity.getItemBySlot(slot).takeUnless(ItemStack::isEmpty)?.let { linkedMapOf("slot" to slot.serializedName, "item" to itemMap(it, budget)) }
			}
		}
		when (entity) {
			is ItemEntity -> result["droppedItem"] = linkedMapOf("age" to entity.age, "hasPickupDelay" to entity.hasPickUpDelay(), "item" to itemMap(entity.item, budget))
			is Display.ItemDisplay -> {
				val state = entity.itemRenderState()
				result["itemDisplay"] = state?.let { linkedMapOf("transform" to it.itemTransform().serializedName, "item" to itemMap(it.itemStack(), budget)) }
				result["display"] = displayMap(entity)
			}
			is Display.BlockDisplay -> {
				result["blockDisplay"] = entity.blockRenderState()?.let { blockDescriptor(it.blockState()).toMap() }
				result["display"] = displayMap(entity)
			}
			is Display.TextDisplay -> {
				val state = entity.textRenderState()
				result["textDisplay"] = state?.let { linkedMapOf("text" to componentMap(it.text()), "lineWidth" to it.lineWidth(), "flags" to it.flags().toInt()) }
				result["display"] = displayMap(entity)
			}
			is ArmorStand -> result["armorStand"] = linkedMapOf("marker" to entity.isMarker, "small" to entity.isSmall, "showsArms" to entity.showArms(), "showsBasePlate" to entity.showBasePlate())
		}
		return result
	}

	private fun displayMap(display: Display): Map<String, Any?> {
		val state = display.renderState() ?: return linkedMapOf("renderStateAvailable" to false)
		return linkedMapOf(
			"renderStateAvailable" to true,
			"billboard" to state.billboardConstraints().serializedName,
			"transformation" to cleanText(state.transformation().get(1.0f).toString()),
			"brightnessOverride" to state.brightnessOverride(),
			"shadowRadius" to rounded(state.shadowRadius().get(1.0f).toDouble()),
			"shadowStrength" to rounded(state.shadowStrength().get(1.0f).toDouble()),
			"glowColorOverride" to state.glowColorOverride(),
		)
	}

	private fun captureInventories(client: Minecraft, budget: ComponentBudget): Map<String, Any?> {
		val player = client.player ?: return emptyMap()
		val inventory = player.inventory
		val playerSlots = buildList {
			for (index in 0 until minOf(36, inventory.containerSize)) {
				val section = when (index) {
					in 0..8 -> "hotbar"
					in 9..35 -> "main"
					else -> "other"
				}
				add(slotMap(index, section, inventory.getItem(index), budget))
			}
		}
		val equipment = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND).map { slot ->
			linkedMapOf("slot" to slot.serializedName, "item" to itemOrEmpty(player.getItemBySlot(slot), budget))
		}
		val result = linkedMapOf<String, Any?>(
			"player" to linkedMapOf("selectedHotbarSlot" to inventory.selectedSlot, "slots" to playerSlots, "equipment" to equipment),
		)
		val screen = client.gui.screen() as? AbstractContainerScreen<*>
		if (screen != null) {
			val menu = screen.menu
			val slots = menu.slots.take(MAX_CONTAINER_SLOTS)
			result["openContainer"] = linkedMapOf(
				"screenClass" to screen.javaClass.name,
				"menuClass" to menu.javaClass.name,
				// The player's own inventory has none and throws.
				"menuType" to runCatching { BuiltInRegistries.MENU.getId(menu.type).toString() }.getOrNull(),
				"containerId" to menu.containerId,
				"title" to componentMap(screen.title),
				"totalSlots" to menu.slots.size,
				"slotsTruncated" to (menu.slots.size > slots.size),
				"slots" to slots.mapIndexed { menuIndex, slot ->
					linkedMapOf(
						"menuIndex" to menuIndex,
						"containerSlot" to slot.containerSlot,
						"x" to slot.x,
						"y" to slot.y,
						"owner" to if (slot.container === inventory) "player" else "container",
						"item" to itemOrEmpty(slot.raw, budget),
					).also { entry ->
						// Another mod replaced what this slot shows (for example SkyHanni's Keep Items Visible).
						if (!ItemStack.matches(slot.raw, slot.item)) entry["displayedItem"] = itemOrEmpty(slot.item, budget)
					}
				},
			)
		}
		return result
	}

	private fun captureBlockEntity(blockEntity: BlockEntity, origin: Vec3, budget: ComponentBudget): Map<String, Any?> {
		val result = linkedMapOf<String, Any?>(
			"type" to BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(blockEntity.type).toString(),
			"class" to blockEntity.javaClass.name,
			"position" to positionMap(Vec3.atCenterOf(blockEntity.blockPos), origin),
			"block" to blockDescriptor(blockEntity.blockState).toMap(),
			"nameForReporting" to cleanText(blockEntity.nameForReporting),
		)
		if (blockEntity is Nameable) result["customName"] = blockEntity.customName?.let(::componentMap)
		if (blockEntity is Container) {
			result["inventory"] = (0 until minOf(blockEntity.containerSize, MAX_CONTAINER_SLOTS)).map { index ->
				slotMap(index, "blockEntity", blockEntity.getItem(index), budget)
			}
			result["inventoryTruncated"] = blockEntity.containerSize > MAX_CONTAINER_SLOTS
		}
		return result
	}

	private fun itemMap(stack: ItemStack, budget: ComponentBudget): Map<String, Any?> {
		budget.itemCount++
		val lore = stack.get(DataComponents.LORE)?.lines().orEmpty()
		val result = linkedMapOf<String, Any?>(
			"id" to BuiltInRegistries.ITEM.getId(stack.item).toString(),
			"count" to stack.count,
			"name" to componentMap(stack.hoverName),
			"lore" to lore.take(MAX_LORE_LINES).map(::componentMap),
			"loreTruncated" to (lore.size > MAX_LORE_LINES),
			"damage" to stack.damageValue,
			"maxDamage" to stack.maxDamage,
		)
		result["components"] = encodeComponents(stack, budget)
		return result
	}

	private fun encodeComponents(stack: ItemStack, budget: ComponentBudget): Any {
		if (budget.remaining <= 0) {
			budget.truncated = true
			return linkedMapOf("truncated" to true, "reason" to "global component budget exhausted")
		}
		return try {
			val client = Minecraft.getInstance()
			val context = client.player!!.registryAccess().createSerializationContext(JsonOps.INSTANCE)
			val encoded = ItemStack.CODEC.encodeStart(context, stack).getOrThrow()
			val raw = GSON.toJson(encoded)
			val allowance = minOf(MAX_COMPONENT_CHARS_PER_ITEM, budget.remaining)
			if (raw.length > allowance) {
				budget.remaining -= allowance
				budget.truncated = true
				linkedMapOf("truncated" to true, "encodedPrefix" to raw.take(allowance))
			} else {
				budget.remaining -= raw.length
				encoded
			}
		} catch (exception: Exception) {
			linkedMapOf("serializationError" to cleanText(exception.message ?: exception.javaClass.simpleName).take(MAX_ERROR_CHARS))
		}
	}

	private fun itemOrEmpty(stack: ItemStack, budget: ComponentBudget): Any =
		if (stack.isEmpty) linkedMapOf("empty" to true) else itemMap(stack, budget)

	private fun slotMap(index: Int, section: String, stack: ItemStack, budget: ComponentBudget): Map<String, Any?> =
		linkedMapOf("index" to index, "section" to section, "item" to itemOrEmpty(stack, budget))

	private fun captureContext(client: Minecraft, playerPos: BlockPos): Map<String, Any?> {
		val world = client.level ?: return emptyMap()
		return linkedMapOf(
			"dimension" to world.dimension().identifier().toString(),
			"connectionType" to if (client.hasSingleplayerServer()) "singleplayer" else "multiplayer",
			"hypixel" to LocationTracker.isOnHypixel,
			"skyblock" to LocationTracker.isOnHypixelSkyBlock,
			"island" to LocationTracker.currentIsland.name,
			"islandSource" to LocationTracker.currentIslandSource,
			"mode" to cleanText(LocationTracker.currentModeIdentifier),
			"area" to cleanText(LocationTracker.currentArea),
			"zone" to cleanText(LocationTracker.currentZone),
			"scoreboardTitle" to cleanText(LocationTracker.scoreboardTitle),
			"playerBlockPosition" to linkedMapOf("x" to playerPos.x, "y" to playerPos.y, "z" to playerPos.z),
		)
	}

	private fun generatorInfo(): Map<String, String> {
		val loader = FabricLoader.getInstance()
		val modVersion = loader.getModContainer(MOD_ID).map { it.metadata.version.friendlyString }.orElse("unknown")
		return linkedMapOf("modId" to MOD_ID, "modVersion" to modVersion, "minecraftVersion" to loader.getModContainer("minecraft").map { it.metadata.version.friendlyString }.orElse("unknown"))
	}

	private fun blockDescriptor(state: BlockState): BlockDescriptor = BlockDescriptor(
		id = BuiltInRegistries.BLOCK.getId(state.block).toString(),
		properties = state.values.toList()
			.sortedBy { value -> value.property.name }
			.associate { value -> value.property.name to value.valueName() },
	)

	private fun componentMap(component: Component): Map<String, Any> = linkedMapOf(
		"plain" to cleanText(component.string),
		"formatted" to cleanText(formattedText(component)),
	)

	private fun formattedText(component: Component): String {
		val output = StringBuilder()
		component.visit({ style, text ->
			output.append(styleCodes(style)).append(text)
			Optional.empty<Unit>()
		}, Style.EMPTY)
		return output.toString()
	}

	private fun styleCodes(style: Style): String = buildString {
		style.color?.let { color -> ChatFormatting.entries.firstOrNull { TextColor.fromLegacyFormat(it)?.value == color.value }?.let(::append) }
		if (style.isBold) append("§l")
		if (style.isItalic) append("§o")
		if (style.isUnderlined) append("§n")
		if (style.isStrikethrough) append("§m")
		if (style.isObfuscated) append("§k")
	}

	private fun cleanText(value: String): String = value.filterNot(Char::isISOControl).take(MAX_TEXT_CHARS)

	private fun positionMap(position: Vec3, origin: Vec3): Map<String, Any> = linkedMapOf(
		"absolute" to linkedMapOf("x" to rounded(position.x), "y" to rounded(position.y), "z" to rounded(position.z)),
		"relative" to linkedMapOf("x" to rounded(position.x - origin.x), "y" to rounded(position.y - origin.y), "z" to rounded(position.z - origin.z)),
	)

	private fun rounded(value: Double): Double = String.format(Locale.ROOT, "%.3f", value).toDouble()

	private fun uniqueReportPath(directory: Path, prefix: String, timestamp: Instant): Path {
		val base = "$prefix-${FILE_TIME_FORMAT.format(timestamp)}"
		var suffix = 0
		while (true) {
			val name = if (suffix == 0) "$base.json" else "$base-$suffix.json"
			val candidate = directory.resolve(name)
			if (Files.notExists(candidate) && Files.notExists(candidate.resolveSibling(".${candidate.fileName}.tmp"))) return candidate
			suffix++
		}
	}

	private fun serializeBoundedReport(report: MutableMap<String, Any?>): String {
		var json = GSON.toJson(report)
		if (json.toByteArray(StandardCharsets.UTF_8).size <= MAX_REPORT_BYTES) return json
		report["reportTruncated"] = true
		val entities = (report["entities"] as? List<*>)?.toMutableList() ?: mutableListOf()
		val originalEntityCount = entities.size
		while (entities.isNotEmpty()) {
			entities.subList(entities.size / 2, entities.size).clear()
			report["entities"] = entities
			report["entitiesOmittedByReportLimit"] = originalEntityCount - entities.size
			json = GSON.toJson(report)
			if (json.toByteArray(StandardCharsets.UTF_8).size <= MAX_REPORT_BYTES) return json
		}
		throw IllegalStateException("Scan report exceeded the ${MAX_REPORT_BYTES / (1024 * 1024)} MiB limit after bounded truncation")
	}

	private fun countInventorySlots(inventories: Map<String, Any?>): Int {
		val player = inventories["player"] as? Map<*, *>
		val playerSlots = (player?.get("slots") as? Collection<*>)?.size ?: 0
		val equipment = (player?.get("equipment") as? Collection<*>)?.size ?: 0
		val container = inventories["openContainer"] as? Map<*, *>
		val containerSlots = (container?.get("slots") as? Collection<*>)?.size ?: 0
		return playerSlots + equipment + containerSlots
	}

	private fun openContainerSlotCount(inventories: Map<String, Any?>): Int {
		val container = inventories["openContainer"] as? Map<*, *> ?: return 0
		return (container["slots"] as? Collection<*>)?.size ?: 0
	}

	private data class ActiveScan(
		val radius: Int,
		val startedAt: Instant,
		val generation: Long,
		val worldIdentity: net.minecraft.client.multiplayer.ClientLevel,
		val origin: Vec3,
		val center: BlockPos,
		val minY: Int,
		val maxY: Int,
		val entities: List<Map<String, Any?>>,
		val inventories: Map<String, Any?>,
		val context: Map<String, Any?>,
		val componentBudget: ComponentBudget,
		val callback: (Event) -> Unit,
		val blocks: LinkedHashMap<String, BlockAggregate> = linkedMapOf(),
		val blockEntities: MutableList<Map<String, Any?>> = mutableListOf(),
		val side: Int = radius * 2 + 1,
		val totalPositions: Int = side * side * side,
		var processedPositions: Int = 0,
		var scannedPositions: Int = 0,
		var unloadedPositions: Int = 0,
		@Volatile var phase: Phase = Phase.SCANNING,
		@Volatile var cancelled: Boolean = false,
	)

	private data class ActiveGuiScan(
		val startedAt: Instant,
		val generation: Long,
		val title: String,
		val containerSlots: Int,
		val inventorySlots: Int,
		val items: Int,
		val callback: (GuiEvent) -> Unit,
		@Volatile var cancelled: Boolean = false,
	)

	private data class BlockDescriptor(val id: String, val properties: Map<String, String>) {
		fun toMap(): Map<String, Any> = linkedMapOf("id" to id, "properties" to properties)
	}

	private data class BlockAggregate(
		val id: String,
		val properties: Map<String, String>,
		var count: Int = 0,
		var nearestDistance: Double = Double.POSITIVE_INFINITY,
		val samples: MutableList<Map<String, Any>> = mutableListOf(),
	) {
		fun toReport(): Map<String, Any> = linkedMapOf(
			"id" to id,
			"properties" to properties,
			"count" to count,
			"nearestDistance" to rounded(nearestDistance),
			"samplePositions" to samples,
		)
	}

	private data class ComponentBudget(var remaining: Int, var itemCount: Int = 0, var truncated: Boolean = false)

	private enum class Phase { SCANNING, WRITING }

	enum class StartResult { STARTED, NO_WORLD, ALREADY_RUNNING, INVALID_RADIUS }
	enum class GuiStartResult { STARTED, NO_WORLD, NO_CONTAINER, ALREADY_RUNNING }

	sealed interface Event {
		data class Completed(val path: Path, val entities: Int, val blockSignatures: Int, val items: Int, val inventorySlots: Int) : Event
		data class Failed(val message: String) : Event
	}

	sealed interface GuiEvent {
		data class Completed(val path: Path, val title: String, val containerSlots: Int, val items: Int) : GuiEvent
		data class Failed(val message: String) : GuiEvent
	}

	private const val SCHEMA_VERSION = 1
	private const val GUI_SCHEMA_VERSION = 1
	private const val MOD_ID = "xclipsen_mod_core"
	const val DEFAULT_RADIUS = 16
	const val MIN_RADIUS = 1
	const val MAX_RADIUS = 32
	private const val BLOCK_POSITIONS_PER_TICK = 4_096
	private const val MAX_BLOCK_SAMPLES = 8
	private const val MAX_CONTAINER_SLOTS = 256
	private const val MAX_TAGS = 64
	private const val MAX_LORE_LINES = 128
	private const val MAX_TEXT_CHARS = 4_096
	private const val MAX_ERROR_CHARS = 512
	private const val MAX_COMPONENT_CHARS_PER_ITEM = 32_768
	private const val MAX_COMPONENT_CHARS_TOTAL = 4 * 1024 * 1024
	private const val MAX_REPORT_BYTES = 16 * 1024 * 1024
}
