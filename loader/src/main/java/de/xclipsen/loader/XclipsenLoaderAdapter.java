package de.xclipsen.loader;

import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.LanguageAdapterException;
import net.fabricmc.loader.api.ModContainer;

/**
 * Fabric instantiates language adapters right after the mod list is frozen and before entrypoints and Mixin
 * configurations are collected; that is the earliest point at which mod code runs. The constructor uses it to add
 * the core mod to the mod list. The adapter itself is never used for entrypoints.
 */
public final class XclipsenLoaderAdapter implements LanguageAdapter {
	public XclipsenLoaderAdapter() {
		XclipsenLoader.bootOnce();
	}

	@Override
	public <T> T create(ModContainer mod, String value, Class<T> type) throws LanguageAdapterException {
		throw new LanguageAdapterException("The xclipsen_loader adapter does not create entrypoints");
	}
}
