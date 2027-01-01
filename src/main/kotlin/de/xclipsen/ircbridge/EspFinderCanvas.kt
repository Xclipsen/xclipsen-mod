package de.xclipsen.ircbridge

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The results of the ESP editor's "Add" field in the detail pane: what is around the player, the SkyBlock groups, every
 * mob, block and item that matches, the skins nearby and the player's own rules, each with one button. The screen calls
 * [refresh] when the query changed and every few ticks, and [tick] for the live distances; drawing reads nothing new.
 */
internal class EspFinderCanvas(
	private val font: Font,
	private val icons: EspRuleIcons,
	private val rules: () -> List<EspRule>,
	private val animationsEnabled: () -> Boolean,
	private val onPick: (Entry) -> Unit,
	/** A result is dragged away with the button held; true when the screen goes on with the drag. */
	private val onDrag: (Entry, MouseButtonEvent) -> Boolean,
	/** A press anywhere in here, so the screen can give the field its cursor back. */
	private val onPress: () -> Unit,
) : XclipsenNebulaSubScreen.DetailCanvas {
	/** One result; [create] makes its rule, [rule] is an existing one to open. Without both it only informs. */
	class Entry(
		val key: Any,
		val title: String,
		val detail: String,
		val icon: ItemStack?,
		val create: (() -> EspRule)? = null,
		val rule: EspRule? = null,
		val entityId: Int? = null,
		val count: Int = 1,
	) {
		val usable: Boolean get() = create != null || rule != null
	}

	private class Group(val section: EspFinder.Section, font: Font) {
		val list = XclipsenNebulaList(font, null, singleLine = true)
		var entries: List<Entry> = emptyList()

		val height: Int get() = CAPTION_HEIGHT + entries.size * ROW_STEP + SECTION_GAP
	}

	private val groups = EspFinder.Section.entries.map { Group(it, font) }
	private val items = HashMap<Any, XclipsenNebulaList.Item>()
	private val hover = XclipsenMotionSlot(XclipsenMotion.FAST_MILLIS)
	private val skinIcons = HashMap<String, ItemStack>()
	private var query = ""
	/** True while another target for a rule is looked for: the buttons say "Use", and there are no own rules. */
	private var retargeting = false
	private var choice: Any? = null
	private var hovered: Entry? = null
	private var note = ""
	private var noteShown = ""
	private var noteWidth = -1
	private var scroll = 0
	private var area = XclipsenPickerBounds(0, 0, 0, 0)
	/** The result under a held left button; picked when the button comes up on it. */
	private var pressed: Entry? = null
	private var pressX = 0.0
	private var pressY = 0.0

	private val mobs: List<EspFinder.Named> by lazy {
		BuiltInRegistries.ENTITY_TYPE.filter { it !== EntityTypes.PLAYER }
			.map { EspFinder.Named(BuiltInRegistries.ENTITY_TYPE.getKey(it).toString(), it.description.string) }
	}
	private val blocks: List<EspFinder.Named> by lazy {
		BuiltInRegistries.BLOCK.map { EspFinder.Named(BuiltInRegistries.BLOCK.getKey(it).toString(), it.name.string) }
	}
	private val itemNames: List<EspFinder.Named> by lazy {
		BuiltInRegistries.ITEM.filter { it !== Items.AIR }
			.map { EspFinder.Named(BuiltInRegistries.ITEM.getKey(it).toString(), Component.translatable(it.descriptionId).string) }
	}

	// region Results

	/** Starts over for a new search. */
	fun open(retargeting: Boolean) {
		this.retargeting = retargeting
		choice = null
		hovered = null
		pressed = null
		scroll = 0
		refresh("")
	}

	/** Reads the world again and lists everything for [query]; a changed one chooses its first result. */
	fun refresh(query: String) {
		if (query != this.query) {
			choice = null
			scroll = 0
			hovered = null
		}
		val changed = query != this.query
		this.query = query
		val words = EspFinder.words(query)
		val scan = EspNearby.scan()
		for (group in groups) {
			val entries = when (group.section) {
				EspFinder.Section.AROUND -> around(scan.things, words, if (hovered == null || changed) null else group.entries.map(Entry::key))
				EspFinder.Section.SKYBLOCK -> templates(words)
				EspFinder.Section.MOBS -> registry(mobs, EspTargetKind.MOB)
				EspFinder.Section.BLOCKS -> registry(blocks, EspTargetKind.BLOCK)
				EspFinder.Section.ITEMS -> registry(itemNames, EspTargetKind.DROPPED_ITEM)
				EspFinder.Section.SKINS -> skins(scan, words)
				EspFinder.Section.ANY -> any(words)
				EspFinder.Section.RULES -> ownRules(words)
			}
			group.entries = entries
			group.list.setItems(entries.map(::itemFor))
		}
		val live = groups.flatMapTo(HashSet()) { group -> group.entries.map(Entry::key) }
		items.keys.retainAll(live)
		hovered = hovered?.let { old -> allEntries().firstOrNull { it.key == old.key } }
		note = when {
			words.isEmpty() -> "Type to search every mob, block and item of the game."
			allEntries().none(Entry::usable) -> "Nothing found."
			else -> ""
		}
		noteWidth = -1
		tick()
		select()
	}

	private fun itemFor(entry: Entry): XclipsenNebulaList.Item = items.getOrPut(entry.key) { XclipsenNebulaList.Item(entry.key) }.also {
		it.title = entry.title
		it.subtitle = entry.detail
		it.itemIcon = entry.icon
		it.dimmed = !entry.usable
		if (entry.entityId == null) it.marker = ""
	}

	private fun around(things: List<EspNearbyThing>, words: List<String>, previous: List<Any>?): List<Entry> {
		val shown = things.filter { (it.suggestion != null || it.lookedAt) && EspFinder.matches(words, it.label, it.what.displayName) }
		fun key(thing: EspNearbyThing): Any = "around|${thing.suggestion?.kind}|${thing.suggestion?.filter ?: thing.label}"
		return EspFinder.aroundOrder(shown, EspNearbyThing::lookedAt, EspNearbyThing::distance, ::key, previous).distinctBy(::key).take(MAX_AROUND).map { thing ->
			val suggestion = thing.suggestion
			val detail = buildString {
				append(thing.what.displayName)
				if (suggestion == null) append(", nothing tells it from others") else if (thing.lookedAt) append(", the one you look at")
			}
			Entry(key(thing), thing.label, detail, thing.icon, suggestion?.let { { it.toRule(thing.label) } }, entityId = thing.entityId, count = thing.count)
		}
	}

	private fun templates(words: List<String>): List<Entry> = EspRuleTemplate.entries.filter { template ->
		val mobNames = EspHypixelMobGroup.fromId(template.create().filterValue)?.mobNames.orEmpty()
		EspFinder.matches(words, template.displayName) || mobNames.any { EspFinder.matches(words, it) }
	}.map { template ->
		Entry("template|$template", template.displayName, template.description, icons.of(template.create()), template::create)
	}

	private fun registry(names: List<EspFinder.Named>, kind: EspTargetKind): List<Entry> {
		if (query.isBlank()) return emptyList()
		return EspFinder.rank(names, query, MAX_RANKED).map { named ->
			Entry("${kind.name}|${named.id}", named.name, named.id.removePrefix("minecraft:"), icons.of(kind, named.id), { EspSuggestion(kind, named.id).toRule("") })
		}
	}

	/** The skins and worn heads that are not in the list above already as what they belong to. */
	private fun skins(scan: EspNearbyScan, words: List<String>): List<Entry> {
		val suggested = scan.things.mapNotNullTo(HashSet()) { thing -> thing.suggestion?.takeIf { it.kind == EspTargetKind.SKIN }?.filter }
		return scan.skins.filter { it.texture !in suggested && EspFinder.matches(words, it.label, "skin") }.take(MAX_RANKED).map { skin ->
			if (skinIcons.size >= MAX_SKIN_ICONS) skinIcons.clear()
			val icon = skinIcons.getOrPut(skin.texture) { EspSkins.headStack(skin.texture) }
			val detail = "${skin.distance.roundToInt()}m"
			Entry("skin|${skin.texture}", skin.label, detail, icon, { EspSuggestion(EspTargetKind.SKIN, skin.texture).toRule(skin.label) })
		}
	}

	private fun any(words: List<String>): List<Entry> = buildList {
		val text = EspRule.cleanText(query, EspRule.MAX_NAME_LENGTH)
		if (text.isNotEmpty()) {
			add(
				Entry("any|name", "Every name with \"$text\"", "Any name tag", icons.of(EspTargetKind.NAME, ""), { EspSuggestion(EspTargetKind.NAME, text).toRule("") }),
			)
		}
		if (EspFinder.matches(words, "every mob")) {
			add(Entry("any|mob", "Every mob", "Whatever it is", icons.of(EspTargetKind.MOB, ""), { EspRule.newRule(EspTargetKind.MOB) }))
		}
	}

	private fun ownRules(words: List<String>): List<Entry> {
		if (retargeting || words.isEmpty()) return emptyList()
		return rules().filter { EspFinder.matches(words, it.shownName(), it.category) }.take(MAX_RANKED).map { rule ->
			Entry(rule, rule.shownName(), if (rule.category.isBlank()) "Open this rule" else "In ${rule.category}", icons.of(rule), rule = rule)
		}
	}

	private fun allEntries(): List<Entry> = groups.flatMap(Group::entries)

	/** The distances of what is around, read from the entities; a text is made again only when its number changed. */
	fun tick() {
		val client = Minecraft.getInstance()
		val level = client.level ?: return
		val player = client.player ?: return
		val group = groups.first()
		var changed = false
		for (entry in group.entries) {
			val entity = entry.entityId?.let(level::getEntity) ?: continue
			val item = items[entry.key] ?: continue
			val meters = entity.distanceTo(player).roundToInt()
			val marker = if (entry.count > 1) "${entry.count}x  ${meters}m" else "${meters}m"
			if (item.marker == marker) continue
			item.marker = marker
			item.markerColor = XclipsenUiTokens.NEBULA_TEXT_MUTED
			changed = true
		}
		if (changed) group.list.invalidateText()
	}

	// endregion

	// region Choice

	private fun chosen(): Entry? {
		val entries = allEntries()
		return entries.firstOrNull { it.key == choice && it.usable } ?: entries.firstOrNull(Entry::usable)
	}

	private fun select() {
		val key = chosen()?.key
		for (group in groups) {
			val item = key?.let(items::get)?.takeIf { item -> group.list.items.any { it === item } }
			if (group.list.selected !== item) group.list.select(item)
		}
	}

	fun moveChoice(direction: Int) {
		val usable = allEntries().filter(Entry::usable)
		if (usable.isEmpty()) return
		val index = usable.indexOfFirst { it.key == chosen()?.key }
		choice = usable[(index + direction).coerceIn(0, usable.lastIndex)].key
		select()
		showChoice()
	}

	fun pickChosen() {
		chosen()?.let(onPick)
	}

	/** The thing in the world to point out: the one under the pointer, or the one chosen with the keys. */
	fun highlightedEntity(): Int? = (hovered ?: chosen()?.takeIf { choice != null })?.entityId

	private fun showChoice() {
		val key = chosen()?.key ?: return
		var top = 0
		for (group in groups) {
			if (group.entries.isEmpty()) continue
			val index = group.entries.indexOfFirst { it.key == key }
			if (index >= 0) {
				val rowTop = top + CAPTION_HEIGHT + index * ROW_STEP
				val visible = area.bottom - area.top
				if (rowTop - CAPTION_HEIGHT < scroll) scroll = rowTop - CAPTION_HEIGHT
				if (rowTop + ROW_STEP > scroll + visible) scroll = rowTop + ROW_STEP - visible
				scroll = scroll.coerceIn(0, maxScroll())
				return
			}
			top += group.height
		}
	}

	// endregion

	private fun contentHeight(): Int {
		var height = if (note.isEmpty()) 0 else NOTE_HEIGHT
		for (group in groups) if (group.entries.isNotEmpty()) height += group.height
		return height
	}

	private fun maxScroll(): Int = (contentHeight() - (area.bottom - area.top)).coerceAtLeast(0)

	private fun entryAt(mouseX: Int, mouseY: Int): Entry? {
		if (!area.contains(mouseX, mouseY)) return null
		var top = area.top - scroll
		for (group in groups) {
			if (group.entries.isEmpty()) continue
			val offset = mouseY - top - CAPTION_HEIGHT
			if (offset >= 0 && offset < group.entries.size * ROW_STEP) {
				return if (offset % ROW_STEP < XclipsenNebulaList.SINGLE_ROW_HEIGHT) group.entries[offset / ROW_STEP] else null
			}
			top += group.height
		}
		return null
	}

	override fun draw(context: GuiGraphicsExtractor, area: XclipsenPickerBounds, accent: XclipsenAccentPalette, mouseX: Int, mouseY: Int, delta: Float) {
		this.area = area
		scroll = scroll.coerceIn(0, maxScroll())
		hovered = entryAt(mouseX, mouseY)
		hover.track(hovered?.let { items[it.key] }, animationsEnabled())
		val right = area.right - XclipsenNebulaChrome.SCROLLBAR_SPACE
		val buttonLeft = right - BUTTON_WIDTH
		context.enableScissor(area.left, area.top, area.right, area.bottom)
		var top = area.top - scroll
		for (group in groups) {
			if (group.entries.isEmpty()) continue
			val bottom = top + group.height
			if (bottom > area.top && top < area.bottom) drawGroup(context, accent, group, area.left, top, buttonLeft, right)
			top = bottom
		}
		if (note.isNotEmpty()) {
			if (noteWidth != right - area.left) {
				noteWidth = right - area.left
				noteShown = XclipsenNebulaChrome.trim(font, note, noteWidth - TEXT_INSET * 2)
			}
			context.text(font, noteShown, area.left + TEXT_INSET, top + 2, XclipsenUiTokens.NEBULA_TEXT_MUTED, false)
		}
		context.disableScissor()
		XclipsenNebulaChrome.drawScrollbar(context, area.right - 2, area.top, area.bottom, scroll, maxScroll(), contentHeight(), accent)
	}

	private fun drawGroup(context: GuiGraphicsExtractor, accent: XclipsenAccentPalette, group: Group, left: Int, top: Int, buttonLeft: Int, right: Int) {
		val title = group.section.title
		context.text(font, title, left + TEXT_INSET, top + 1, accent.hover, false)
		val hint = group.section.hint
		val hintLeft = left + TEXT_INSET + font.width(title) + 8
		if (hint.isNotEmpty() && hintLeft + font.width(hint) <= right) context.text(font, hint, hintLeft, top + 1, XclipsenUiTokens.NEBULA_TEXT_DISABLED, false)
		val rowsTop = top + CAPTION_HEIGHT
		val list = group.list
		// The list keeps room for a scrollbar that it never shows here, which is the gap before the buttons.
		list.ensureText(buttonLeft - left - XclipsenNebulaChrome.SCROLLBAR_SPACE)
		list.draw(context, accent, left, rowsTop, buttonLeft, rowsTop + group.entries.size * ROW_STEP, hover, false, "")
		for (index in group.entries.indices) {
			val entry = group.entries[index]
			if (!entry.usable) continue
			val buttonTop = rowsTop + index * ROW_STEP + (XclipsenNebulaList.SINGLE_ROW_HEIGHT - BUTTON_HEIGHT) / 2
			if (buttonTop + BUTTON_HEIGHT < area.top || buttonTop > area.bottom) continue
			val item = items[entry.key] ?: continue
			val style = if (item === list.selected) XclipsenNebulaChrome.ButtonStyle.PRIMARY else XclipsenNebulaChrome.ButtonStyle.SECONDARY
			val label = if (entry.rule != null) "Open" else if (retargeting) "Use" else "Add"
			XclipsenNebulaChrome.drawButton(context, font, buttonLeft, buttonTop, right, buttonTop + BUTTON_HEIGHT, label, null, style, hover.amount(item), true, false, accent)
		}
	}

	override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
		pressed = entryAt(click.x().toInt(), click.y().toInt())?.takeIf { it.usable && click.button() == InputConstants.MOUSE_BUTTON_LEFT }
		pressX = click.x()
		pressY = click.y()
		// The field keeps its cursor: leaving it would close the results.
		onPress()
		return true
	}

	override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
		val entry = pressed ?: return false
		if (entry.create == null || retargeting || hypot(click.x() - pressX, click.y() - pressY) < DRAG_THRESHOLD) return true
		if (onDrag(entry, click)) pressed = null
		return true
	}

	override fun mouseReleased(click: MouseButtonEvent): Boolean {
		val entry = pressed ?: return false
		pressed = null
		entryAt(click.x().toInt(), click.y().toInt())?.takeIf { it.key == entry.key }?.let(onPick)
		return true
	}

	override fun mouseScrolled(mouseX: Double, mouseY: Double, amount: Double): Boolean {
		scroll = (scroll - (amount * XclipsenNebulaChrome.SCROLL_STEP).toInt()).coerceIn(0, maxScroll())
		return true
	}

	private companion object {
		const val CAPTION_HEIGHT = 13
		const val SECTION_GAP = 7
		const val NOTE_HEIGHT = 14
		const val TEXT_INSET = 4
		const val ROW_STEP = XclipsenNebulaList.SINGLE_ROW_HEIGHT + XclipsenNebulaList.ROW_GAP
		const val BUTTON_WIDTH = 34
		const val BUTTON_HEIGHT = 15
		const val MAX_AROUND = 24
		const val MAX_RANKED = 8
		const val MAX_SKIN_ICONS = 128
		const val DRAG_THRESHOLD = 4.0
	}
}
