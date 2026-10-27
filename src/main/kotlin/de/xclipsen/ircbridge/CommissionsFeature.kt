package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import kotlin.random.Random

/**
 * Commissions module for the mining islands: a HUD listing the active commissions with their progress and the blocks
 * still missing, a highlight of the blocks the active Mithril/Titanium commissions need, and an optional auto-claim of
 * finished commissions while the player has the /commissions menu open. The commission list itself comes from the
 * shared [CommissionTracker]; the Next Block Advisor reads it too.
 */
object CommissionsFeature {
	private var tick = 0L
	private var active = false
	/** Ore families the scan looks for; [shown] is the part that is drawn (the advisor may need Titanium undrawn). */
	private var targets: Set<String> = emptySet()
	private var shown: Set<String> = emptySet()
	// Sliced scan of the cube around the player: a quarter of the slices per pass, swapped in when a sweep completes.
	private var scanCenter = BlockPos.ZERO
	private var scanSlice = 0
	private val scanning = ArrayList<Pair<BlockPos, Int>>()
	/** Highlighted blocks with their open faces (see [XclipsenWorldRenderUtils.openFaceMask]), found on tick. */
	private var highlighted: List<Pair<BlockPos, Int>> = emptyList()
	private val removed = HashSet<BlockPos>()
	private var lastClaimTick = 0L
	private var menuOpenedTick = 0L
	private var menuContainerId = -1
	private var claims = 0
	private var hudCache: List<Pair<String, Int>> = emptyList()

	fun onTick(client: Minecraft) {
		tick++
		val config = XclipsenIrcBridgeClient.instance?.config()
		val island = PickobulusHelperFeature.resolveMiningIsland()
		active = config?.commissionsModuleEnabled == true && island != null && client.player != null
		if (!active) {
			clearHighlights()
			return
		}
		if (tick % HUD_REFRESH_TICKS == 0L) hudCache = buildHudLines()
		if (config!!.commissionsAutoClaimEnabled) autoClaim(client) else menuContainerId = -1
		val oreCommissions = CommissionTracker.activeOreCommissions()
		shown = if (!config.commissionsHighlightEnabled) emptySet() else oreCommissions.mapNotNullTo(HashSet()) { commission ->
			when (commission.ore) {
				CommissionTracker.Ore.MITHRIL -> commission.ore.family.takeIf { config.commissionsHighlightMithril }
				CommissionTracker.Ore.TITANIUM -> commission.ore.family.takeIf { config.commissionsHighlightTitanium }
				null -> null
			}
		}
		// The advisor looks for Titanium clusters to walk to, so Titanium is scanned for it even when not drawn.
		val advisorNeedsTitanium = config.commissionsAdvisorEnabled && config.miningSpreadAdvisorEnabled &&
			oreCommissions.any { it.ore == CommissionTracker.Ore.TITANIUM }
		targets = if (advisorNeedsTitanium) shown + CommissionTracker.Ore.TITANIUM.family else shown
		if (targets.isEmpty()) {
			clearHighlights()
			return
		}
		if (tick % SCAN_INTERVAL_TICKS == 0L) scanSlice(client)
	}

	fun onBlockStateChanged(pos: BlockPos, oldState: BlockState, newState: BlockState) {
		if (!active || highlighted.isEmpty() || oldState.block === newState.block) return
		if (HypixelOres.family(newState) !in targets) removed += pos.immutable()
	}

	fun render(context: LevelRenderContext) {
		if (!active || highlighted.isEmpty()) return
		val level = Minecraft.getInstance().level ?: return
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = context.bufferSource()
		if (XclipsenIrcBridgeClient.instance?.config()?.commissionsFaceOverlay == true) {
			renderFaces(context, level)
			return
		}
		// Titanium is sparse and worth finding through walls; Mithril veins are large, so they are outlined in place.
		val xrayLayer = XclipsenRenderLayers.getXrayLine(LINE_WIDTH.toDouble())
		val lineLayer = RenderTypes.lines()
		val xray = consumers.getBuffer(xrayLayer)
		val lines = consumers.getBuffer(lineLayer)
		val titanium = ClientColor.rgbFloatChannels(TITANIUM_COLOR)
		val mithril = ClientColor.rgbFloatChannels(MITHRIL_COLOR)
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		for ((pos, _) in highlighted) {
			if (pos in removed) continue
			val family = HypixelOres.family(level.getBlockState(pos))
			if (family !in shown) continue
			val isTitanium = family == CommissionTracker.Ore.TITANIUM.family
			val channels = if (isTitanium) titanium else mithril
			XclipsenWorldRenderUtils.drawBox(matrices.last(), if (isTitanium) xray else lines, AABB(pos).inflate(BOX_INFLATE), channels.red, channels.green, channels.blue, 1.0f, LINE_WIDTH)
		}
		consumers.endBatch(lineLayer)
		consumers.endBatch(xrayLayer)
		matrices.popPose()
	}

