package de.xclipsen.ircbridge.gametest

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import de.xclipsen.ircbridge.freecam.PickedBox
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.core.BlockPos
import net.minecraft.network.Connection
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The freecam box picker in the flat test world, opened through a launcher button like the spot editor will do: the
 * camera flies back and up (the own player model shows), corner 1 on the ground, corner 2 in air mode, then Enter. On
 * the way it presses the keys the picker must swallow (hotbar, drop, swap, inventory, perspective, wheel), checks
 * Enter without both corners and Esc (no pause menu), and that the player neither moved nor turned on client and
 * server. Every packet the client sends while the picker is open must also be sent while standing still.
 */
object FreecamScreenshots : ScreenshotProvider {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod_gametest")
	private const val LAUNCH_LABEL = "Pick area"

	/** Packets the client sends while standing still, besides those seen in the baseline (they are irregular). */
	private val ALLOWED = setOf(
		"ServerboundClientTickEndPacket",
		"ServerboundKeepAlivePacket",
		"ServerboundPongPacket",
		"ServerboundPingRequestPacket",
		"ServerboundChunkBatchReceivedPacket",
		"ServerboundMovePlayerPacket\$Pos",
		"ServerboundMovePlayerPacket\$StatusOnly",
	)

	/** Packets that would mean the picker moved, turned or acted for the player. */
	private val FORBIDDEN = setOf(
		"ServerboundMovePlayerPacket\$Rot",
		"ServerboundMovePlayerPacket\$PosRot",
		"ServerboundPlayerInputPacket",
		"ServerboundPlayerCommandPacket",
		"ServerboundSetCarriedItemPacket",
		"ServerboundPlayerActionPacket",
		"ServerboundUseItemPacket",
		"ServerboundUseItemOnPacket",
		"ServerboundSwingPacket",
		"ServerboundInteractPacket",
		"ServerboundPickItemFromBlockPacket",
		"ServerboundPickItemFromEntityPacket",
		"ServerboundContainerClickPacket",
		"ServerboundContainerClosePacket",
		"ServerboundChatPacket",
		"ServerboundChatCommandPacket",
	)

	// Results of the picker callbacks; written and read on the client thread.
	private var confirmed: Pair<BlockPos, BlockPos>? = null
	private var cancelCount = 0

	override fun registerScreenshots(screens: ScreenshotScreens) {
		screens.register(
			name = "freecam-picker",
			description = "Freecam box picker: camera flown away, corner 1 on the ground, corner 2 in air mode; " +
				"swallowed keys, Esc and Enter, no extra packets",
			needsWorld = true,
			script = { pickerScenario() },
		) { LauncherScreen() }
	}

