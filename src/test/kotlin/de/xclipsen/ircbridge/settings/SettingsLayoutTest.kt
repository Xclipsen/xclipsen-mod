package de.xclipsen.ircbridge.settings

import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ConfigSection
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SettingsLayoutTest {
	// The registry reaches Blocks; whichever test class runs first has to start the game's registries.
	init {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
	}

	private fun toggles(count: Int, prefix: String): SettingGroupBuilder.() -> Unit = {
		repeat(count) { index -> toggle("$prefix $index", { false }, { _, _ -> }) }
	}

	@Test
	fun `a narrow form is one column with captions and even gaps`() {
		val module = moduleSettings(ConfigSection.CHAT) {
			group("General", toggles(2, "t"))
			group("Alert") {
				slider("Speed", 0.0, 1.0, 0.1, { 0.5 }, { _, _ -> })
				sound("Sound", { "" }, { _, _ -> }, { 1f }, { _, _ -> }, { 1f }, { _, _ -> })
				text("Text", { "" }, { _, _ -> })
			}
		}
		val layout = SettingsLayout.build(module, 200, BridgeConfig())
		assertEquals(listOf("General", null, null, "Alert", null, null, null, null, null), layout.rows.map { it.caption })
		val sound = module.settings[3] as SoundSetting
		assertSame(sound.volume, layout.rows[6].setting)
		assertSame(sound.pitch, layout.rows[7].setting)
		assertEquals(7, layout.focusableRows.size)
		for (index in 1 until layout.rows.size) {
			val gap = layout.rows[index].top - layout.rows[index - 1].bottom
			assertEquals(if (layout.rows[index].caption != null) SettingsLayout.CAPTION_GAP else SettingsLayout.ROW_GAP, gap)
		}
		assertEquals(layout.rows.last().bottom, layout.contentHeight)
		assertSame(layout.rows[1], layout.rowAt(5, layout.rows[1].top + 1))
		assertNull(layout.rowAt(5, layout.rows[0].top + 1), "captions are not hit targets")
	}

	@Test
	fun `a wide form keeps its groups whole and in reading order`() {
		val module = moduleSettings(ConfigSection.CHAT) {
			for (name in listOf("A", "B", "C", "D")) group(name, toggles(4, name))
		}
		val width = SettingsLayout.MIN_COLUMN_WIDTH * 2 + SettingsLayout.COLUMN_GAP
		assertEquals(2, SettingsLayout.columnsFor(width))
		assertEquals(1, SettingsLayout.columnsFor(width - 1))
		assertEquals(SettingsLayout.MAX_COLUMNS, SettingsLayout.columnsFor(5000))
		val layout = SettingsLayout.build(module, width, BridgeConfig())
		assertEquals(listOf("A", "B", "C", "D"), layout.rows.mapNotNull { it.caption })
		val columnOf = HashMap<String, Int>()
		for (row in layout.rows) {
			val group = (row.caption ?: row.setting!!.label).take(1)
			assertEquals(columnOf.getOrPut(group) { row.left }, row.left, "group $group stays in one column")
			assertTrue(row.right <= width)
		}
		assertEquals(listOf(0, 0), listOf("A", "B").map { columnOf[it] })
		assertEquals(columnOf["C"], columnOf["D"])
		assertTrue(columnOf.getValue("C") > 0)
		assertEquals(0, layout.rows.first { it.caption == "C" }.top, "the second column starts at the top")
		val right = layout.rows.last()
		assertSame(right, layout.rowAt(right.left + 1, right.top + 1))
		assertNull(layout.rowAt(SettingsLayout.MIN_COLUMN_WIDTH + 2, right.top + 1), "the gap between the columns")
	}

	@Test
	fun `only a long single group is divided`() {
		val width = SettingsLayout.MIN_COLUMN_WIDTH * 2 + SettingsLayout.COLUMN_GAP
		val long = moduleSettings(ConfigSection.CHAT) { group("A", toggles(SettingsLayout.SPLIT_THRESHOLD, "a")) }
		val short = moduleSettings(ConfigSection.CHAT) { group("A", toggles(SettingsLayout.SPLIT_THRESHOLD - 1, "a")) }
		assertEquals(2, SettingsLayout.build(long, width, BridgeConfig()).rows.map { it.left }.distinct().size)
		assertEquals(1, SettingsLayout.build(short, width, BridgeConfig()).rows.map { it.left }.distinct().size)
	}

	@Test
	fun `search results are one list without notes and sound sliders`() {
		val module = moduleSettings(ConfigSection.CHAT) {
			group("A", toggles(2, "a"))
			group("B") { sound("Sound", { "" }, { _, _ -> }, { 1f }, { _, _ -> }, { 1f }, { _, _ -> }) }
		}
		val layout = SettingsLayout.build(module, 700, BridgeConfig(), listRows = true)
		assertEquals(module.settings, layout.rows.map { it.setting })
		assertTrue(layout.rows.all { it.left == 0 && it.width == 700 && it.height == SettingsLayout.LIST_ROW_HEIGHT })
	}

	@Test
	fun `hidden settings take no space and change the visibility stamp`() {
		val module = moduleSettings(ConfigSection.CHAT) {
			group {
				toggle("Alert", { it.chatModuleEnabled }, { config, value -> config.chatModuleEnabled = value })
				toggle("Only with alert", { false }, { _, _ -> }, visibleWhen = { it.chatModuleEnabled })
			}
		}
		val config = BridgeConfig().also { it.chatModuleEnabled = false }
		val hidden = SettingsLayout.build(module, 200, config)
		assertEquals(1, hidden.rows.size)
		assertTrue(hidden.matches(module, 200, false, SettingsLayout.visibilityStamp(module, config)))
		config.chatModuleEnabled = true
		assertFalse(hidden.matches(module, 200, false, SettingsLayout.visibilityStamp(module, config)))
		assertEquals(2, SettingsLayout.build(module, 200, config).rows.size)
	}

	@Test
	fun `sliders snap to their step and stay in range`() {
		var stored = 0.0
		val slider = SliderSetting("Volume", 0.0, 2.0, 0.05, { stored }, { _, value -> stored = value })
		val config = BridgeConfig()
		slider.setProgress(config, 0.512)
		assertEquals(1.0, stored, 1e-9)
		slider.stepBy(config, 1)
		assertEquals(1.05, stored, 1e-9)
		slider.setProgress(config, 5.0)
		assertEquals(2.0, stored, 1e-9)
		slider.stepBy(config, 1)
		assertEquals(2.0, stored, 1e-9)
	}

	@Test
	fun `declared modules name their groups`() {
		val macro = assertNotNull(ModuleSettingsRegistry.of(ConfigSection.HIDEONLEAF_MACRO))
		assertEquals(listOf("Start", "Behaviour", "Safety", "Display"), macro.groups.map { it.label })
		assertNull(ModuleSettingsRegistry.of(ConfigSection.GUI_SCANNER), "modules without settings get no detail panel")
	}

	@Test
	fun `every module with settings is migrated`() {
		for (section in ConfigSection.entries) {
			assertTrue(ModuleSettingsRegistry.isMigrated(section), "${section.name} is migrated")
			assertEquals(section.hasSettings, ModuleSettingsRegistry.of(section) != null, "${section.name} declares settings exactly when it has some")
		}
		val autoKick = assertNotNull(ModuleSettingsRegistry.of(ConfigSection.DUNGEON_AUTOKICK))
		assertEquals(listOf("Kick", "Limits", "Party Finder"), autoKick.groups.map { it.label })
		val slayer = assertNotNull(ModuleSettingsRegistry.of(ConfigSection.SLAYER))
		assertEquals(listOf("Blaze", "RNG Meter", "Announcer"), slayer.groups.map { it.label })
		val experiments = assertNotNull(ModuleSettingsRegistry.of(ConfigSection.EXPERIMENTS))
		assertEquals(listOf("Solvers", "Macro", "Timing"), experiments.groups.map { it.label })
	}

	@Test
	fun `the IRC auth token field is masked`() {
		val irc = assertNotNull(ModuleSettingsRegistry.of(ConfigSection.IRC_BRIDGE))
		val token = irc.settings.filterIsInstance<TextSetting>().single { it.label == "IRC Auth Token" }
		assertTrue(token.masked)
		assertFalse(irc.settings.filterIsInstance<TextSetting>().single { it.label == "IRC Server URL" }.masked)
	}

	@Test
	fun `cell grids size their row from the cell size that fits`() {
		val grid = CellGridSetting("Plots", 5, 22, { it.toString() }, { _, _ -> false }, { _, _ -> })
		val module = moduleSettings(ConfigSection.CHAT) { group { cellGrid("Plots", 5, 22, { it.toString() }, { _, _ -> false }, { _, _ -> }) } }
		assertEquals(CellGridSetting.LABEL_HEIGHT + 5 * 22 + CellGridSetting.GRID_PAD, SettingsLayout.build(module, 200, BridgeConfig()).rows.single().height)
		assertEquals(18, grid.cellSize(102), "narrow rows shrink the cells to fit")
		assertEquals(CellGridSetting.MIN_CELL_SIZE, grid.cellSize(10))
		assertEquals("24", grid.cellLabels[24])
		val left = grid.gridLeft(200)
		assertEquals((200 - 110) / 2, left)
		assertEquals(0, grid.cellAt(left, CellGridSetting.LABEL_HEIGHT, 200))
		assertEquals(7, grid.cellAt(left + 2 * 22 + 1, CellGridSetting.LABEL_HEIGHT + 22 + 1, 200))
		assertEquals(-1, grid.cellAt(left - 1, CellGridSetting.LABEL_HEIGHT, 200), "left of the grid")
		assertEquals(-1, grid.cellAt(left, CellGridSetting.LABEL_HEIGHT - 1, 200), "on the label line")
		assertEquals(-1, grid.cellAt(left + 5 * 22, CellGridSetting.LABEL_HEIGHT, 200), "right of the grid")
	}
}
