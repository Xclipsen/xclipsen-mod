# Freecam box picker

A client-side area picker: the camera leaves the player and flies freely, and the player picks a block box (two
corners) while looking at the area from above or from the side. Spot Farming uses it to set a spot's farm area. It is
not a general freecam: it exists only while a caller (the spot editor) has it open. There is no module or keybind for it.

Code: `freecam/FreecamBoxPicker.kt` (state, input, safety), `FreecamCamera.kt` (flight), `FreecamGeometry.kt`
(box, raycast, steps), `FreecamPickerRenderer.kt` (world box and HUD hint), mixins `mixin/Freecam*.kt`.

## Controls

| Input | Action |
|---|---|
| Movement keys (default WASD) | fly along the view direction; looking down does not dive |
| Jump / Sneak (Space / Shift) | up / down |
| Sprint key (Ctrl) | 3x faster while held |
| Mouse | look (vanilla sensitivity, cinematic camera and inverted axes apply) |
| Scroll | flight speed, 1 to 60 blocks/s (default 10, kept until the game restarts); in air mode the air distance |
| Left click | corner 1 at the target |
| Right click | corner 2 at the target |
| Middle click or Tab | air mode on/off: the target is the point N blocks ahead (N = 1..64, default 6) instead of the block under the crosshair |
| Enter (or keypad Enter) | confirm; only with both corners set, else the hint shows "Set both corners first" |
| Esc | cancel (the pause menu does not open) |
| Chat, command key, F1, F2, F3 (+ combinations), F11 | work as usual |

The target in block mode is the first block within 64 blocks whose outline the view ray passes, like vanilla's
crosshair target (fluids are ignored). The camera stays within a sphere around the player's eyes of the render
distance (32 to 256 blocks), where the client has chunks. Movement keys bound to mouse buttons 4 and up work too;
left, right and middle click are the picker's own controls.

The world shows the box (light faces, outline through walls), corner 1 in aqua, corner 2 in gold, the target (white,
yellow in air mode) and, with one corner set, a preview of the box to the target. The HUD hint (plain text with shadow,
top left) shows the title, both corners, the size (`X x Y x Z = volume`), the target, the speed and the controls with
the actual key names. Without a first-person camera type the picker draws its own crosshair.

## API

```kotlin
package de.xclipsen.ircbridge.freecam

object FreecamBoxPicker {
	val active: Boolean
	fun open(title: String, initial: Pair<BlockPos, BlockPos>?, onConfirm: (BlockPos, BlockPos) -> Unit, onCancel: () -> Unit): Boolean
	fun close(confirm: Boolean)
	fun addGuard(guard: () -> String?)
	fun currentBox(): PickedBox?
	fun statusLine(): String
	// read-only state: corner1, corner2, airMode, airDistance, hasTarget, targetX/Y/Z, cameraPosition, cameraYaw, cameraPitch
}

data class PickedBox(val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int) {
	val sizeX: Int; val sizeY: Int; val sizeZ: Int; val volume: Long; val min: BlockPos; val max: BlockPos
	companion object { fun of(a: BlockPos, b: BlockPos): PickedBox }
}
```

- Client thread only. `open` starts with the corners of `initial` (any order) or none and returns false, with a chat
  note, when it cannot start (see below).
- Exactly one callback runs when the picker closes, on the client thread, after its state was reset:
  `onConfirm(min, max)` with the normalized corners on Enter, otherwise `onCancel()` (Esc, `close(false)`, or an
  automatic close). `close(true)` without both corners behaves like `close(false)`.
- `open` closes the calling Xclipsen screen. To return to it, reopen it in the callbacks.
- `addGuard` adds a reason not to run, checked when opening and every tick while open (a reason closes the picker).
  Register it once at init.
- `statusLine()` is the `key=value` line for `/xclipsen dev freecam status`.
- `FreecamBoxPicker` is public, not internal, because the gametest source set drives it.

## Safety

The freecam is rendering and input routing only. The player keeps its position, rotation and input; nothing is sent
that would not be sent while standing still.

- **Player input**: right after `ClientInput.tick()` in `LocalPlayer.aiStep`, the input is replaced by the state at
  opening without any movement or jump (sneak and sprint flags are kept as they were, so the player does not stand
  up), the move vector is zero and a pending auto-jump is cleared.
- **Keys**: every key press is swallowed except the controls above and the chat, command, F1, F2, F3 and F11 keys. The
  picker's `keyPress` handler runs before the other HEAD handlers (`order = 900`), so Profiles keybinds, Farming
  Keybinds and mod keybinds see nothing. Releases always pass (they only release key mappings).