	private fun ScreenshotDriver.pickerScenario() {
		context.setScreen { null }
		// Look south and a bit down, then let the rotation packet of that go out before the baseline starts.
		context.input.lookAt(0.0f, 25.0f)
		waitTicks(10)
		val probe = onClient { PacketProbe.install(it) }
		try {
			waitTicks(BASELINE_TICKS)
			val baseline = probe.drain().toSet()
			LOGGER.info("Freecam test: baseline packets while standing still: {}", baseline.sorted())
			val before = onClient { PlayerSnapshot.of(it) }

			onClient {
				confirmed = null
				cancelCount = 0
			}
			context.setScreen { LauncherScreen() }
			waitTicks(2)
			clickButton(LAUNCH_LABEL)
			waitTicks(2)
			expect(onClient { FreecamBoxPicker.active && it.gui.screen() == null }) { "the launcher button did not open the picker" }
			// Grabbing the mouse ignores the first move event; spend it so the turns below count.
			context.input.moveCursor(0.0, 0.0)
			val startYaw = onClient { FreecamBoxPicker.cameraYaw }

			// Back, up and a bit to the right, then look further down: the own player model comes into view.
			context.input.holdKeyFor(InputConstants.KEY_S, 14)
			context.input.holdKeyFor(InputConstants.KEY_SPACE, 12)
			context.input.holdKeyFor(InputConstants.KEY_D, 6)
			waitTicks(8)
			context.input.moveCursor(-60.0, 80.0)
			waitTicks(3)
			val moved = onClient { FreecamBoxPicker.cameraPosition }
			expect(moved.distanceTo(before.eye) > 6.0) { "the camera did not fly away (at $moved, eye ${before.eye})" }
			expect(onClient { FreecamBoxPicker.cameraYaw } != startYaw) { "mouse look did not turn the camera" }
			expect(onClient { FreecamBoxPicker.hasTarget && !FreecamBoxPicker.airMode }) { "no ground block under the crosshair" }
			capture("moved")

			context.input.pressMouse(InputConstants.MOUSE_BUTTON_LEFT)
			waitTicks(1)
			val first = onClient { FreecamBoxPicker.corner1 } ?: throw AssertionError("left click set no corner")
			expect(first.y == before.feet.y - 1) { "corner 1 $first is not on the ground below ${before.feet}" }

			// Keys the picker must swallow: nothing may change for the player.
			val slotBefore = onClient { it.player!!.inventory.selectedSlot }
			val cameraTypeBefore = onClient { it.options.cameraType }
			for (key in listOf(InputConstants.KEY_2, InputConstants.KEY_Q, InputConstants.KEY_F, InputConstants.KEY_E, InputConstants.KEY_F5)) {
				context.input.pressKey(key)
			}
			waitTicks(2)
			onClient { client ->
				expect(client.gui.screen() == null) { "a blocked key opened ${client.gui.screen()?.javaClass?.simpleName}" }
				expect(client.player!!.inventory.selectedSlot == slotBefore) { "a blocked key changed the hotbar slot" }
				expect(client.options.cameraType == cameraTypeBefore) { "F5 changed the perspective" }
				expect(FreecamBoxPicker.active) { "a blocked key closed the picker" }
			}

			// Turn left to look past corner 1, switch to air mode, push the air point out and set corner 2 there.
			context.input.moveCursor(-220.0, -110.0)
			waitTicks(2)
			context.input.pressKey(InputConstants.KEY_TAB)
			val distanceBefore = onClient { FreecamBoxPicker.airDistance }
			context.input.scroll(3.0)
			waitTicks(2)
			onClient {
				expect(FreecamBoxPicker.airMode) { "Tab did not switch to air mode" }
				expect(FreecamBoxPicker.airDistance == distanceBefore + 3) { "the wheel did not change the air distance" }
				expect(it.player!!.inventory.selectedSlot == slotBefore) { "the wheel changed the hotbar slot" }
			}
			capture("corner1")
			context.input.pressMouse(InputConstants.MOUSE_BUTTON_RIGHT)
			waitTicks(1)
			val second = onClient { FreecamBoxPicker.corner2 } ?: throw AssertionError("right click set no corner")
			expect(second.y > first.y) { "corner 2 $second in the air is not above corner 1 $first" }
			waitTicks(2)
			capture("box")

			context.input.pressKey(InputConstants.KEY_RETURN)
			waitTicks(2)
			val expected = PickedBox.of(first, second)
			onClient { client ->
				expect(!FreecamBoxPicker.active) { "Enter did not close the picker" }
				expect(confirmed == expected.min to expected.max) { "onConfirm got $confirmed instead of ${expected.min} .. ${expected.max}" }
				expect(cancelCount == 0) { "onCancel ran on confirm" }
				expect(client.gui.screen() == null) { "confirming opened ${client.gui.screen()?.javaClass?.simpleName}" }
			}

			// Enter without both corners only warns; Esc cancels without opening the pause menu.
			expect(onClient { launch() }) { "the picker did not reopen" }
			waitTicks(2)
			context.input.pressKey(InputConstants.KEY_RETURN)
			waitTicks(1)
			expect(onClient { FreecamBoxPicker.active }) { "Enter without corners closed the picker" }
			context.input.pressKey(InputConstants.KEY_ESCAPE)
			waitTicks(3)
			onClient { client ->
				expect(!FreecamBoxPicker.active) { "Esc did not close the picker" }
				expect(cancelCount == 1) { "onCancel ran $cancelCount times instead of once" }
				expect(client.gui.screen() == null) { "Esc opened ${client.gui.screen()?.javaClass?.simpleName}" }
			}

			waitTicks(5)
			val after = onClient { PlayerSnapshot.of(it) }
			expect(after == before) { "the player moved or turned: before $before, after $after" }

			val during = probe.drain()
			val unexpected = during.toSet() - baseline - ALLOWED
			val forbidden = during.toSet().intersect(FORBIDDEN)
			LOGGER.info("Freecam test: {} packets while the picker was open: {}", during.size, during.groupingBy { it }.eachCount())
			expect(forbidden.isEmpty()) { "the picker sent $forbidden" }
			expect(unexpected.isEmpty()) { "the picker sent packets not sent while standing still: $unexpected" }

			// Automatic closes, after the packet check (they make the server send and the client answer): a server
			// teleport, another screen, then damage.
			expectAutoClose("a server teleport", expectedCancels = 2) { serverCommand("tp @a ~ ~ ~") }
			expectAutoClose("another screen", expectedCancels = 3) { context.setScreen { LauncherScreen() } }
			context.setScreen { null }
			val gameMode = onClient { it.gameMode!!.playerMode.serializedName }
			if (gameMode != "survival") serverCommand("gamemode survival @a")
			waitTicks(3)
			expectAutoClose("damage", expectedCancels = 4) { serverCommand("damage @a[limit=1] 1") }
			if (gameMode != "survival") serverCommand("gamemode $gameMode @a")
			waitTicks(3)
			LOGGER.info("Freecam test: passed, box {} .. {} ({} blocks)", expected.min, expected.max, expected.volume)
		} finally {
			onClient {
				FreecamBoxPicker.close(false)
				probe.remove()
			}
		}
	}

