package de.xclipsen.ircbridge

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.render.XclipsenRenderLayers
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.TextColor
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import kotlin.random.Random

/**
 * Commissions module for the mining islands: a HUD listing the active commissions with their progress and the blocks
 * still missing, a highlight of the blocks the active Mithril/Titanium commissions need, Mineshaft Portals marked with a
 * box and tracer ([MineshaftPortals]), and an optional auto-claim of finished commissions while the player has the
 * /commissions menu open (also for the Auto Miner's Royal Pigeon trip, [automationClaim]). The commission list itself
 * comes from the
 * shared [CommissionTracker]; the Next Block Advisor reads it too.
 */
object CommissionsFeature {
	private val geometryBuffers = XclipsenGeometryBuffers()
	private val geometryBuffers2 = XclipsenGeometryBuffers()
	private var tick = 0L
	private var active = false
	/** Ore families the scan looks for; [shown] is the part that is drawn (the advisor may need Titanium undrawn). */
	private var targets: Set<String> = emptySet()
	private var shown: Set<String> = emptySet()
	// Sliced scan of the cube around the player: a quarter of the slices per pass, swapped in when a sweep completes.
	private var scanCenter = BlockPos.ZERO
	/** Fixed per sweep: the full radius only when Titanium is a target, else Mithril's. */
	private var scanRadius = SCAN_RADIUS
	private var scanSlice = 0
	private val scanning = ArrayList<Pair<BlockPos, Int>>()
	private val scanningTitanium = ArrayList<Pair<BlockPos, Int>>()
	/** Highlighted blocks with their open faces (see [XclipsenWorldRenderUtils.openFaceMask]), found on tick. */
	private var highlighted: List<Pair<BlockPos, Int>> = emptyList()
	private val removed = HashSet<BlockPos>()
	private var lastClaimTick = 0L
	private var menuOpenedTick = 0L
	private var menuContainerId = -1
	/** The last clicked slot and its item; no further click until the server has changed that slot. */
	private var claimedSlot = -1
	private var claimClickTick = 0L
	private var claimedItem: ItemStack = ItemStack.EMPTY
	private var claims = 0
	/** Claim clicks so far (the Auto Miner counts a trip's claims from it). */
	val claimCount: Int get() = claims
	/**
	 * Set by the Auto Miner while its Royal Pigeon has opened /commissions: the auto-claim then clicks also with Auto
	 * Claim or the module off. The miner closes the menu once [menuClaim] says [MenuClaim.DONE].
	 */
	var automationClaim = false

	/** What the auto-claim sees in the open /commissions menu ([menuClaim]). */
	enum class MenuClaim { CLOSED, LOADING, CLAIMING, DONE }
	/** HUD lines as coloured segments, rebuilt on tick. */
	private var hudCache: List<List<Pair<String, Int>>> = emptyList()
	/** The commission list [hudCache] was built from: a new list (a claim read from the menu) rebuilds it at once. */
	private var hudSource: List<CommissionTracker.Commission>? = null

	fun onTick(client: Minecraft) {
		tick++
		val config = XclipsenIrcBridgeClient.instance?.config()
		val island = PickobulusHelperFeature.resolveMiningIsland()
		active = config?.commissionsModuleEnabled == true && island != null && client.player != null
		if (!active) {
			clearHighlights()
			MineshaftPortals.onTick(client, enabled = false)
			if (automationClaim) autoClaim(client) else menuContainerId = -1
			return
		}
		// Portals stand in the Glacite Tunnels, which belong to the Dwarven Mines island.
		MineshaftPortals.onTick(client, config!!.commissionsHighlightMineshaftPortals && island == IslandType.DWARVEN_MINES)
		if (tick % HUD_REFRESH_TICKS == 0L || CommissionTracker.commissions !== hudSource) {
			hudSource = CommissionTracker.commissions
			hudCache = buildHudLines()
		}
		if (config.commissionsAutoClaimEnabled || automationClaim) autoClaim(client) else menuContainerId = -1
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
		if (active) MineshaftPortals.render(context)
		if (!active || highlighted.isEmpty()) return
		val level = Minecraft.getInstance().level ?: return
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers.begin(context)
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
		matrices.popPose()
	}

	/** Visible Faces mode: only the open faces, depth-tested, so exactly the part of each block in sight is tinted. */
	private fun renderFaces(context: LevelRenderContext, level: net.minecraft.client.multiplayer.ClientLevel) {
		val cameraPos = context.levelState().cameraRenderState.pos
		val matrices = context.poseStack()
		val consumers = geometryBuffers2.begin(context)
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
		matrices.popPose()
	}

