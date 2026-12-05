package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent

/**
 * Turns a feature's one-line `key=value, key=value` status into a short coloured block for chat: a header that copies
 * the raw line on click, then the fields a few per line with the keys dimmed and the values coloured by meaning
 * (on/true green, off/false red, numbers aqua, empty/unknown grey).
 */
object DevStatusFormatter {
	fun format(name: String, raw: String): List<Component> {
		val header = Component.literal("▌ ").withStyle(ChatFormatting.DARK_AQUA)
			.append(Component.literal(name).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
			.append(Component.literal(" status ").withStyle(ChatFormatting.GRAY))
			.append(
				Component.literal("[copy]").withStyle { style ->
					style.withColor(ChatFormatting.DARK_GRAY)
						.withClickEvent(ClickEvent.CopyToClipboard("$name: $raw"))
						.withHoverEvent(HoverEvent.ShowText(Component.literal("Copy the raw status line")))
				},
			)
		val fields = FIELD_SEPARATOR.split(raw.trim()).filter(String::isNotBlank)
		if (fields.none { '=' in it }) return listOf(header, Component.literal("  ").append(Component.literal(raw).withStyle(ChatFormatting.WHITE)))

		val lines = mutableListOf<Component>(header)
		var line: MutableComponent? = null
		var lineLength = 0
		for (field in fields) {
			val key = field.substringBefore('=', "").trim()
			val value = if ('=' in field) field.substringAfter('=').trim() else field.trim()
			val length = key.length + value.length + 3
			if (line == null || lineLength + length > MAX_LINE_CHARS) {
				line?.let(lines::add)
				line = Component.literal("  ")
				lineLength = 0
			} else {
				line.append(Component.literal(" · ").withStyle(ChatFormatting.DARK_GRAY))
			}
			if (key.isNotEmpty()) line.append(Component.literal("$key ").withStyle(ChatFormatting.GRAY))
			line.append(Component.literal(value.take(MAX_VALUE_CHARS)).withStyle(valueColor(value)))
			lineLength += length
		}
		line?.let(lines::add)
		return lines
	}

	private fun valueColor(value: String): ChatFormatting {
		val lower = value.lowercase()
		return when {
			lower in POSITIVE -> ChatFormatting.GREEN
			lower in NEGATIVE -> ChatFormatting.RED
			lower in EMPTY || lower.isEmpty() -> ChatFormatting.DARK_GRAY
			NUMBER.matches(lower) -> ChatFormatting.AQUA
			else -> ChatFormatting.WHITE
		}
	}

	/** Splits only before the next `key=`, so values that contain commas themselves stay whole. */
	private val FIELD_SEPARATOR = Regex(""",\s*(?=[A-Za-z][A-Za-z0-9_.\-]*=)""")
	private val NUMBER = Regex("""-?[\d.,]+(?:/[\d.,]+)?(?:%|ms|s|t|m|x)?""")
	private val POSITIVE = setOf("true", "on", "yes", "enabled", "ready", "active", "running", "present", "ok")
	private val NEGATIVE = setOf("false", "off", "no", "disabled", "missing", "error", "failed")
	private val EMPTY = setOf("none", "unknown", "idle", "-", "n/a", "null", "?")
	private const val MAX_LINE_CHARS = 64
	private const val MAX_VALUE_CHARS = 160
}
