package de.xclipsen.testmod

import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.SimpleMenuProvider
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * The kit's Nether Star opens this server-side chest: the [SimSettings] worth changing while testing, as items.
 * Left/right click raises/lowers a number (or cycles a choice), a click toggles a switch, shift-click resets to the
 * Hypixel default. Nothing in it can be taken; every change is applied live and saved like `/hlt set`.
 */
object SimMenu {
	private const val ROWS = 4
	private const val SIZE = ROWS * 9
	private const val DESCRIPTION_WIDTH = 34
	private val TITLE: Component = Component.literal("Sim Settings")

	private sealed class Entry(val slot: Int, val icon: Item, val label: String)

	/** [step] is the left/right click change for numbers; ignored for switches and choices. */
	private class SettingEntry(slot: Int, icon: Item, label: String, val setting: SimSettings.Setting<*>, val step: Double = 0.0) :
		Entry(slot, icon, label)

	private class ActionEntry(slot: Int, icon: Item, label: String, val lore: List<String>, val shiftOnly: Boolean, val run: (ServerPlayer) -> String) :
		Entry(slot, icon, label)

	private val entries: List<Entry> = listOf(
		// Player
		SettingEntry(10, Items.SUGAR, "Speed", SimSettings.SPEED, 25.0),
		SettingEntry(11, Items.RABBIT_FOOT, "Jump Boost", SimSettings.JUMP_BOOST, 1.0),
		SettingEntry(12, Items.FEATHER, "Flight", SimSettings.FLIGHT),
		SettingEntry(13, Items.ENDER_EYE, "Night Vision", SimSettings.NIGHT_VISION),
		SettingEntry(14, Items.TOTEM_OF_UNDYING, "God Mode", SimSettings.GOD_MODE),
		SettingEntry(15, Items.HAY_BLOCK, "Fall Damage", SimSettings.FALL_DAMAGE),
		SettingEntry(16, Items.LAPIS_LAZULI, "Infinite Mana", SimSettings.INFINITE_MANA),
		// Trees
		SettingEntry(19, Items.COBWEB, "Mining Fatigue", SimSettings.TREE_MINING_FATIGUE),
		SettingEntry(20, Items.OAK_LOG, "Logs per Hit", SimSettings.TREE_LOGS_PER_HIT, 5.0),
		SettingEntry(21, Items.SHEARS, "Fell at", SimSettings.TREE_COMPLETION_FRACTION, 0.05),
		SettingEntry(22, Items.OAK_SAPLING, "Regrow Delay", SimSettings.TREE_REGROW_DELAY, 100.0),
		SettingEntry(23, Items.MANGROVE_PROPAGULE, "Mangrove Wrong Style", SimSettings.TREE_WRONG_STYLE),
		ActionEntry(25, Items.BONE_MEAL, "Regrow All Trees", listOf("§7Every tree stands complete again."), shiftOnly = false) { player ->
			TreeSimulation.regrow(player.level().server, null)
		},
		// World and lag
		SettingEntry(28, Items.CLOCK, "Time", SimSettings.TIME_LOCK),
		SettingEntry(29, Items.WATER_BUCKET, "Weather", SimSettings.WEATHER_LOCK),
		SettingEntry(30, Items.REPEATER, "Input Latency", SimSettings.INPUT_LATENCY, 1.0),
		ActionEntry(34, Items.BARRIER, "Reset All to Hypixel", listOf("§7Every sim setting back to its default."), shiftOnly = true) { _ ->
			SimSettings.resetAll()
			"§aAll sim settings reset to the Hypixel defaults."
		},
	)

	fun open(player: ServerPlayer) {
		player.openMenu(SimpleMenuProvider({ id, inventory, _ -> Menu(id, inventory) }, TITLE))
	}

	private class Menu(id: Int, inventory: Inventory) : ChestMenu(MenuType.GENERIC_9x4, id, inventory, SimpleContainer(SIZE), ROWS) {
		init {
			refresh()
		}

		fun refresh() {
			for (slot in 0 until SIZE) container.setItem(slot, filler())
			entries.forEach { container.setItem(it.slot, icon(it)) }
		}

		/** Never calls super: nothing moves, the click only changes a setting; the full resync undoes client predictions. */
		override fun clicked(slotId: Int, button: Int, input: ContainerInput, player: Player) {
			val entry = entries.firstOrNull { it.slot == slotId }
			if (entry != null && player is ServerPlayer && TestWorld.active) click(player, entry, button, input)
			refresh()
			sendAllDataToRemote()
		}