- **Mouse**: every press in game is swallowed (no attack, use, pick block, swing); the wheel never changes the
  hotbar slot; mouse look turns only the freecam.
- **Key mappings**: `Minecraft.handleKeybinds` is replaced while open: no hotbar, drop, swap, inventory, perspective
  or advancements key acts, and every queued click is dropped every tick and on close.
- **Rendering**: the camera is detached (the own player model shows), the first-person hand, vanilla's block
  outline and the head-in-block/water/fire overlays are hidden, and smart culling is off while the camera is inside a
  solid block. Frustum culling and chunk sections follow the camera.

### Refusals (`open` returns false)

Already open; no world, player or game mode; dead; a bot running (`HideonleafBot.isRunning`, `AutomationInput.active`
or a registered guard); riding; using an item; gliding; a loading overlay; a screen that must stay open (container
menus and any screen that is not the chat, the pause menu or an Xclipsen screen).

### Automatic close (cancel, with a chat note)

World change or disconnect, death, damage (hurt time or health drop), mounting, a server teleport
(`ClientPacketListener.handleMovePlayer`), a screen other than the chat or the pause menu (the pause menu may open
when the window loses focus), or a bot starting. Closing needs no restore step: the camera follows the player again on
the next frame, the mouse stays grabbed, and the player's input is read from the keys again.

## Hooks

| Mixin | Target | Why |
|---|---|---|
| `FreecamCameraMixin` | `Camera.alignWithEntity` (HEAD, cancel) | place the camera at the freecam (interpolated), detached |
| | `Camera.extractRenderState` (RETURN) | no first-person overlays; no smart culling inside solid blocks |
| `FreecamCameraAccessor` | `Camera.setPosition`, `setRotation`, `detached` | used by the above |
| `FreecamMouseHandlerMixin` | `MouseHandler.turnPlayer` (HEAD, cancel) | mouse look turns the freecam |
| | `MouseHandler.onButton` (HEAD, cancel presses, order 900) | corners and air mode; no attack/use/pick |
| | `MouseHandler.onScroll` (HEAD, cancel, order 900) | speed and air distance; no hotbar change |
| `FreecamMouseHandlerAccessor` | `accumulatedDX/DY` | the frame's mouse movement |
| `FreecamKeyboardHandlerMixin` | `KeyboardHandler.keyPress` (HEAD, cancel, order 900) | controls; swallow every other key |
| `FreecamMinecraftMixin` | `Minecraft.handleKeybinds` (HEAD, cancel) | no key mapping acts; keep chat, command, F1 |
| `FreecamLocalPlayerMixin` | `LocalPlayer.aiStep` after `ClientInput.tick()` | the player gets no movement input |
| `FreecamLocalPlayerAccessor`, `FreecamClientInputAccessor` | `autoJumpTime`, `moveVector` | used by the above |
| `FreecamGameRendererMixin` | `GameRenderer.renderItemInHand` (HEAD, cancel) | no hand in front of the freecam |
| `FreecamLevelExtractorMixin` | `LevelExtractor.extractBlockOutline` (RETURN) | hide vanilla's outline of the player's target |
| `FreecamClientPacketListenerMixin` | `ClientPacketListener.handleMovePlayer` (RETURN) | close on a server teleport |

The tick, disconnect, world-render and HUD callbacks are registered on the first `open`.

## Testing

- Unit tests `src/test/kotlin/de/xclipsen/ircbridge/freecam/`: box normalization, size and volume, look vector, air
  target, raycast (diagonals, own block, range), speed and air-distance steps, flight (easing, yaw-relative movement,
  diagonals, boost, sphere limit, interpolation, mouse look).
- Headless client: `scripts/client-screenshots.sh freecam-picker` (`docs/testing.md`). In the flat test world it
  records 60 ticks of standing still, opens the picker through a launcher button, flies back and up, sets corner 1 on
  the ground and corner 2 in air mode, presses hotbar, drop, swap, inventory, perspective and the wheel, confirms with
  Enter, checks that Enter without corners only warns and that Esc cancels without a pause menu, and that a server
  teleport, another screen and damage close it. It fails when the player moved or turned on client or server, or when the client sent
  a packet while the picker was open that it did not send while standing still (movement, rotation, input, hotbar,
  action, use, swing, interact, pick, container or chat packets are listed explicitly). Shots:
  `freecam-picker` (launcher), `-moved` (camera behind and above the player, target outline), `-corner1` (preview
  from corner 1 to the air target), `-box` (the confirmed box).
