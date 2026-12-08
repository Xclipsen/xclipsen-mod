package de.xclipsen.ircbridge.freecam

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.XclipsenMotion
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import de.xclipsen.ircbridge.mixin.FreecamCameraAccessor
import de.xclipsen.ircbridge.mixin.FreecamClientInputAccessor
import de.xclipsen.ircbridge.mixin.FreecamLocalPlayerAccessor
import de.xclipsen.ircbridge.mixin.KeyMappingAccessor
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.minecraft.ChatFormatting
import net.minecraft.client.Camera
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.Options
import net.minecraft.client.gui.components.ChatComponent.ChatMethod
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.util.SmoothDouble
import net.minecraft.world.entity.player.Input
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import org.slf4j.LoggerFactory
import java.util.Locale
import kotlin.math.sign

/**
 * Picks a block box (two corners) while looking at the area from a free-flying camera. Client-side only: the camera is
 * detached from the player, the player stays exactly where it is, and every game input (movement, hotbar, attack, use,
 * pick, drop, inventory, mod keybinds) is swallowed while the picker is open, so nothing is sent that would not be
 * sent while standing still. See `docs/freecam-picker.md` for controls and the safety rules.
 *
 * Client thread only. Public (not internal) because the gametest source set drives it.
 */
object FreecamBoxPicker {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_freecam")

	/** True while the picker owns the camera and the input. */
	var active = false
		private set

	/** Corners picked so far in this session; null when not set. */
	var corner1: BlockPos? = null
		private set
	var corner2: BlockPos? = null
		private set

	/** Air mode targets the point [airDistance] blocks in front of the camera instead of the block it looks at. */
	var airMode = false
		private set
	var airDistance = FreecamGeometry.DEFAULT_AIR_DISTANCE
		private set

	/** The block under the crosshair (or the air point), refreshed every frame; [hasTarget] is false when none is in range. */
	var hasTarget = false
		private set
	var targetX = 0
		private set
	var targetY = 0
		private set
	var targetZ = 0
		private set

	/** Base flight speed in blocks per second; kept between sessions of one game run. */
	val speedBlocksPerSecond: Double
		get() = camera.speed * TICKS_PER_SECOND

	/** The camera's position after the last client tick. */
	val cameraPosition: Vec3
		get() = Vec3(camera.x, camera.y, camera.z)

	val cameraYaw: Float
		get() = camera.yaw
	val cameraPitch: Float
		get() = camera.pitch

	private val camera = FreecamCamera()
	private val guards = ArrayList<() -> String?>()
	private var hooksRegistered = false

	private var title = ""
	private var onConfirm: ((BlockPos, BlockPos) -> Unit)? = null
	private var onCancel: (() -> Unit)? = null
	private var level: ClientLevel? = null
	private var player: LocalPlayer? = null
	private var lastHealth = 0.0f
	private var lastHurtTime = 0
	private var frozenInput: Input = Input.EMPTY
	private var openedAtMs = 0L

	private var heldMovement = 0
	private var pendingActions = 0
	private var scrollAccumulator = 0.0
	private val smoothTurnX = SmoothDouble()
	private val smoothTurnY = SmoothDouble()

	/**
	 * A key that closed the picker: its repeats are swallowed until it is released (at most [SWALLOW_MS]), so holding Esc
	 * or Enter cannot reach a screen the callback reopened or open the pause menu.
	 */
	private var swallowedKey = NO_KEY
	private var swallowedKeyUntilMs = 0L

	private val rayHit = FreecamGeometry.RayHit()
	private val probePos = BlockPos.MutableBlockPos()
	private var rayOriginX = 0.0
	private var rayOriginY = 0.0
	private var rayOriginZ = 0.0
	private var rayDirectionX = 0.0
	private var rayDirectionY = 0.0
	private var rayDirectionZ = 0.0
	private var rayFrom: Vec3? = null
	private var rayTo: Vec3? = null
	private val blockProbe = FreecamGeometry.BlockProbe(::isTargetBlock)

	/** A short note in the hint (e.g. "Set both corners first"), shown for [FLASH_MILLIS] on the shared motion clock. */
	private var flashText: String? = null
	private var flashSinceMs = 0L
	private var controlLines: List<String> = emptyList()

	/** HUD lines, rebuilt once per tick and on every change; read by [FreecamPickerRenderer]. */
	internal val hudLines = ArrayList<HudLine>(12)