	/** Visible Faces mode: only the open faces, depth-tested, so exactly the part of each block in sight is tinted. */
	private fun renderFaces(context: LevelRenderContext, level: net.minecraft.client.multiplayer.ClientLevel) {
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = context.bufferSource()
		val layer = RenderTypes.debugFilledBox()
		val fill = consumers.getBuffer(layer)
		val titanium = ClientColor.rgbFloatChannels(TITANIUM_COLOR)
		val mithril = ClientColor.rgbFloatChannels(MITHRIL_COLOR)
		matrices.pushPose()
		matrices.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z)
		for ((pos, faces) in highlighted) {
			if (pos in removed) continue
			val family = HypixelOres.family(level.getBlockState(pos))
			if (family !in shown) continue
			val channels = if (family == CommissionTracker.Ore.TITANIUM.family) titanium else mithril
			XclipsenWorldRenderUtils.drawFaceOverlay(matrices.last(), fill, pos, faces, channels.red, channels.green, channels.blue, FACE_ALPHA)
		}
		consumers.endBatch(layer)
		matrices.popPose()
	}

	/** Exposed Titanium blocks found by the last sweep and not mined since, for the advisor's walk-to targets. */
	fun titaniumBlocks(level: net.minecraft.world.level.Level): List<BlockPos> = highlighted.asSequence()
		.map { it.first }
		.filter { it !in removed && HypixelOres.family(level.getBlockState(it)) == CommissionTracker.Ore.TITANIUM.family }
		.toList()

	fun onWorldChange() {
		clearHighlights()
		menuContainerId = -1
	}

	fun statusLine(): String =
		"active=$active, targets=${targets.joinToString().ifEmpty { "none" }}, highlighted=${highlighted.size - removed.size}, claims=$claims, " +
			"${CommissionTracker.statusLine()}, packets=container clicks only for auto-claim"

	/** HUD lines, rebuilt on tick rather than per frame. */
	fun hudLines(example: Boolean): List<Pair<String, Int>> = if (example) EXAMPLE_LINES else hudCache

	/** Name, progress, and the blocks still missing when the amount is known. */
	private fun buildHudLines(): List<Pair<String, Int>> {
		if (!CommissionTracker.widgetSeen) return listOf("Commissions" to HEADER_COLOR, "Show the Commissions widget in /tab" to MUTED_COLOR)
		val config = XclipsenIrcBridgeClient.instance?.config()
		val showLeft = config?.commissionsHudShowLeft != false
		val shown = CommissionTracker.commissions.filter { !(it.done && config?.commissionsHudHideDone == true) }
		return listOf("Commissions" to HEADER_COLOR) + shown.map { commission ->
			if (commission.done) {
				"${commission.name}  DONE" to DONE_COLOR
			} else {
				val percent = if (commission.percent % 1.0 == 0.0) "${commission.percent.toInt()}%" else "%.1f%%".format(commission.percent)
				val left = commission.left?.takeIf { showLeft && (commission.required ?: 0) > 1 }?.let { " · $it/${commission.required} left" }.orEmpty()
				"${commission.name}  $percent$left" to TEXT_COLOR
			}
		}
	}

	fun isHudVisible(config: BridgeConfig): Boolean =
		config.commissionsModuleEnabled && config.commissionsHudEnabled && PickobulusHelperFeature.resolveMiningIsland() != null

	private fun scanSlice(client: Minecraft) {
		val level = client.level ?: return
		val player = client.player ?: return
		if (scanSlice == 0) {
			scanCenter = player.blockPosition()
			scanning.clear()
		}
		val cursor = BlockPos.MutableBlockPos()
		val sliceWidth = (SCAN_RADIUS * 2 + 1 + SCAN_SLICES - 1) / SCAN_SLICES
		val fromX = -SCAN_RADIUS + scanSlice * sliceWidth
		val toX = minOf(SCAN_RADIUS, fromX + sliceWidth - 1)
		for (dx in fromX..toX) for (dy in -SCAN_RADIUS..SCAN_RADIUS) for (dz in -SCAN_RADIUS..SCAN_RADIUS) {
			cursor.set(scanCenter.x + dx, scanCenter.y + dy, scanCenter.z + dz)
			val family = HypixelOres.family(level.getBlockState(cursor)) ?: continue
			if (family !in targets) continue
			// Mithril veins are large: only the exposed blocks close by are worth outlining.
			if (family == CommissionTracker.Ore.MITHRIL.family && maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy), kotlin.math.abs(dz)) > MITHRIL_RADIUS) continue
			if (FACES.none { (fx, fy, fz) -> level.getBlockState(cursor.offset(fx, fy, fz)).isAir }) continue
			val pos = cursor.immutable()
			scanning += pos to XclipsenWorldRenderUtils.openFaceMask(level, pos)
		}
		scanSlice = (scanSlice + 1) % SCAN_SLICES
		if (scanSlice == 0) {
			highlighted = scanning.sortedBy { it.first.distSqr(scanCenter) }.take(MAX_HIGHLIGHTS)
			removed.clear()
		}
	}

	/**
	 * Claims finished commissions while the player has the /commissions menu open: one click on a commission whose lore
	 * says "Click to claim rewards!", with a short random pause before the first and between clicks.
	 */
	private fun autoClaim(client: Minecraft) {
		val screen = client.screen as? AbstractContainerScreen<*>
		if (screen == null || !screen.title.string.contains(MENU_TITLE)) {
			menuContainerId = -1
			return
		}
		val menu = screen.menu
		if (menu.containerId != menuContainerId) {
			menuContainerId = menu.containerId
			menuOpenedTick = tick
			lastClaimTick = tick + Random.nextLong(FIRST_CLAIM_MIN_TICKS, FIRST_CLAIM_MAX_TICKS)
			return
		}
		if (tick < lastClaimTick) return
		val slot = menu.slots.firstOrNull { slot ->
			slot.container !is Inventory && slot.item.get(DataComponents.LORE)?.lines()?.any {
				ChatFormatting.stripFormatting(it.string).orEmpty().contains(CLAIM_TEXT)
			} == true
		} ?: return
		val player = client.player ?: return
		val gameMode = client.gameMode ?: return
		GuiRecorder.noteAutomatedClick()
		gameMode.handleContainerInput(menu.containerId, slot.index, 0, ContainerInput.PICKUP, player)
		claims++
		lastClaimTick = tick + Random.nextLong(CLAIM_GAP_MIN_TICKS, CLAIM_GAP_MAX_TICKS)
	}

	private fun clearHighlights() {
		highlighted = emptyList()
		removed.clear()
		scanning.clear()
		scanSlice = 0
	}

	private val FACES = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
	private const val MENU_TITLE = "Commissions"
	private const val CLAIM_TEXT = "Click to claim rewards!"
	private const val FIRST_CLAIM_MIN_TICKS = 6L
	private const val FIRST_CLAIM_MAX_TICKS = 12L
	private const val CLAIM_GAP_MIN_TICKS = 6L
	private const val CLAIM_GAP_MAX_TICKS = 11L
	private const val SCAN_INTERVAL_TICKS = 5L
	private const val HUD_REFRESH_TICKS = 10L
	private const val SCAN_SLICES = 4
	private const val SCAN_RADIUS = 20
	private const val MITHRIL_RADIUS = 8
	private const val MAX_HIGHLIGHTS = 160
	private const val LINE_WIDTH = 2.0f
	private const val BOX_INFLATE = 0.003
	private const val FACE_ALPHA = 0.38f

	// Feature-local colours: white-blue for Titanium (polished diorite is pale), aqua-green for Mithril.
	private const val TITANIUM_COLOR = 0xE8F0FF
	private const val MITHRIL_COLOR = 0x3DFFC8
	private val HEADER_COLOR = ClientColor.argb(ChatFormatting.AQUA.color ?: 0x55FFFF, 255)
	private val TEXT_COLOR = XclipsenUiTokens.TEXT_WHITE
	private val DONE_COLOR = ClientColor.argb(ChatFormatting.GREEN.color ?: 0x55FF55, 255)
	private val MUTED_COLOR = XclipsenUiTokens.TEXT_MUTED
	private val EXAMPLE_LINES = listOf(
		"Commissions" to HEADER_COLOR,
		"Rampart's Quarry Mithril  78.8% · 53/250 left" to TEXT_COLOR,
		"Royal Mines Titanium  50% · 5/10 left" to TEXT_COLOR,
		"Goblin Raid Slayer  0%" to TEXT_COLOR,
		"Lucky Raffle  DONE" to DONE_COLOR,
	)
}

object CommissionsHudElement : XclipsenHudElement(
	id = "commissions",
	displayName = "Commissions",
) {
	override fun isEnabled(config: BridgeConfig): Boolean = config.commissionsModuleEnabled && config.commissionsHudEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean = CommissionsFeature.isHudVisible(config)

	override fun defaultY(context: GuiGraphicsExtractor): Float = 140f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		var width = 0
		var y = 0
		for ((text, color) in CommissionsFeature.hudLines(example)) {
			context.text(font, text, 0, y, color, true)
			width = maxOf(width, font.width(text))
			y += font.lineHeight + 1
		}
		return width.toFloat() to (y - 1).coerceAtLeast(font.lineHeight).toFloat()
	}
}
