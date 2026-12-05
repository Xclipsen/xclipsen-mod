package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import java.time.Instant

/**
 * Records a timeline of container menus for the GUI Scanner: every server slot update, every container
 * click (user or mod), chat lines and feature notes, written as one JSON report when the recording stops.
 */
object GuiRecorder {
	private const val MAX_EVENTS = 15_000
	private const val MAX_DURATION_MS = 15 * 60_000L
	private const val MAX_LORE_LINES = 30
	private const val MAX_NOTE_CHARS = 512

	enum class StartResult { STARTED, ALREADY_RUNNING, NO_WORLD }

	private class Session(val startedAt: Instant, val startedAtMs: Long, val context: Map<String, Any?>) {
		val events = ArrayList<Map<String, Any?>>()
		val lastStacks = HashMap<Int, ItemStack>()
		var screen: AbstractContainerScreen<*>? = null
		var ticks = 0
		var droppedEvents = 0
		var automatedClickPending = false
	}

	private var session: Session? = null

	fun isRecording(): Boolean = session != null

	fun eventCount(): Int = session?.events?.size ?: 0

	fun start(client: Minecraft): StartResult {
		if (session != null) return StartResult.ALREADY_RUNNING
		client.player ?: return StartResult.NO_WORLD
		session = Session(Instant.now(), System.currentTimeMillis(), WorldScanAnalyzer.contextSnapshot(client))
		(client.gui.screen() as? AbstractContainerScreen<*>)?.let { keyframe(it) }
		return StartResult.STARTED
	}

	/** Stops the recording and writes it in the background; returns false when nothing was recording. */
	fun stop(client: Minecraft, reason: String, onWritten: (String) -> Unit): Boolean {
		val current = session ?: return false
		session = null
		val stoppedAtMs = System.currentTimeMillis()
		val report: MutableMap<String, Any?> = linkedMapOf(
			"schemaVersion" to 1,
			"reportType" to "gui-recording",
			"generatedAt" to current.startedAt.toString(),
			"generator" to WorldScanAnalyzer.generatorSnapshot(),
			"recording" to linkedMapOf(
				"stopReason" to reason,
				"durationMs" to stoppedAtMs - current.startedAtMs,
				"clientTicks" to current.ticks,
				"events" to current.events.size,
				"droppedEvents" to current.droppedEvents,
			),
			"context" to current.context,
			"events" to current.events,
		)
		WorldScanAnalyzer.writeGuiRecording(client, current.startedAt, report) { path ->
			onWritten(
				if (path == null) "Could not write the GUI recording."
				else "GUI recording saved: ${current.events.size} events. Report: ${path.toAbsolutePath()}",
			)
		}
		return true
	}

	fun onTick(client: Minecraft) {
		val current = session ?: return
		current.ticks++
		if (System.currentTimeMillis() - current.startedAtMs > MAX_DURATION_MS || current.events.size >= MAX_EVENTS) {
			stop(client, "limit reached", ::announce)
			return
		}
		val screen = client.gui.screen() as? AbstractContainerScreen<*>
		if (screen === current.screen) return
		if (screen == null) {
			current.screen = null
			current.lastStacks.clear()
			add(current, "screenClosed", linkedMapOf())
		} else {
			keyframe(screen)
		}
	}

	fun onSlotSet(menu: AbstractContainerMenu, slotId: Int, stack: ItemStack) {
		val current = session ?: return
		if (current.screen?.menu !== menu || slotId !in menu.slots.indices || menu.slots[slotId].container is Inventory) return
		val previous = current.lastStacks[slotId]
		if (previous != null && ItemStack.matches(previous, stack)) return
		if (previous == null && stack.isEmpty) return
		current.lastStacks[slotId] = stack.copy()
		add(current, "slot", linkedMapOf("containerId" to menu.containerId, "slot" to slotId, "item" to itemSnapshot(stack)))
	}

	fun onContentsInitialized(menu: AbstractContainerMenu) {
		val current = session ?: return
		val screen = current.screen ?: return
		if (screen.menu === menu) keyframe(screen, "contents")
	}

	fun onContainerInput(containerId: Int, slotId: Int, button: Int, input: ContainerInput) {
		val current = session ?: return
		val source = if (current.automatedClickPending) "mod" else "user"
		current.automatedClickPending = false
		add(current, "click", linkedMapOf("containerId" to containerId, "slot" to slotId, "button" to button, "input" to input.name, "source" to source))
	}

	/** Marks the next container click as sent by a mod feature instead of the player. */
	fun noteAutomatedClick() {
		session?.automatedClickPending = true
	}

	fun onChat(message: Component) {
		val current = session ?: return
		add(current, "chat", linkedMapOf("text" to WorldScanAnalyzer.formattedComponent(message)))
	}

	fun note(source: String, text: () -> String) {
		val current = session ?: return
		add(current, "note", linkedMapOf("source" to source, "text" to text().take(MAX_NOTE_CHARS)))
	}

	fun statusLine(): String = session?.let { "recording, events=${it.events.size}, ticks=${it.ticks}" } ?: "idle"

	private fun keyframe(screen: AbstractContainerScreen<*>, type: String = "screen") {
		val current = session ?: return
		current.screen = screen
		current.lastStacks.clear()
		val menu = screen.menu
		val slots = menu.slots.withIndex()
			.filter { (_, slot) -> slot.container !is Inventory && slot.hasRawItem() }
			.map { (index, slot) ->
				current.lastStacks[index] = slot.raw.copy()
				linkedMapOf("slot" to index, "item" to itemSnapshot(slot.raw))
			}
		add(
			current,
			type,
			linkedMapOf(
				"title" to WorldScanAnalyzer.formattedComponent(screen.title),
				"containerId" to menu.containerId,
				"menuSlots" to menu.slots.count { it.container !is Inventory },
				"slots" to slots,
			),
		)
	}

	private fun add(current: Session, type: String, data: MutableMap<String, Any?>) {
		if (current.events.size >= MAX_EVENTS) {
			current.droppedEvents++
			return
		}
		val event = linkedMapOf<String, Any?>("t" to System.currentTimeMillis() - current.startedAtMs, "tick" to current.ticks, "type" to type)
		event.putAll(data)
		current.events += event
	}

	private fun itemSnapshot(stack: ItemStack): Map<String, Any?>? {
		if (stack.isEmpty) return null
		val lore = stack.get(DataComponents.LORE)?.lines().orEmpty()
		return linkedMapOf(
			"id" to BuiltInRegistries.ITEM.getKey(stack.item).toString(),
			"count" to stack.count,
			"name" to WorldScanAnalyzer.formattedComponent(stack.hoverName),
			"lore" to lore.take(MAX_LORE_LINES).map(WorldScanAnalyzer::formattedComponent),
			"glint" to stack.hasFoil(),
		)
	}

	fun announce(message: String) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.AQUA))
	}
}
