package de.xclipsen.ircbridge

/** What a thing in the "around you" list is. */
enum class EspNearbyWhat(val displayName: String) {
	MOB("Mob"),
	NPC("NPC"),
	ARMOR_STAND("Armor Stand"),
	DISPLAY("Display"),
	INTERACTION("Interaction"),
	ITEM("Item"),
	OTHER("Entity"),
}

/** The target of a rule that finds a thing and everything like it. */
data class EspSuggestion(val kind: EspTargetKind, val filter: String) {
	/** A new rule for it; its islands and looks are the defaults of a new rule. */
	fun toRule(name: String): EspRule = EspRule.newRule(kind).also {
		it.filterValue = EspRule.normalizeFilter(kind, filter)
		it.name = ruleName(name)
		it.targetLabel = it.name
	}

	/** [label] for a target that says nothing to a reader (a texture, a look), blank for one that names itself. */
	fun ruleName(label: String): String =
		if (kind == EspTargetKind.SKIN || kind == EspTargetKind.LOOKS_LIKE) EspRule.cleanText(label, EspRule.MAX_NAME_LENGTH) else ""
}

/** One entity as the nearby scan reads it. */
internal data class EspNearbyPart(
	val entityId: Int,
	/** The vehicle at the bottom; entities riding the same one belong together. */
	val rootId: Int,
	val what: EspNearbyWhat,
	val x: Double,
	val y: Double,
	val z: Double,
	val distance: Double,
	val typeName: String,
	/** The nametags and the own name, cleaned; without the name of the type. */
	val names: List<String> = emptyList(),
	val look: EspLook? = null,
	/** The skin of an NPC or the texture of a worn head, as [EspSkins.textureOf] gives it. */
	val texture: String? = null,
	val invisible: Boolean = false,
	/** The mob or NPC whose nametag this is. */
	val labelOf: Int? = null,
)

/** Turns the scanned entities into the list of things: stacked parts become one, equal things one row. Pure. */
internal object EspNearbyGroups {
	data class Row(
		val part: EspNearbyPart,
		val label: String,
		val count: Int,
		val lookedAt: Boolean,
		val suggestion: EspSuggestion?,
	)

	private data class Name(val text: String, val matchable: Boolean)

	private class Thing(val anchor: EspNearbyPart) {
		val parts = mutableListOf(anchor)

		fun label(): String = parts.firstNotNullOfOrNull { nameOf(it)?.text } ?: anchor.typeName
	}

	/** Nearest first. A row stands for its nearest thing, or for the one that [lookedAtId] belongs to. */
	fun rows(parts: List<EspNearbyPart>, lookedAtId: Int?, limit: Int): List<Row> {
		val rows = things(parts).groupBy { thing ->
			suggestion(thing.anchor)?.let { it.copy(filter = it.filter.lowercase()) } ?: (thing.anchor.what to thing.label())
		}.values.map { equal ->
			val lookedAt = lookedAtId?.let { id -> equal.firstOrNull { thing -> thing.parts.any { it.entityId == id } } }
			val shown = lookedAt ?: equal.minBy { it.anchor.distance }
			Row(shown.anchor, shown.label(), equal.size, lookedAt != null, suggestion(shown.anchor))
		}.sortedBy { it.part.distance }
		// What the player looks at stays in the list, however far away it is.
		return rows.filterIndexed { index, row -> index < limit || row.lookedAt }
	}

	fun skins(parts: List<EspNearbyPart>): List<EspSkins.Sample> = things(parts)
		.flatMap { thing -> thing.parts.filter { it.texture != null }.map { it to thing } }
		.sortedBy { (part, _) -> part.distance }
		.distinctBy { (part, _) -> part.texture }
		.map { (part, thing) ->
			val group = if (part.what == EspNearbyWhat.NPC) EspSkins.Group.NPC else EspSkins.Group.MOB
			EspSkins.Sample(checkNotNull(part.texture), nameOf(part)?.text ?: thing.label(), group, part.distance)
		}

	/** The rule that finds [part] and everything like it, or null when nothing tells it from others of its type. */
	fun suggestion(part: EspNearbyPart): EspSuggestion? {
		val name = nameOf(part)?.takeIf(Name::matchable)?.let { EspSuggestion(EspTargetKind.NAME, it.text) }
		if (name != null && part.what == EspNearbyWhat.MOB) return name
		if (part.texture != null) return EspSuggestion(EspTargetKind.SKIN, part.texture)
		val look = part.look?.takeIf(EspLook::isIdentifying)?.let { EspSuggestion(EspTargetKind.LOOKS_LIKE, it.format()) }
		return look ?: name
	}

	private fun things(parts: List<EspNearbyPart>): List<Thing> {
		val things = mutableListOf<Thing>()
		val byAnchor = HashMap<Int, Thing>()
		for (part in parts.sortedWith(compareByDescending(::rank).thenBy(EspNearbyPart::distance))) {
			val thing = part.labelOf?.let(byAnchor::get) ?: if (standsAlone(part)) null else {
				things.filter { belongsTo(part, it.anchor) }.minByOrNull { horizontalSquared(part, it.anchor) }
			}
			if (thing != null) thing.parts += part else Thing(part).also {
				things += it
				byAnchor[part.entityId] = it
			}
		}
		return things
	}

	/** Two mobs in one spot are two things; only an invisible one without a name may carry something else. */
	private fun standsAlone(part: EspNearbyPart): Boolean = when (part.what) {
		EspNearbyWhat.NPC -> true
		EspNearbyWhat.MOB -> !part.invisible || nameOf(part) != null
		else -> false
	}

	private fun belongsTo(part: EspNearbyPart, anchor: EspNearbyPart): Boolean = part.rootId == anchor.rootId ||
		(horizontalSquared(part, anchor) <= SAME_SPOT * SAME_SPOT && part.y - anchor.y in -SAME_SPOT_BELOW..SAME_SPOT_ABOVE)

	private fun horizontalSquared(a: EspNearbyPart, b: EspNearbyPart): Double = (a.x - b.x) * (a.x - b.x) + (a.z - b.z) * (a.z - b.z)

	/** How much a part tells about the thing it belongs to; the highest one becomes the target. */
	private fun rank(part: EspNearbyPart): Int = when {
		part.what == EspNearbyWhat.NPC -> 8
		part.what == EspNearbyWhat.MOB && nameOf(part) != null -> 7
		part.texture != null -> 6
		part.look != null && part.look.isIdentifying -> 1 + part.look.score
		nameOf(part) != null -> 1
		else -> 0
	}

	/** The name among the texts of [part]: a nametag with a level or health first, never a timer or "CLICK". */
	private fun nameOf(part: EspNearbyPart): Name? {
		val tags = part.names.mapNotNull { text ->
			val tag = MobNametag.parse(text) ?: return@mapNotNull null
			if (!WORD.containsMatchIn(tag.name) || tag.name.uppercase() in NO_NAMES) null else text to tag
		}
		val (text, tag) = tags.firstOrNull { (_, tag) -> tag.level != null || tag.health != null } ?: tags.firstOrNull() ?: return null
		// The parser drops symbols between two words; such a name is good to read but no text the ESP would find.
		return Name(tag.name, text.contains(tag.name, ignoreCase = true))
	}

	private val WORD = Regex("[A-Za-z]{2,}")
	private val NO_NAMES = setOf("CLICK", "RIGHT CLICK", "LEFT CLICK", "CLICK HERE", "RIGHT-CLICK", "LEFT-CLICK")
	private const val SAME_SPOT = 0.5
	private const val SAME_SPOT_BELOW = 2.5
	private const val SAME_SPOT_ABOVE = 3.0
}