	internal class HudLine(val text: String, val color: Int)

	/**
	 * Opens the picker titled [title], starting with the corners of [initial] when given. Exactly one callback runs when
	 * it closes, on the client thread: [onConfirm] with the normalized min and max corner when Enter confirms both
	 * corners, otherwise [onCancel] (Esc, or an automatic close such as damage or a world change). Returns false, with a
	 * chat note, when it cannot start: no world or player, dead, a bot running, riding, using an item, gliding, a menu
	 * or other screen open that must stay, or already open. An open Xclipsen screen (not a container menu) or the pause
	 * menu is closed; a chat screen that ran the opening command closes itself. Reopen your screen in the callbacks.
	 */
	fun open(
		title: String,
		initial: Pair<BlockPos, BlockPos>?,
		onConfirm: (BlockPos, BlockPos) -> Unit,
		onCancel: () -> Unit,
	): Boolean {
		val client = Minecraft.getInstance()
		if (!client.isSameThread) {
			LOGGER.warn("Area picker '{}' must be opened on the client thread", title)
			return false
		}
		val reason = refuseReason(client)
		if (reason != null) {
			chatNote(client, "Can't open the area picker: $reason.")
			LOGGER.info("Area picker '{}' refused: {}", title, reason)
			return false
		}
		val player = checkNotNull(client.player)
		val level = checkNotNull(client.level)
		ensureHooks()

		val partialTick = client.deltaTracker.getGameTimeDeltaPartialTick(true)
		val eye = player.getEyePosition(partialTick)
		camera.reset(eye.x, eye.y, eye.z, player.getViewYRot(partialTick), player.getViewXRot(partialTick))
		this.title = title.take(MAX_TITLE_LENGTH).filterNot(Char::isISOControl)
		this.onConfirm = onConfirm
		this.onCancel = onCancel
		this.level = level
		this.player = player
		corner1 = initial?.first?.immutable()
		corner2 = initial?.second?.immutable()
		airMode = false
		hasTarget = false
		lastHealth = player.health
		lastHurtTime = player.hurtTime
		// The player keeps standing (or sneaking) as it is; every movement flag is released.
		val current = player.input.keyPresses
		frozenInput = Input(false, false, false, false, false, current.shift(), current.sprint())
		heldMovement = 0
		pendingActions = 0
		scrollAccumulator = 0.0
		smoothTurnX.reset()
		smoothTurnY.reset()
		flashText = null
		controlLines = buildControlLines(client.options)
		openedAtMs = System.currentTimeMillis()
		active = true

		val screen = client.gui.screen()
		if (screen != null && screen !is ChatScreen) {
			// Closing grabs the mouse again; a chat screen that ran the opening command closes itself right after it.
			client.gui.setScreen(null)
		} else if (screen == null) {
			client.mouseHandler.grabMouse()
		}
		drainClicks(client.options)
		rebuildHud(client)
		LOGGER.info(
			"Area picker '{}' opened at {} with corners {} / {}",
			this.title, formatVec(eye), corner1?.toShortString() ?: "-", corner2?.toShortString() ?: "-",
		)
		return true
	}

	/** Closes the picker. [confirm] with both corners set calls onConfirm, anything else onCancel. No-op when closed. */
	fun close(confirm: Boolean) = finish(confirm, autoReason = null)

	/**
	 * Adds a check that keeps the picker from opening and closes it while it returns a reason, e.g. a bot of another
	 * module that must not run together with the freecam. Register once (at init); the check runs every tick.
	 */
	fun addGuard(guard: () -> String?) {
		guards += guard
	}

	/** `/xclipsen dev freecam status`: one `key=value, ...` line for DevStatusFormatter. */
	fun statusLine(): String {
		if (!active) return "active=false, speed=${formatSpeed()}, guards=${guards.size}"
		val target = if (hasTarget) "$targetX $targetY $targetZ" else "none"
		return "active=true, title=$title, open=${(System.currentTimeMillis() - openedAtMs) / 1000}s, " +
			"camera=${String.format(Locale.ROOT, "%.1f %.1f %.1f", camera.x, camera.y, camera.z)}, " +
			"corner1=${corner1?.let { "${it.x} ${it.y} ${it.z}" } ?: "none"}, corner2=${corner2?.let { "${it.x} ${it.y} ${it.z}" } ?: "none"}, " +
			"target=$target, airMode=$airMode, airDistance=$airDistance, speed=${formatSpeed()}, guards=${guards.size}"
	}