		override fun quickMoveStack(player: Player, index: Int): ItemStack = ItemStack.EMPTY

		override fun stillValid(player: Player): Boolean = TestWorld.active
	}

	private fun click(player: ServerPlayer, entry: Entry, button: Int, input: ContainerInput) {
		val shift = input == ContainerInput.QUICK_MOVE
		if (input != ContainerInput.PICKUP && !shift) return
		when (entry) {
			is ActionEntry -> {
				if (entry.shiftOnly && !shift) return
				player.sendSystemMessage(Component.literal(entry.run(player)))
				commit(player)
				TestWorld.LOGGER.info("[HideonleafSim] {} used sim menu action '{}'", player.plainTextName, entry.label)
			}
			is SettingEntry -> {
				val setting = entry.setting
				val old = setting.formatted()
				if (shift) setting.reset() else change(setting, entry.step, if (button == 1) -1 else 1)
				if (setting.formatted() == old) return
				commit(player)
				TestWorld.LOGGER.info("[HideonleafSim] Sim menu: {} = {} (was {})", setting.key, setting.formatted(), old)
			}
		}
	}

	private fun change(setting: SimSettings.Setting<*>, step: Double, direction: Int) {
		when (setting) {
			is SimSettings.BoolSetting -> setting.set(!setting.value)
			is SimSettings.IntSetting -> setting.set((setting.value + direction * step.toInt()).coerceIn(setting.min, setting.max))
			is SimSettings.DoubleSetting -> setting.set(round2(setting.value + direction * step).coerceIn(setting.min, setting.max))
			is SimSettings.EnumSetting<*> -> {
				val names = setting.optionNames
				val index = names.indexOf(setting.formatted())
				setting.setByName(names[Math.floorMod(index + direction, names.size)])
			}
		}
	}

	private fun commit(player: ServerPlayer) {
		SimSettings.applyLive(player.level().server)
		if (!SimSettings.save()) player.sendSystemMessage(Component.literal("§cCould not save ${SimSettings.FILE_NAME}; see the log."))
	}

	private fun icon(entry: Entry): ItemStack {
		val lore = ArrayList<String>()
		var changed = false
		when (entry) {
			is ActionEntry -> {
				lore += entry.lore
				lore += ""
				lore += if (entry.shiftOnly) "§eShift-click to run" else "§eClick to run"
			}
			is SettingEntry -> {
				val setting = entry.setting
				changed = !setting.isDefault
				wrap(setting.description).forEach { lore += "§7$it" }
				lore += ""
				lore += "§7Value: ${valueText(setting)}"
				lore += "§8Hypixel default: ${setting.formattedDefault()}"
				lore += ""
				lore += when (setting) {
					is SimSettings.BoolSetting -> "§eClick to toggle"
					is SimSettings.EnumSetting<*> -> "§eLeft-click next, right-click previous"
					else -> "§eLeft-click +${stepText(entry.step)}, right-click -${stepText(entry.step)}"
				}
				lore += "§8Shift-click: default"
			}
		}
		return stack(entry.icon, "§a${entry.label}", lore, changed)
	}

	private fun valueText(setting: SimSettings.Setting<*>): String = when (setting) {
		is SimSettings.BoolSetting -> if (setting.value) "§aON" else "§cOFF"
		else -> "§e${setting.formatted()}"
	}

	private fun filler(): ItemStack = stack(Items.GLASS_PANE, " ", emptyList(), false)

	private fun stack(item: Item, name: String, lore: List<String>, glint: Boolean): ItemStack {
		val stack = ItemStack(item)
		stack.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle { it.withItalic(false) })
		stack.set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it).withStyle { style -> style.withItalic(false) } }))
		// Changed settings glow, so a look at the menu shows what differs from Hypixel.
		if (glint) stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
		return stack
	}

	private fun wrap(text: String): List<String> {
		val lines = ArrayList<String>()
		val line = StringBuilder()
		for (word in text.split(' ')) {
			if (line.isNotEmpty() && line.length + 1 + word.length > DESCRIPTION_WIDTH) {
				lines += line.toString()
				line.clear()
			}
			if (line.isNotEmpty()) line.append(' ')
			line.append(word)
		}
		if (line.isNotEmpty()) lines += line.toString()
		return lines
	}

	private fun round2(value: Double): Double = round(value * 100.0) / 100.0

	private fun stepText(step: Double): String =
		if (abs(step - round(step)) < 1e-9) step.toLong().toString() else String.format(Locale.ROOT, "%.2f", step)
}