	/** Reopens the picker, runs [trigger] and expects the picker to cancel by itself. */
	private fun ScreenshotDriver.expectAutoClose(what: String, expectedCancels: Int, trigger: ScreenshotDriver.() -> Unit) {
		expect(onClient { launch() }) { "the picker did not reopen before $what" }
		waitTicks(2)
		trigger()
		waitTicks(10)
		onClient {
			expect(!FreecamBoxPicker.active) { "$what did not close the picker" }
			expect(cancelCount == expectedCancels) { "onCancel ran $cancelCount times after $what, expected $expectedCancels" }
		}
	}

	/** Runs [command] with full permissions on the integrated server's thread. */
	private fun ScreenshotDriver.serverCommand(command: String) = onClient { client ->
		val server = checkNotNull(client.singleplayerServer) { "no integrated server" }
		server.execute { server.commands.performPrefixedCommand(server.createCommandSourceStack(), command) }
	}

	/** Opens the picker as the spot editor would; client thread. */
	private fun launch(): Boolean = FreecamBoxPicker.open(
		"Test area",
		null,
		onConfirm = { min, max -> confirmed = min to max },
		onCancel = { cancelCount++ },
	)

	private inline fun expect(condition: Boolean, message: () -> String) {
		if (!condition) throw AssertionError(message())
	}

	private const val BASELINE_TICKS = 60

	/** A local screen with one button, like the spot editor's "pick area" button. */
	private class LauncherScreen : Screen(Component.literal("Freecam picker test")) {
		override fun init() {
			addRenderableWidget(
				Button.builder(Component.literal(LAUNCH_LABEL)) { launch() }
					.bounds(width / 2 - 60, height / 2 - 10, 120, 20)
					.build(),
			)
		}

		override fun isPauseScreen(): Boolean = false
	}

	/** Where the player is and looks, on the client and on the integrated server. */
	private data class PlayerSnapshot(
		val clientPosition: List<Double>,
		val clientRotation: List<Float>,
		val serverPosition: List<Double>,
		val serverRotation: List<Float>,
	) {
		val eye get() = net.minecraft.world.phys.Vec3(clientPosition[0], clientPosition[1] + EYE_HEIGHT, clientPosition[2])
		val feet: BlockPos get() = BlockPos.containing(clientPosition[0], clientPosition[1], clientPosition[2])

		companion object {
			private const val EYE_HEIGHT = 1.62

			fun of(client: Minecraft): PlayerSnapshot {
				val player = checkNotNull(client.player)
				val server = checkNotNull(client.singleplayerServer?.playerList?.getPlayer(player.uuid)) { "no server player" }
				return PlayerSnapshot(
					listOf(player.x, player.y, player.z),
					listOf(player.yRot, player.xRot),
					listOf(server.x, server.y, server.z),
					listOf(server.yRot, server.xRot),
				)
			}
		}
	}

	/** Records the class of every packet the client writes to its connection (dev names, e.g. `ServerboundSwingPacket`). */
	private class PacketProbe(private val channel: Channel) : ChannelOutboundHandlerAdapter() {
		private val sent = ConcurrentLinkedQueue<String>()

		override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
			sent += msg.javaClass.name.substringAfterLast('.')
			super.write(ctx, msg, promise)
		}

		fun drain(): List<String> {
			val drained = ArrayList<String>()
			while (true) drained += sent.poll() ?: break
			return drained
		}

		fun remove() {
			if (channel.pipeline().get(NAME) === this) channel.pipeline().remove(NAME)
		}

		companion object {
			private const val NAME = "xclipsen_freecam_probe"

			/** The pipeline's last handler sees every packet first, as `Connection` writes through the channel. */
			fun install(client: Minecraft): PacketProbe {
				val connection = checkNotNull(client.connection) { "not connected" }.connection
				val field = Connection::class.java.getDeclaredField("channel")
				field.isAccessible = true
				val channel = field.get(connection) as Channel
				return PacketProbe(channel).also { channel.pipeline().addLast(NAME, it) }
			}
		}
	}
}
