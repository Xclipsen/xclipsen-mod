package de.xclipsen.ircbridge

/**
 * The short player notes of `RELEASE_NOTES.md`, bundled into the core JAR as [RESOURCE_PATH]: one `## X.Y.Z` (or
 * `## Unreleased`) section per version, each a list of `- <Kind> <Module>: <text>` lines. Pure parsing and version
 * matching; [ReleaseNotesFeature] loads the file and renders the running version's section in chat.
 */
object ReleaseNotes {
	const val RESOURCE_PATH = "xclipsen/RELEASE_NOTES.md"
	const val UNRELEASED = "Unreleased"
	/** Header, closing bar and two chat lines per entry still fit the open chat (20 lines at the default height). */
	const val MAX_ENTRIES_PER_SECTION = 10
	const val MAX_MODULE_LENGTH = 30
	const val MAX_TEXT_LENGTH = 90
	/** The whole rendered line `<Kind> <Module>: <text>`; about 60 characters fit one line of the default chat width. */
	const val MAX_LINE_LENGTH = 100

	enum class Kind(val label: String) {
		NEW("New"),
		CHANGE("Change"),
		FIX("Fix"),
		REMOVED("Removed"),
	}

	data class Entry(val kind: Kind, val module: String?, val text: String)

	data class Section(val title: String, val entries: List<Entry>)

	data class Notes(val sections: List<Section>, val errors: List<String>) {
		fun section(title: String): Section? = sections.firstOrNull { it.title == title }

		companion object {
			val EMPTY = Notes(emptyList(), emptyList())
		}
	}

	private val VERSION = Regex("^(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})$")
	private val ENTRY = Regex("^- ([A-Za-z]+)(?: ([^:]+))?: (.+)$")
	private val CONTROL = Regex("\\p{Cntrl}")

	/** Lines above the first `## ` heading are the file's own description and are skipped. */
	fun parse(markdown: String): Notes {
		val sections = mutableListOf<Section>()
		val errors = mutableListOf<String>()
		var title: String? = null
		var entries = mutableListOf<Entry>()
		fun closeSection() {
			val current = title ?: return
			if (entries.size > MAX_ENTRIES_PER_SECTION) {
				errors += "section $current: ${entries.size} lines, at most $MAX_ENTRIES_PER_SECTION"
			}
			sections += Section(current, entries.toList())
		}
		markdown.lineSequence().forEachIndexed { index, raw ->
			val line = raw.trimEnd()
			val number = index + 1
			when {
				line.startsWith("## ") -> {
					closeSection()
					val heading = line.removePrefix("## ").trim()
					if (heading != UNRELEASED && !VERSION.matches(heading)) {
						errors += "line $number: a heading is ## $UNRELEASED or ## X.Y.Z, not \"$heading\""
					} else if (sections.any { it.title == heading }) {
						errors += "line $number: section $heading appears twice"
					}
					title = heading
					entries = mutableListOf()
				}
				title == null || line.isBlank() -> Unit
				else -> parseEntry(line)?.let(entries::add)
					?: run {
						errors += "line $number: not \"- <New|Change|Fix|Removed> <Module>: <text>\" " +
							"(module up to $MAX_MODULE_LENGTH, text up to $MAX_TEXT_LENGTH, the line up to $MAX_LINE_LENGTH characters)"
					}
			}
		}
		closeSection()
		return Notes(sections, errors)
	}

	fun parseEntry(line: String): Entry? {
		val match = ENTRY.matchEntire(line.trim()) ?: return null
		val kind = Kind.entries.firstOrNull { it.label.equals(match.groupValues[1], ignoreCase = true) } ?: return null
		val module = match.groups[2]?.value?.trim()?.takeIf(String::isNotEmpty)
		val text = match.groupValues[3].trim()
		if (module != null && (module.length > MAX_MODULE_LENGTH || CONTROL.containsMatchIn(module))) return null
		if (text.isEmpty() || text.length > MAX_TEXT_LENGTH || CONTROL.containsMatchIn(text)) return null
		val entry = Entry(kind, module, text)
		return entry.takeIf { renderedLength(it) <= MAX_LINE_LENGTH }
	}

	fun renderedLength(entry: Entry): Int = entry.kind.label.length + (entry.module?.let { it.length + 1 } ?: 0) + 2 + entry.text.length

	/** True for a dev build of the core (`X.Y.Z-dev.<date>.<time>`), false for a release `X.Y.Z`. */
	fun isDevBuild(coreVersion: String): Boolean = releaseOf(coreVersion) != coreVersion

	/** The release a core version belongs to: `1.5.0-dev.20261219.1200` → `1.5.0`. */
	fun releaseOf(coreVersion: String): String = coreVersion.substringBefore('-').substringBefore('+')

	/**
	 * The section to show for [coreVersion]: a release `X.Y.Z` gets `## X.Y.Z`; a dev build gets `## Unreleased` while it
	 * has lines, else the section of its release. Null when there is none or it has no lines.
	 */
	fun sectionFor(notes: Notes, coreVersion: String): Section? {
		val release = releaseOf(coreVersion)
		val section = if (isDevBuild(coreVersion)) {
			notes.section(UNRELEASED)?.takeIf { it.entries.isNotEmpty() } ?: notes.section(release)
		} else {
			notes.section(release)
		}
		return section?.takeIf { it.entries.isNotEmpty() }
	}

	/**
	 * The header text for [section] on [coreVersion]: `What's new in X.Y.Z`, or `What's new since X.Y.Z` for the
	 * `## Unreleased` lines of a dev build whose release is already out (its section exists).
	 */
	fun headline(notes: Notes, coreVersion: String, section: Section): String {
		val release = releaseOf(coreVersion)
		val afterRelease = section.title == UNRELEASED && notes.section(release) != null
		return if (afterRelease) "What's new since $release" else "What's new in $release"
	}
}