	/** The box of both corners, or null while one is missing. */
	fun currentBox(): PickedBox? {
		val first = corner1 ?: return null
		val second = corner2 ?: return null
		return PickedBox.of(first, second)
	}

	// ---- Mixin entry points (client thread) ----

	/** Camera.alignWithEntity: places the camera at the freecam. Returns true when vanilla's placement must be skipped. */
	internal fun applyCamera(target: Camera, partialTicks: Float): Boolean {
		if (!active || target !== Minecraft.getInstance().gameRenderer.mainCamera()) return false
		val x = camera.renderX(partialTicks)
		val y = camera.renderY(partialTicks)
		val z = camera.renderZ(partialTicks)
		val accessor = target as Any as FreecamCameraAccessor
		accessor.xclipsenSetRotation(camera.yaw, camera.pitch)
		accessor.xclipsenSetPosition(x, y, z)
		// Detached: the own player model renders, like in third person.
		accessor.xclipsenSetDetached(true)
		updateTarget(x, y, z)
		return true
	}

	/** Camera.extractRenderState: no first-person overlays of the player's head, and no smart culling inside a solid block. */
	internal fun adjustCameraRenderState(target: Camera, state: CameraRenderState) {
		if (!active || target !== Minecraft.getInstance().gameRenderer.mainCamera()) return
		state.isFirstPerson = false
		val level = level ?: return
		if (level.getBlockState(target.blockPosition()).isSolidRender) state.smartCull = false
	}

	/** MouseHandler.turnPlayer: mouse look turns the freecam with vanilla's sensitivity, smoothing and inversion. */
	internal fun onMouseTurn(accumulatedX: Double, accumulatedY: Double, mouseDelta: Double): Boolean {
		if (!active) return false
		val options = Minecraft.getInstance().options
		val base = options.sensitivity().get() * 0.6 + 0.2
		val sensitivity = base * base * base * 8.0
		val deltaX: Double
		val deltaY: Double
		if (options.smoothCamera) {
			deltaX = smoothTurnX.getNewDeltaValue(accumulatedX * sensitivity, mouseDelta * sensitivity)
			deltaY = smoothTurnY.getNewDeltaValue(accumulatedY * sensitivity, mouseDelta * sensitivity)
		} else {
			smoothTurnX.reset()
			smoothTurnY.reset()
			deltaX = accumulatedX * sensitivity
			deltaY = accumulatedY * sensitivity
		}
		camera.turn(
			if (options.invertMouseX().get()) -deltaX else deltaX,
			if (options.invertMouseY().get()) -deltaY else deltaY,
		)
		return true
	}

	/**
	 * MouseHandler.onButton: left and right click set the corners, middle click toggles air mode. Every press in game is
	 * swallowed (no attack, use or pick); releases pass, they only release key mappings.
	 */
	internal fun onMouseButton(button: Int, action: Int): Boolean {
		if (!active) return false
		val client = Minecraft.getInstance()
		if (action == InputConstants.RELEASE) {
			setHeld(client.options, InputConstants.Type.MOUSE.getOrCreate(button), false)
			return false
		}
		if (client.gui.screen() != null || client.gui.overlay() != null) return false
		if (!client.mouseHandler.isMouseGrabbed) {
			client.mouseHandler.grabMouse()
			return true
		}
		when (button) {
			InputConstants.MOUSE_BUTTON_LEFT -> setCorner(client, first = true)
			InputConstants.MOUSE_BUTTON_RIGHT -> setCorner(client, first = false)
			InputConstants.MOUSE_BUTTON_MIDDLE -> toggleAirMode(client)
			else -> setHeld(client.options, InputConstants.Type.MOUSE.getOrCreate(button), true)
		}
		return true
	}

	/** MouseHandler.onScroll: the wheel changes the speed, or the air distance in air mode; never the hotbar slot. */
	internal fun onScroll(xOffset: Double, yOffset: Double): Boolean {
		if (!active) return false
		val client = Minecraft.getInstance()
		if (client.gui.screen() != null || client.gui.overlay() != null || client.player == null) return false
		val discrete = client.options.discreteMouseScroll().get()
		val sensitivity = client.options.mouseWheelSensitivity().get()
		val raw = if (yOffset != 0.0) yOffset else -xOffset
		val scaled = (if (discrete) sign(raw) else raw) * sensitivity
		// Same accumulation as vanilla's ScrollWheelHandler: whole notches only, reset when the direction flips.
		if (scrollAccumulator != 0.0 && sign(scaled) != sign(scrollAccumulator)) scrollAccumulator = 0.0
		scrollAccumulator += scaled
		val steps = scrollAccumulator.toInt()
		if (steps == 0) return true
		scrollAccumulator -= steps
		if (airMode) {
			airDistance = FreecamGeometry.stepAirDistance(airDistance, steps)
		} else {
			camera.speed = FreecamGeometry.stepSpeed(camera.speed, steps)
		}
		rebuildHud(client)
		return true
	}

