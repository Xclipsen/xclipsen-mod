package de.xclipsen.ircbridge

import net.minecraft.client.KeyMapping
import net.minecraft.resources.Identifier

/** Shared pieces of the mod's vanilla key mappings (Options, Controls). */
object XclipsenKeys {
	/**
	 * The "Xclipsen" category every mod key mapping uses. Vanilla refuses to register a category twice, so it is
	 * registered only here, on first use.
	 */
	val CATEGORY: KeyMapping.Category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("xclipsen", "main"))
}