	/** Exposed Titanium blocks found by the last sweep and not mined since, for the advisor's walk-to targets. */
	fun titaniumBlocks(level: net.minecraft.world.level.Level): List<BlockPos> = highlighted.asSequence()
		.map { it.first }
		.filter { it !in removed && HypixelOres.family(level.getBlockState(it)) == CommissionTracker.Ore.TITANIUM.family }
		.toList()

	fun onWorldChange() {
		clearHighlights()
		MineshaftPortals.reset()
		menuContainerId = -1
		automationClaim = false
	}

	fun statusLine(): String =
		"active=$active, targets=${targets.joinToString().ifEmpty { "none" }}, highlighted=${highlighted.size - removed.size}, portals=${MineshaftPortals.count()}, claims=$claims${if (automationClaim) " (for the Auto Miner)" else ""}, " +
			"${CommissionTracker.statusLine()}, packets=container clicks only for auto-claim"

	/** HUD lines, rebuilt on tick rather than per frame. */
	fun hudLines(example: Boolean): List<List<Pair<String, Int>>> = if (example) EXAMPLE_LINES else hudCache

	/** Name, progress, and the blocks still missing when the amount is known. */
	private fun buildHudLines(): List<List<Pair<String, Int>>> {
		if (CommissionTracker.widgetMissing) return listOf(HEADER_LINE, listOf("Show the Commissions widget in /tab" to MUTED_COLOR))
		val config = XclipsenIrcBridgeClient.instance?.config()
		val showLeft = config?.commissionsHudShowLeft != false
		val shown = CommissionTracker.commissions.filter { !(it.done && config?.commissionsHudHideDone == true) }
		return listOf(HEADER_LINE) + shown.map { hudLine(it, showLeft) }
	}

	/**
	 * One commission as coloured segments: the name in its ore's colour (Mithril green, Titanium pale blue), the progress
	 * from red over gold to green, and the blocks still missing in yellow.
	 */
	private fun hudLine(commission: CommissionTracker.Commission, showLeft: Boolean): List<Pair<String, Int>> {
		val nameColor = when (commission.ore) {
			CommissionTracker.Ore.MITHRIL -> MITHRIL_NAME_COLOR
			CommissionTracker.Ore.TITANIUM -> TITANIUM_NAME_COLOR
			null -> TEXT_COLOR
		}
		if (commission.done) return listOf(commission.name to nameColor, "  " to TEXT_COLOR, "DONE" to DONE_COLOR)
		val percent = if (commission.percent % 1.0 == 0.0) "${commission.percent.toInt()}%" else "%.1f%%".format(commission.percent)
		val segments = mutableListOf(commission.name to nameColor, "  " to TEXT_COLOR, percent to progressColor(commission.percent))
		val left = commission.left
		val required = commission.required
		if (showLeft && left != null && required != null && required > 1) {
			segments += " · " to SEPARATOR_COLOR
			segments += "$left" to LEFT_COLOR
			segments += "/$required left" to MUTED_COLOR
		}
		return segments
	}

	private fun progressColor(percent: Double): Int {
		val rgb = if (percent < 50.0) {
			ClientColor.mix(PROGRESS_LOW, PROGRESS_MID, percent / 50.0)
		} else {
			ClientColor.mix(PROGRESS_MID, PROGRESS_HIGH, (percent - 50.0) / 50.0)
		}
		return ClientColor.argb(rgb, 255)
	}

	fun isHudVisible(config: BridgeConfig): Boolean =
		config.commissionsModuleEnabled && config.commissionsHudEnabled && PickobulusHelperFeature.resolveMiningIsland() != null

