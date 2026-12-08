package de.xclipsen.loader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

/**
 * Changes to {@code mods/}: removing core or old mod JARs that the loader replaces, and the fallback copy of the core.
 * A JAR of the running game cannot be deleted on Windows, so there a small script finishes the job after exit
 * (like the mod's updater); elsewhere a shutdown hook does it.
 */
final class ModsFolder {
	private final Path modsDir;
	private final Path scriptDir;

	ModsFolder(Path modsDir, Path scriptDir) {
		this.modsDir = real(modsDir);
		this.scriptDir = scriptDir;
	}

	Path dir() {
		return modsDir;
	}

	boolean contains(Path path) {
		Path parent = path.toAbsolutePath().normalize().getParent();
		return parent != null && modsDir.equals(real(parent));
	}

	/** Xclipsen JARs in mods/ that Fabric did not load (old full mods next to the loader), except [keep]. */
	List<Path> staleXclipsenJars(Path keep) {
		List<Path> stale = new ArrayList<>();
		Path normalizedKeep = keep == null ? null : real(keep);
		try (var files = Files.list(modsDir)) {
			for (Path path : (Iterable<Path>) files::iterator) {
				String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
				if (!name.startsWith("xclipsen-mod-") || !name.endsWith(".jar") || !Files.isRegularFile(path)) continue;
				if (real(path).equals(normalizedKeep)) continue;
				String id = modId(path);
				if ("xclipsen_mod".equals(id) || CoreInjector.CORE_ID.equals(id)) stale.add(path);
			}
		} catch (IOException e) {
			XclipsenLoader.LOG.debug("Could not list %s: %s", modsDir, e.toString());
		}
		return stale;
	}

	/** Deletes [paths] once the game has exited. */
	void deleteAfterExit(List<Path> paths) {
		if (paths.isEmpty()) return;
		replaceAfterExit(paths, null, null);
	}

	/** After exit: deletes [deletes], then copies [copyFrom] to [copyTo] (both may be null). */
	void replaceAfterExit(List<Path> deletes, Path copyFrom, Path copyTo) {
		if (isWindows()) {
			try {
				scheduleWindowsScript(deletes, copyFrom, copyTo);
			} catch (IOException e) {
				XclipsenLoader.LOG.warn("Could not schedule the mods/ cleanup: %s", e.toString());
			}
			return;
		}
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			for (Path path : deletes) {
				try {
					Files.deleteIfExists(path);
				} catch (IOException ignored) {
					// Nothing else to try at shutdown.
				}
			}
			if (copyFrom != null) {
				try {
					Files.copy(copyFrom, copyTo, StandardCopyOption.REPLACE_EXISTING);
				} catch (IOException ignored) {
					// The next start falls back to injection or the cache.
				}
			}
		}, "xclipsen-loader-cleanup"));
	}

	/** Copies the core into mods/ for the next start (fallback when the injection does not work). */
	Path installFallback(Path jar, String version) throws IOException {
		Path target = modsDir.resolve("xclipsen-mod-core-" + version + ".jar");
		Files.createDirectories(modsDir);
		Files.copy(jar, target, StandardCopyOption.REPLACE_EXISTING);
		return target;
	}

	private void scheduleWindowsScript(List<Path> deletes, Path copyFrom, Path copyTo) throws IOException {
		StringBuilder script = new StringBuilder("@echo off\r\nsetlocal EnableExtensions\r\nset /a TRIES=0\r\n:wait_loop\r\nset DONE=1\r\n");
		for (Path path : deletes) {
			String quoted = batchPath(path);
			script.append("del /f /q \"").append(quoted).append("\" >nul 2>&1\r\n");
			script.append("if exist \"").append(quoted).append("\" set DONE=0\r\n");
		}
		script.append("if \"%DONE%\"==\"1\" goto copy\r\nset /a TRIES+=1\r\nif %TRIES% GEQ 600 goto end\r\n")
				.append("timeout /t 1 /nobreak >nul\r\ngoto wait_loop\r\n:copy\r\n");
		if (copyFrom != null) {
			script.append("copy /y \"").append(batchPath(copyFrom)).append("\" \"").append(batchPath(copyTo)).append("\" >nul 2>&1\r\n");
		}
		script.append(":end\r\nendlocal\r\n(goto) 2>nul & del \"%~f0\"\r\n");
		Files.createDirectories(scriptDir);
		Path scriptPath = scriptDir.resolve("cleanup-" + System.nanoTime() + ".cmd");
		Files.writeString(scriptPath, script.toString(), StandardCharsets.UTF_8);
		new ProcessBuilder("cmd.exe", "/c", scriptPath.toString())
				.redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(ProcessBuilder.Redirect.DISCARD)
				.start();
	}

	/**
	 * The path with symlinks resolved, as Fabric records mod origins (`LoaderUtil.normalizeExistingPath`): on iOS the game
	 * directory is under `/var`, a symlink to `/private/var`, so a merely normalized path never equals the loader's own
	 * origin and the loader would delete itself as a stale JAR. Falls back to the normalized path when it does not exist.
	 */
	static Path real(Path path) {
		try {
			return path.toRealPath();
		} catch (IOException | SecurityException e) {
			return path.toAbsolutePath().normalize();
		}
	}

	private static String modId(Path jar) {
		try (JarFile file = new JarFile(jar.toFile())) {
			ZipEntry entry = file.getEntry("fabric.mod.json");
			if (entry == null || entry.getSize() > 64 * 1024) return null;
			try (InputStream input = file.getInputStream(entry)) {
				Map<String, Object> json = Json.parseObject(new String(input.readNBytes(64 * 1024), StandardCharsets.UTF_8));
				return Json.string(json, "id");
			}
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	private static String batchPath(Path path) {
		return path.toAbsolutePath().normalize().toString()
				.replace("^", "^^").replace("%", "%%").replace("&", "^&")
				.replace("|", "^|").replace("<", "^<").replace(">", "^>");
	}

	static boolean isWindows() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
	}
}