	/**
	 * KeyboardHandler.keyPress: Esc cancels, Enter confirms, Tab toggles air mode, movement keys fly the camera, the chat,
	 * command and hide-HUD keys keep working (run in the tick like vanilla). F3 and its combinations, F2 (screenshot) and
	 * F11 (fullscreen) pass to vanilla. Every other press is swallowed; releases always pass.
	 */
	internal fun onKey(action: Int, event: KeyEvent): Boolean {
		if (swallowedKey != NO_KEY && event.key() == swallowedKey) {
			if (action == InputConstants.RELEASE || System.currentTimeMillis() > swallowedKeyUntilMs) {
				swallowedKey = NO_KEY
			} else {
				return true
			}
		}
		if (!active) return false
		val client = Minecraft.getInstance()
		val options = client.options
		if (action == InputConstants.RELEASE) {
			setHeld(options, InputConstants.getKey(event), false)
			return false
		}
		if (client.gui.screen() != null || client.gui.overlay() != null) return false
		if (event.isEscape) {
			swallowUntilReleased(event)
			finish(confirm = false, autoReason = null)
			return true
		}
		if (event.isConfirmation) {
			if (action == InputConstants.PRESS) {
				if (currentBox() == null) {
					flash(client, "Set both corners first")
				} else {
					swallowUntilReleased(event)
					finish(confirm = true, autoReason = null)
				}
			}
			return true
		}
		if (options.keyDebugModifier.isDown || options.keyDebugModifier.matches(event) || options.keyDebugOverlay.matches(event) ||
			options.keyScreenshot.matches(event) || options.keyFullscreen.matches(event)
		) {
			return false
		}
		if (event.key() == InputConstants.KEY_TAB) {
			if (action == InputConstants.PRESS) toggleAirMode(client)
			return true
		}
		if (setHeld(options, InputConstants.getKey(event), true)) return true
		if (action == InputConstants.PRESS) {
			when {
				options.keyToggleGui.matches(event) -> pendingActions = pendingActions or ACTION_TOGGLE_HUD
				options.keyChat.matches(event) -> pendingActions = pendingActions or ACTION_OPEN_CHAT
				options.keyCommand.matches(event) -> pendingActions = pendingActions or ACTION_OPEN_COMMAND
			}
		}
		return true
	}

	private fun swallowUntilReleased(event: KeyEvent) {
		swallowedKey = event.key()
		swallowedKeyUntilMs = System.currentTimeMillis() + SWALLOW_MS
	}

	/** Minecraft.handleKeybinds: replaced while open; runs the kept actions and drops every queued key click. */
	internal fun onHandleKeybinds(): Boolean {
		if (!active) return false
		val client = Minecraft.getInstance()
		val actions = pendingActions
		pendingActions = 0
		drainClicks(client.options)
		if (actions and ACTION_TOGGLE_HUD != 0) client.gui.hud.toggle()
		if (actions and ACTION_OPEN_CHAT != 0) {
			client.gui.openChatScreen(ChatMethod.MESSAGE)
		} else if (actions and ACTION_OPEN_COMMAND != 0) {
			client.gui.openChatScreen(ChatMethod.COMMAND)
		}
		return true
	}

	/** LocalPlayer.aiStep, right after ClientInput.tick(): the player gets no movement, jump or auto-jump input. */
	internal fun holdPlayerInput(target: LocalPlayer) {
		if (!active || target !== player) return
		target.input.keyPresses = frozenInput
		(target.input as Any as FreecamClientInputAccessor).xclipsenSetMoveVector(Vec2.ZERO)
		(target as Any as FreecamLocalPlayerAccessor).xclipsenSetAutoJumpTime(0)
	}

	/** GameRenderer.renderItemInHand: no first-person hand while the camera is elsewhere. */
	internal fun hidesHand(): Boolean = active