	private fun scanSlice(client: Minecraft) {
		val level = client.level ?: return
		val player = client.player ?: return
		if (scanSlice == 0) {
			scanCenter = player.blockPosition()
			scanRadius = if (CommissionTracker.Ore.TITANIUM.family in targets) SCAN_RADIUS else MITHRIL_RADIUS
			scanning.clear()
			scanningTitanium.clear()
		}
		val cursor = BlockPos.MutableBlockPos()
		val radius = scanRadius
		val sliceWidth = (radius * 2 + 1 + SCAN_SLICES - 1) / SCAN_SLICES
		val fromX = -radius + scanSlice * sliceWidth
		val toX = minOf(radius, fromX + sliceWidth - 1)
		for (dx in fromX..toX) for (dy in -radius..radius) for (dz in -radius..radius) {
			cursor.set(scanCenter.x + dx, scanCenter.y + dy, scanCenter.z + dz)
			val family = HypixelOres.family(level.getBlockState(cursor)) ?: continue
			if (family !in targets) continue
			// Mithril veins are large: only the exposed blocks close by are worth outlining.
			if (family == CommissionTracker.Ore.MITHRIL.family && maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy), kotlin.math.abs(dz)) > MITHRIL_RADIUS) continue
			if (FACES.none { (fx, fy, fz) -> level.getBlockState(cursor.offset(fx, fy, fz)).isAir }) continue
			val pos = cursor.immutable()
			val list = if (family == CommissionTracker.Ore.TITANIUM.family) scanningTitanium else scanning
			list += pos to XclipsenWorldRenderUtils.openFaceMask(level, pos)
		}
		scanSlice = (scanSlice + 1) % SCAN_SLICES
		if (scanSlice == 0) {
			// Separate limits, so a Mithril vein close by cannot crowd out the Titanium further away.
			highlighted = scanning.sortedBy { it.first.distSqr(scanCenter) }.take(MAX_HIGHLIGHTS) +
				scanningTitanium.sortedBy { it.first.distSqr(scanCenter) }.take(MAX_TITANIUM_HIGHLIGHTS)
			removed.clear()
		}
	}

	/**
	 * Claims finished commissions while the player has the /commissions menu open: one click on a commission whose lore
	 * says "Click to claim rewards!", with a short random pause before the first and between clicks.
	 */
	private fun autoClaim(client: Minecraft) {
		val menu = commissionsMenu(client)?.menu
		if (menu == null) {
			menuContainerId = -1
			return
		}
		if (menu.containerId != menuContainerId) {
			menuContainerId = menu.containerId
			menuOpenedTick = tick
			claimedSlot = -1
			lastClaimTick = tick + Random.nextLong(FIRST_CLAIM_MIN_TICKS, FIRST_CLAIM_MAX_TICKS)
			return
		}
		if (tick < lastClaimTick) return
		// A slow server reply must not lead to a second click on the same commission.
		if (claimPending(menu)) return
		val slot = claimableSlot(menu) ?: return
		val player = client.player ?: return
		val gameMode = client.gameMode ?: return
		GuiRecorder.noteAutomatedClick()
		claimedSlot = slot.index
		claimedItem = slot.item.copy()
		gameMode.handleContainerInput(menu.containerId, slot.index, 0, ContainerInput.PICKUP, player)
		claimClickTick = tick
		claims++
		lastClaimTick = tick + Random.nextLong(CLAIM_GAP_MIN_TICKS, CLAIM_GAP_MAX_TICKS)
	}

	/**
	 * The state of the open /commissions menu for the auto-claim: [MenuClaim.LOADING] until the auto-claim has seen it
	 * and its items have arrived, [MenuClaim.CLAIMING] while a finished commission is left or a click is unanswered.
	 */
	fun menuClaim(client: Minecraft): MenuClaim {
		val menu = commissionsMenu(client)?.menu ?: return MenuClaim.CLOSED
		if (menu.containerId != menuContainerId || menu.slots.none { it.container !is Inventory && !it.item.isEmpty }) return MenuClaim.LOADING
		return if (claimPending(menu) || claimableSlot(menu) != null) MenuClaim.CLAIMING else MenuClaim.DONE
	}

	fun isCommissionsMenu(screen: Screen?): Boolean =
		screen is AbstractContainerScreen<*> && ChatFormatting.stripFormatting(screen.title.string)?.trim() == MENU_TITLE

	private fun commissionsMenu(client: Minecraft): AbstractContainerScreen<*>? =
		client.gui.screen()?.takeIf(::isCommissionsMenu) as AbstractContainerScreen<*>?

	/**
	 * The server has not answered the last click yet: its commission still shows unchanged, or the client, which moves
	 * the item at once, still shows an empty slot or holds the item (at most [CLAIM_ANSWER_TICKS]).
	 */
	private fun claimPending(menu: AbstractContainerMenu): Boolean {
		if (claimedSlot !in menu.slots.indices) return false
		val item = menu.slots[claimedSlot].item
		return ItemStack.matches(item, claimedItem) ||
			((item.isEmpty || !menu.carried.isEmpty) && tick - claimClickTick < CLAIM_ANSWER_TICKS)
	}

	private fun claimableSlot(menu: AbstractContainerMenu): Slot? = menu.slots.firstOrNull { slot ->
		slot.container !is Inventory && slot.item.get(DataComponents.LORE)?.lines()?.any {
			ChatFormatting.stripFormatting(it.string).orEmpty().contains(CLAIM_TEXT)
		} == true
	}

	private fun clearHighlights() {
		highlighted = emptyList()
		removed.clear()
		scanning.clear()
		scanningTitanium.clear()
		scanSlice = 0
	}

	private val FACES = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 1, 0), Triple(0, -1, 0), Triple(0, 0, 1), Triple(0, 0, -1))
	private const val MENU_TITLE = "Commissions"
	private const val CLAIM_TEXT = "Click to claim rewards!"
	// Random pauses in ticks (upper bound exclusive): 100-200 ms before the first click, 150-250 ms between clicks, and
	// never before the server has answered the last one.
	private const val FIRST_CLAIM_MIN_TICKS = 2L
	private const val FIRST_CLAIM_MAX_TICKS = 5L
	private const val CLAIM_ANSWER_TICKS = 40L
	private const val CLAIM_GAP_MIN_TICKS = 3L
	private const val CLAIM_GAP_MAX_TICKS = 6L
	private const val SCAN_INTERVAL_TICKS = 5L
	private const val HUD_REFRESH_TICKS = 10L
	private const val SCAN_SLICES = 4
	private const val SCAN_RADIUS = 20
	private const val MITHRIL_RADIUS = 8
	private const val MAX_HIGHLIGHTS = 160
	private const val MAX_TITANIUM_HIGHLIGHTS = 64
	private const val LINE_WIDTH = 2.0f
	private const val BOX_INFLATE = 0.003
	/** Visible Faces fills each face solidly, like a recoloured block. */
	private const val FACE_ALPHA = 0.92f

	// Feature-local colours: white-blue for Titanium (polished diorite is pale), aqua-green for Mithril.
	private const val TITANIUM_COLOR = 0xE8F0FF
	private const val MITHRIL_COLOR = 0x3DFFC8
	private val HEADER_COLOR = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.AQUA)?.value ?: 0x55FFFF, 255)
	private val TEXT_COLOR = XclipsenUiTokens.TEXT_WHITE
	private val DONE_COLOR = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.GREEN)?.value ?: 0x55FF55, 255)
	private val MUTED_COLOR = XclipsenUiTokens.TEXT_MUTED
	// Commission HUD colours follow Minecraft's chat palette so the list reads like the tab widget it comes from.
	private val MITHRIL_NAME_COLOR = ClientColor.argb(0x5CE6B8, 255)
	private val TITANIUM_NAME_COLOR = ClientColor.argb(0xC8D8FF, 255)
	private val LEFT_COLOR = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.YELLOW)?.value ?: 0xFFFF55, 255)
	private val SEPARATOR_COLOR = ClientColor.argb(TextColor.fromLegacyFormat(ChatFormatting.DARK_GRAY)?.value ?: 0x555555, 255)
	private val PROGRESS_LOW = TextColor.fromLegacyFormat(ChatFormatting.RED)?.value ?: 0xFF5555
	private val PROGRESS_MID = TextColor.fromLegacyFormat(ChatFormatting.GOLD)?.value ?: 0xFFAA00
	private val PROGRESS_HIGH = TextColor.fromLegacyFormat(ChatFormatting.GREEN)?.value ?: 0x55FF55
	private val HEADER_LINE = listOf("Commissions" to HEADER_COLOR)
	private val EXAMPLE_LINES = listOf(
		HEADER_LINE,
		hudLine(CommissionTracker.Commission("Rampart's Quarry Mithril", 78.8, false, 250, CommissionTracker.Ore.MITHRIL, "Rampart's Quarry"), true),
		hudLine(CommissionTracker.Commission("Royal Mines Titanium", 50.0, false, 10, CommissionTracker.Ore.TITANIUM, "Royal Mines"), true),
		hudLine(CommissionTracker.Commission("Goblin Raid Slayer", 0.0, false, 20, null, null), true),
		hudLine(CommissionTracker.Commission("Lucky Raffle", 100.0, true, 20, null, null), true),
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
		for (line in CommissionsFeature.hudLines(example)) {
			var x = 0
			for ((text, color) in line) {
				context.text(font, text, x, y, color, true)
				x += font.width(text)
			}
			width = maxOf(width, x)
			y += font.lineHeight + 1
		}
		return width.toFloat() to (y - 1).coerceAtLeast(font.lineHeight).toFloat()
	}
}
