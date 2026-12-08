package de.xclipsen.loader;

import net.fabricmc.loader.impl.util.log.Log;
import net.fabricmc.loader.impl.util.log.LogCategory;

/** Logs through Fabric's logger (the game's logging is not set up yet when the loader runs). */
final class LoaderLog {
	private static final LogCategory CATEGORY = LogCategory.createCustom("XclipsenLoader");

	void info(String format, Object... args) {
		Log.info(CATEGORY, format, args);
	}

	void warn(String format, Object... args) {
		Log.warn(CATEGORY, format, args);
	}

	void warn(String message, Throwable error) {
		Log.warn(CATEGORY, message, error);
	}

	void debug(String format, Object... args) {
		Log.debug(CATEGORY, format, args);
	}
}