	/** ClientPacketListener.handleMovePlayer (client thread): the server moved the player, so the area may be elsewhere. */
	internal fun onServerTeleport() {
		if (active) finish(confirm = false, autoReason = "the server moved you")
	}

	// ---- Tick and state ----

	private fun ensureHooks() {
		if (hooksRegistered) return
		hooksRegistered = true
		ClientTickEvents.END_CLIENT_TICK.register(::onEndTick)
		ClientPlayConnectionEvents.DISCONNECT.register { _, client ->
			client.execute { if (active) finish(confirm = false, autoReason = "you disconnected") }
		}
		LevelRenderEvents.COLLECT_SUBMITS.register { context -> FreecamPickerRenderer.render(context) }
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("xclipsen", "freecam_picker")) { context, _ ->
			FreecamPickerRenderer.renderHud(context)
		}
	}

	private fun onEndTick(client: Minecraft) {
		if (!active) return
		val reason = autoCloseReason(client)
		if (reason != null) {
			finish(confirm = false, autoReason = reason)
			return
		}
		val player = checkNotNull(player)
		lastHealth = player.health
		lastHurtTime = player.hurtTime

		if (client.gui.screen() != null || !client.isWindowActive) heldMovement = 0
		if (client.isPaused) {
			camera.hold()
		} else {
			val eye = player.getEyePosition(1.0f)
			camera.tick(
				forward = axis(MOVE_FORWARD, MOVE_BACK),
				strafe = axis(MOVE_LEFT, MOVE_RIGHT),
				vertical = axis(MOVE_UP, MOVE_DOWN),
				boost = heldMovement and MOVE_BOOST != 0,
				anchorX = eye.x,
				anchorY = eye.y,
				anchorZ = eye.z,
				maxDistance = FreecamGeometry.maxCameraDistance(client.options.effectiveRenderDistance),
			)
		}
		rebuildHud(client)
	}

	private fun refuseReason(client: Minecraft): String? {
		val player = client.player
		return when {
			active -> "it is already open"
			player == null || client.level == null || client.gameMode == null -> "you are not in a world"
			player.isDeadOrDying -> "you are dead"
			else -> botReason() ?: when {
				player.isPassenger -> "you are riding something"
				player.isUsingItem -> "you are using an item"
				player.isFallFlying -> "you are gliding"
				client.gui.overlay() != null -> "the game is still loading"
				!canCloseScreen(client.gui.screen()) -> "close the open menu first"
				else -> null
			}
		}
	}

	private fun autoCloseReason(client: Minecraft): String? {
		val player = client.player
		val screen = client.gui.screen()
		return when {
			client.level == null || client.level !== level || player == null || player !== this.player || player.isRemoved ->
				"the world changed"
			player.isDeadOrDying -> "you died"
			player.hurtTime > lastHurtTime || player.health < lastHealth -> "you took damage"
			player.isPassenger -> "you started riding something"
			screen != null && screen !is ChatScreen && screen !is PauseScreen -> "a menu opened"
			else -> botReason()
		}
	}

	private fun botReason(): String? {
		if (HideonleafBot.isRunning || AutomationInput.active) return "a bot is running"
		for (guard in guards) {
			val reason = runCatching(guard).getOrElse { error ->
				LOGGER.warn("Area picker guard failed", error)
				null
			}
			if (reason != null) return reason
		}
		return null
	}

	/** Screens the picker may close when it opens: the chat, the pause menu, and Xclipsen's own non-container screens. */
	private fun canCloseScreen(screen: Screen?): Boolean = when (screen) {
		null, is ChatScreen, is PauseScreen -> true
		is AbstractContainerScreen<*> -> false
		else -> screen.javaClass.name.startsWith(OWN_SCREEN_PACKAGE)
	}

	private fun finish(confirm: Boolean, autoReason: String?) {
		if (!active) return
		val client = Minecraft.getInstance()
		val box = if (confirm) currentBox() else null
		val confirmCallback = onConfirm
		val cancelCallback = onCancel
		val closedTitle = title
		active = false
		onConfirm = null
		onCancel = null
		level = null
		player = null
		heldMovement = 0
		pendingActions = 0
		hasTarget = false
		rayFrom = null
		rayTo = null
		flashText = null
		hudLines.clear()
		drainClicks(client.options)
		if (autoReason != null) chatNote(client, "Area picker closed: $autoReason.")
		LOGGER.info(
			"Area picker '{}' {}",
			closedTitle,
			when {
				box != null -> "confirmed ${box.min.toShortString()} .. ${box.max.toShortString()} (${box.volume} blocks)"
				autoReason != null -> "closed: $autoReason"
				else -> "cancelled"
			},
		)
		try {
			if (box != null) confirmCallback?.invoke(box.min, box.max) else cancelCallback?.invoke()
		} catch (error: RuntimeException) {
			LOGGER.error("Area picker '{}' callback failed", closedTitle, error)
		}
	}

	private fun setCorner(client: Minecraft, first: Boolean) {
		if (!hasTarget) {
			flash(client, "No block in range: fly closer or use air mode")
			return
		}
		val pos = BlockPos(targetX, targetY, targetZ)
		if (first) corner1 = pos else corner2 = pos
		rebuildHud(client)
	}

	private fun toggleAirMode(client: Minecraft) {
		airMode = !airMode
		rebuildHud(client)
	}

	/** Sets or clears the held flag of the movement mapping bound to [key]; true when one matched. */
	private fun setHeld(options: Options, key: InputConstants.Key, down: Boolean): Boolean {
		val flag = when {
			options.keyUp.matches(key) -> MOVE_FORWARD
			options.keyDown.matches(key) -> MOVE_BACK
			options.keyLeft.matches(key) -> MOVE_LEFT
			options.keyRight.matches(key) -> MOVE_RIGHT
			options.keyJump.matches(key) -> MOVE_UP
			options.keyShift.matches(key) -> MOVE_DOWN
			options.keySprint.matches(key) -> MOVE_BOOST
			else -> return false
		}
		heldMovement = if (down) heldMovement or flag else heldMovement and flag.inv()
		return true
	}

	private fun axis(positive: Int, negative: Int): Float {
		var value = 0.0f
		if (heldMovement and positive != 0) value += 1.0f
		if (heldMovement and negative != 0) value -= 1.0f
		return value
	}

	private fun drainClicks(options: Options) {
		for (mapping in options.keyMappings) (mapping as Any as KeyMappingAccessor).xclipsenSetClickCount(0)
	}

	private fun updateTarget(x: Double, y: Double, z: Double) {
		val level = level ?: run {
			hasTarget = false
			return
		}
		val directionX = FreecamGeometry.lookX(camera.yaw, camera.pitch)
		val directionY = FreecamGeometry.lookY(camera.pitch)
		val directionZ = FreecamGeometry.lookZ(camera.yaw, camera.pitch)
		if (airMode) {
			targetX = FreecamGeometry.airCoordinate(x, directionX, airDistance)
			targetY = FreecamGeometry.airCoordinate(y, directionY, airDistance).coerceIn(level.minY, level.maxY)
			targetZ = FreecamGeometry.airCoordinate(z, directionZ, airDistance)
			hasTarget = true
			return
		}
		rayOriginX = x
		rayOriginY = y
		rayOriginZ = z
		rayDirectionX = directionX
		rayDirectionY = directionY
		rayDirectionZ = directionZ
		rayFrom = null
		rayTo = null
		hasTarget = FreecamGeometry.raycast(x, y, z, directionX, directionY, directionZ, FreecamGeometry.PICK_RANGE, blockProbe, rayHit)
		if (hasTarget) {
			targetX = rayHit.x
			targetY = rayHit.y
			targetZ = rayHit.z
		}
	}

	/** Blocks with an outline the ray passes through, like vanilla's crosshair target (fluids are ignored). */
	private fun isTargetBlock(x: Int, y: Int, z: Int): Boolean {
		val level = level ?: return false
		probePos.set(x, y, z)
		val state = level.getBlockState(probePos)
		if (state.isAir) return false
		val shape = state.getShape(level, probePos)
		if (shape.isEmpty) return false
		if (shape === FULL_BLOCK) return true
		val from = rayFrom ?: Vec3(rayOriginX, rayOriginY, rayOriginZ).also { rayFrom = it }
		val range = FreecamGeometry.PICK_RANGE
		val to = rayTo ?: Vec3(rayOriginX + rayDirectionX * range, rayOriginY + rayDirectionY * range, rayOriginZ + rayDirectionZ * range)
			.also { rayTo = it }
		return shape.clip(from, to, probePos) != null
	}

	private fun flash(client: Minecraft, message: String) {
		flashText = message
		flashSinceMs = XclipsenMotion.now()
		rebuildHud(client)
	}

	private fun rebuildHud(client: Minecraft) {
		hudLines.clear()
		if (!active) return
		hudLines += HudLine(title.ifBlank { "Pick an area" }, FreecamPickerRenderer.TITLE_COLOR)
		hudLines += HudLine(cornerText(1, corner1, "left click"), FreecamPickerRenderer.CORNER_1_COLOR)
		hudLines += HudLine(cornerText(2, corner2, "right click"), FreecamPickerRenderer.CORNER_2_COLOR)
		val box = currentBox()
		val preview = box ?: run {
			val corner = corner1 ?: corner2
			if (corner != null && hasTarget) PickedBox.of(corner.x, corner.y, corner.z, targetX, targetY, targetZ) else null
		}
		hudLines += if (preview != null) {
			HudLine(
				"${if (box == null) "Size with target" else "Size"}: ${preview.sizeX} x ${preview.sizeY} x ${preview.sizeZ} = " +
					"${preview.volume} blocks",
				if (box == null) FreecamPickerRenderer.MUTED_COLOR else FreecamPickerRenderer.TEXT_COLOR,
			)
		} else {
			HudLine("Size: set both corners", FreecamPickerRenderer.MUTED_COLOR)
		}
		hudLines += when {
			!hasTarget -> HudLine("Target: no block within ${FreecamGeometry.PICK_RANGE.toInt()} blocks", FreecamPickerRenderer.MUTED_COLOR)
			airMode -> HudLine("Target: $targetX, $targetY, $targetZ (air, $airDistance blocks ahead)", FreecamPickerRenderer.AIR_COLOR)
			else -> HudLine("Target: $targetX, $targetY, $targetZ", FreecamPickerRenderer.TEXT_COLOR)
		}
		hudLines += HudLine("Speed: ${formatSpeed()} blocks/s", FreecamPickerRenderer.MUTED_COLOR)
		for (line in controlLines) hudLines += HudLine(line, FreecamPickerRenderer.MUTED_COLOR)
		val flash = flashText
		if (flash != null && XclipsenMotion.isRunning(flashSinceMs, FLASH_MILLIS)) hudLines += HudLine(flash, FreecamPickerRenderer.ERROR_COLOR)
		FreecamPickerRenderer.measure(client, hudLines)
	}

	private fun buildControlLines(options: Options): List<String> {
		fun name(mapping: KeyMapping): String = mapping.translatedKeyMessage.string
		val move = listOf(options.keyUp, options.keyLeft, options.keyDown, options.keyRight).joinToString("") { name(it) }
		return listOf(
			"$move: fly · ${name(options.keyJump)}/${name(options.keyShift)}: up/down · ${name(options.keySprint)}: faster",
			"Left/right click: corner 1/2 · Middle click or Tab: air mode",
			"Scroll: speed (air mode: distance) · Enter: confirm · Esc: cancel",
		)
	}

	private fun cornerText(index: Int, corner: BlockPos?, control: String): String =
		if (corner == null) "Corner $index: not set ($control)" else "Corner $index: ${corner.x}, ${corner.y}, ${corner.z}"

	private fun formatSpeed(): String = String.format(Locale.ROOT, "%.1f", speedBlocksPerSecond)

	private fun formatVec(vec: Vec3): String = String.format(Locale.ROOT, "%.1f, %.1f, %.1f", vec.x, vec.y, vec.z)

	private fun chatNote(client: Minecraft, message: String) {
		client.player?.sendSystemMessage(Component.literal("[Xclipsen] $message").withStyle(ChatFormatting.YELLOW))
	}

	private val FULL_BLOCK = Shapes.block()
	private const val OWN_SCREEN_PACKAGE = "de.xclipsen."
	private const val TICKS_PER_SECOND = 20.0
	private const val MAX_TITLE_LENGTH = 64
	private const val FLASH_MILLIS = 3_000L
	private const val NO_KEY = Int.MIN_VALUE
	private const val SWALLOW_MS = 1500L
	private const val ACTION_TOGGLE_HUD = 1
	private const val ACTION_OPEN_CHAT = 2
	private const val ACTION_OPEN_COMMAND = 4
	private const val MOVE_FORWARD = 1
	private const val MOVE_BACK = 2
	private const val MOVE_LEFT = 4
	private const val MOVE_RIGHT = 8
	private const val MOVE_UP = 16
	private const val MOVE_DOWN = 32
	private const val MOVE_BOOST = 64
}
