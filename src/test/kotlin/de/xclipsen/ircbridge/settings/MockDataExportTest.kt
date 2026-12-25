package de.xclipsen.ircbridge.settings

import com.google.gson.GsonBuilder
import de.xclipsen.ircbridge.BridgeConfig
import de.xclipsen.ircbridge.ConfigCategory
import de.xclipsen.ircbridge.ConfigSection
import de.xclipsen.ircbridge.effects.SoundGroups
import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.Bootstrap
import java.io.File
import kotlin.test.Test

class MockDataExportTest {
	private val number = Regex("-?\\d+(?:[.,]\\d+)?")

	private fun slider(s: SliderSetting, c: BridgeConfig): Map<String, Any?> {
		val v = s.get(c)
		val text = s.format(v)
		val probe = s.format(s.max)
		val m = number.find(probe)
		val dec = m?.value?.substringAfter('.', "")?.length ?: 0
		val shown = m?.value?.replace(",", "")?.toDoubleOrNull()
		return mapOf(
			"t" to "slider", "min" to s.min, "max" to s.max, "step" to s.step, "v" to v, "text" to text,
			"pre" to (m?.let { probe.substring(0, it.range.first) } ?: ""), "suf" to (m?.let { probe.substring(it.range.last + 1) } ?: ""),
			"dec" to dec, "mul" to (if (shown != null && s.max != 0.0) Math.round(shown / s.max * 1000) / 1000.0 else 1.0), "minText" to s.format(s.min),
		)
	}

	private fun one(s: Setting, c: BridgeConfig): Map<String, Any?> {
		val base = linkedMapOf<String, Any?>("l" to s.label, "d" to s.description)
		val extra: Map<String, Any?> = runCatching {
			when (s) {
				is ToggleSetting -> mapOf("t" to "toggle", "v" to s.get(c))
				is SliderSetting -> slider(s, c)
				is ColorSetting -> mapOf("t" to "color", "v" to s.get(c))
				is SoundSetting -> mapOf("t" to "sound", "v" to s.getId(c), "vol" to s.volume.get(c), "pit" to s.pitch.get(c))
				is DropdownSetting<*> -> {
					@Suppress("UNCHECKED_CAST") val d = s as DropdownSetting<Any?>
					val o = d.options(c)
					mapOf("t" to "select", "o" to o.map(d.optionLabel), "v" to o.indexOf(d.get(c)).coerceAtLeast(0))
				}
				is SearchListSetting<*> -> {
					@Suppress("UNCHECKED_CAST") val d = s as SearchListSetting<Any?>
					val o = runCatching { d.options(c) }.getOrDefault(emptyList())
					mapOf("t" to "search", "o" to o.take(80).map(d.optionLabel), "text" to runCatching { d.optionLabel(d.get(c)) }.getOrDefault(""))
				}
				is TextSetting -> mapOf("t" to "text", "v" to s.get(c), "ph" to s.placeholder, "masked" to s.masked)
				is KeybindSetting -> mapOf("t" to "key", "v" to runCatching { s.displayName(s.get(c)) }.getOrDefault(s.get(c)))
				is ButtonSetting -> mapOf("t" to "button", "danger" to s.danger, "confirm" to s.confirmLabel)
				is ActionValueSetting -> mapOf("t" to "action", "text" to s.valueText(c))
				is CellGridSetting -> mapOf("t" to "grid", "n" to s.gridSize, "cells" to s.cellLabels.toList(), "on" to (0 until s.cellCount).filter { s.isActive(c, it) }, "text" to s.hint(c))
				else -> mapOf("t" to "note")
			}
		}.getOrElse { mapOf("t" to "note", "err" to it.toString()) }
		return base + extra
	}

	@Test
	fun export() {
		SharedConstants.tryDetectVersion()
		Bootstrap.bootStrap()
		val out = "build/mock/data.json"
		val base = BridgeConfig()
		val modules = ConfigSection.entries.map { section ->
			val form = if (section.hasSettings) ModuleSettingsRegistry.of(section) else null
			val flat = form?.settings.orEmpty()
			val groups = form?.groups?.map { g ->
				mapOf("label" to g.label, "settings" to g.settings.map { s ->
					val c = base.copy()
					val m = LinkedHashMap(one(s, c))
					val visible = runCatching { s.isVisible(c) }.getOrDefault(true)
					val enabled = runCatching { s.isEnabled(c) }.getOrDefault(true)
					// Which toggle or choice of this module does the row depend on?
					for ((i, other) in flat.withIndex()) {
						if (other === s) continue
						runCatching { if (other is ToggleSetting) {
							val p = base.copy(); val now = other.get(p); other.set(p, !now)
							val v2 = runCatching { s.isVisible(p) }.getOrDefault(true); val e2 = runCatching { s.isEnabled(p) }.getOrDefault(true)
							if (v2 != visible) m["show"] = mapOf("i" to i, "v" to if (visible) now else !now)
							if (e2 != enabled) m["enable"] = mapOf("i" to i, "v" to if (enabled) now else !now)
						} else if (other is DropdownSetting<*>) {
							@Suppress("UNCHECKED_CAST") val d = other as DropdownSetting<Any?>
							val shown = mutableListOf<Int>()
							val opts = runCatching { d.options(base) }.getOrDefault(emptyList())
							opts.forEachIndexed { k, value -> val p = base.copy(); d.set(p, value); if (runCatching { s.isVisible(p) }.getOrDefault(true)) shown += k }
							if (shown.size != opts.size && shown.isNotEmpty()) m["showIn"] = mapOf("i" to i, "in" to shown)
						} }
					}
					if (!visible && "show" !in m && "showIn" !in m) m["hidden"] = true
					m
				})
			}
			mapOf("id" to section.name, "label" to section.label, "desc" to section.description, "cat" to section.category.name, "toggle" to section.toggleable, "on" to section.isEnabled(base), "groups" to groups.orEmpty())
		}
		val sounds = BuiltInRegistries.SOUND_EVENT.keySet().map { it.path }.sorted().map { listOf(it, runCatching { SoundGroups.groupOf("minecraft:$it") }.getOrDefault("")) }
		val data = mapOf(
			"categories" to ConfigCategory.entries.map { mapOf("id" to it.name, "label" to it.label, "group" to it.group.label) },
			"modules" to modules,
			"sounds" to sounds.map { it[0] },
			"particles" to BuiltInRegistries.PARTICLE_TYPE.keySet().map { it.path }.sorted(),
		)
		File(out).apply { parentFile.mkdirs() }.writeText(GsonBuilder().disableHtmlEscaping().create().toJson(data))
	}
}
