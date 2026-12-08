package de.xclipsen.loader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The loader's files.
 * <ul>
 * <li>{@code config/Xclipsen/loader.json}: user settings (channel, updates on/off); the core mod writes it from the
 * ClickGUI.</li>
 * <li>{@code .xclipsen/loader/state.json}: the cached core build and the version that ran last.</li>
 * <li>{@code .xclipsen/loader/cache/<minecraft>/<version>.jar}: the cached core JARs.</li>
 * </ul>
 */
final class LoaderFiles {
	static final String DEFAULT_CHANNEL = "stable";
	private static final Pattern CHANNEL = Pattern.compile("privat|dev|stable");
	private static final Pattern SAFE_NAME = Pattern.compile("[0-9A-Za-z.+-]{1,64}");

	final Path settingsFile;
	final Path stateFile;
	final Path cacheDir;
	final Path credentialsFile;

	LoaderFiles(Path gameDir, Path configDir) {
		this.settingsFile = configDir.resolve("Xclipsen").resolve("loader.json");
		this.credentialsFile = configDir.resolve("Xclipsen").resolve("credentials.json");
		Path loaderDir = gameDir.resolve(".xclipsen").resolve("loader");
		this.stateFile = loaderDir.resolve("state.json");
		this.cacheDir = loaderDir.resolve("cache");
	}

	static final class Settings {
		String channel = DEFAULT_CHANNEL;
		boolean updates = true;
	}

	/** What is cached and what ran last; every field may be null. */
	static final class State {
		String minecraft;
		String version;
		String channel;
		String sha256;
		String signature;
		String lastStartedVersion;
		/** Name of a core JAR the loader copied into mods/ because the injection failed (fallback mode). */
		String fallbackJar;
	}

	Settings readSettings() {
		Settings settings = new Settings();
		try {
			if (!Files.isRegularFile(settingsFile)) return settings;
			Map<String, Object> json = Json.parseObject(Files.readString(settingsFile, StandardCharsets.UTF_8));
			String channel = Json.string(json, "channel");
			if (channel != null && CHANNEL.matcher(channel.toLowerCase(Locale.ROOT)).matches()) {
				settings.channel = channel.toLowerCase(Locale.ROOT);
			}
			settings.updates = Json.bool(json, "updates", true);
		} catch (IOException | RuntimeException e) {
			XclipsenLoader.LOG.warn("Ignoring unreadable %s: %s", settingsFile, e.toString());
		}
		return settings;
	}

	void writeSettingsIfMissing(Settings settings) {
		if (Files.exists(settingsFile)) return;
		Map<String, Object> json = new LinkedHashMap<>();
		json.put("channel", settings.channel);
		json.put("updates", settings.updates);
		try {
			writeAtomically(settingsFile, Json.write(json));
		} catch (IOException e) {
			XclipsenLoader.LOG.warn("Could not write %s: %s", settingsFile, e.toString());
		}
	}

	State readState() {
		State state = new State();
		try {
			if (!Files.isRegularFile(stateFile)) return state;
			Map<String, Object> json = Json.parseObject(Files.readString(stateFile, StandardCharsets.UTF_8));
			state.minecraft = safe(Json.string(json, "minecraft"));
			state.version = safe(Json.string(json, "version"));
			state.channel = Json.string(json, "channel");
			if (state.channel != null && !CHANNEL.matcher(state.channel).matches()) state.channel = null;
			state.sha256 = Json.string(json, "sha256");
			state.signature = Json.string(json, "signature");
			state.lastStartedVersion = safe(Json.string(json, "lastStartedVersion"));
			String fallback = Json.string(json, "fallbackJar");
			state.fallbackJar = fallback != null && fallback.matches("xclipsen-mod-core-[0-9A-Za-z.+-]{1,64}\\.jar") ? fallback : null;
		} catch (IOException | RuntimeException e) {
			XclipsenLoader.LOG.warn("Ignoring unreadable %s: %s", stateFile, e.toString());
		}
		return state;
	}

	synchronized void writeState(State state) {
		Map<String, Object> json = new LinkedHashMap<>();
		json.put("minecraft", state.minecraft);
		json.put("version", state.version);
		json.put("channel", state.channel);
		json.put("sha256", state.sha256);
		json.put("signature", state.signature);
		json.put("lastStartedVersion", state.lastStartedVersion);
		json.put("fallbackJar", state.fallbackJar);
		try {
			writeAtomically(stateFile, Json.write(json));
		} catch (IOException e) {
			XclipsenLoader.LOG.warn("Could not write %s: %s", stateFile, e.toString());
		}
	}

	Path cachedJar(String minecraft, String version) {
		if (safe(minecraft) == null || safe(version) == null) throw new IllegalArgumentException("Unsafe version");
		return cacheDir.resolve(minecraft).resolve(version + ".jar");
	}

	/** Removes cached JARs of [minecraft] except the versions in [keep]. */
	void pruneCache(String minecraft, String... keep) {
		java.util.Set<String> kept = new java.util.HashSet<>();
		for (String version : keep) if (version != null) kept.add(version + ".jar");
		Path dir = cacheDir.resolve(minecraft);
		try (var files = Files.list(dir)) {
			files.filter(path -> !kept.contains(path.getFileName().toString())).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				} catch (IOException e) {
					XclipsenLoader.LOG.debug("Could not delete old cache file %s: %s", path, e.toString());
				}
			});
		} catch (IOException ignored) {
			// Nothing cached yet.
		}
	}

	static String safe(String value) {
		return value != null && SAFE_NAME.matcher(value).matches() ? value : null;
	}

	static void writeAtomically(Path target, String content) throws IOException {
		writeAtomically(target, content.getBytes(StandardCharsets.UTF_8));
	}

	static void writeAtomically(Path target, byte[] content) throws IOException {
		Files.createDirectories(target.getParent());
		Path temporary = Files.createTempFile(target.getParent(), "." + target.getFileName(), ".tmp");
		try {
			Files.write(temporary, content);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}
}
