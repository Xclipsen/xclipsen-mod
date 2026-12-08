package de.xclipsen.loader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;

/**
 * Start sequence of the loader (docs/loader-plan.md): pick the core build of the configured channel (cache, or a
 * newer one from the backend within a short wait), verify its signature and add it to Fabric's mod list. The result
 * is published in Fabric's ObjectShare under {@value #STATUS_KEY} for the core mod (chat notice, ClickGUI).
 */
final class XclipsenLoader {
	static final LoaderLog LOG = new LoaderLog();
	static final String STATUS_KEY = "xclipsen_loader:status";
	private static final String LOADER_ID = "xclipsen_mod";
	private static final Duration MANIFEST_TIMEOUT = Duration.ofSeconds(3);
	private static final long DOWNLOAD_WAIT_SECONDS = 15;
	private static final Pattern CREDENTIAL = Pattern.compile("[A-Za-z0-9_-]{43}");
	private static final Pattern UUID_HEX = Pattern.compile("[0-9a-fA-F]{32}");
	private static final AtomicBoolean BOOTED = new AtomicBoolean();

	private final FabricLoader fabric = FabricLoader.getInstance();
	private final Map<String, Object> status = new LinkedHashMap<>();
	private LoaderFiles files;
	private LoaderFiles.State state;

	private XclipsenLoader() {
	}

	static void bootOnce() {
		if (!BOOTED.compareAndSet(false, true)) return;
		XclipsenLoader loader = new XclipsenLoader();
		try {
			loader.boot();
		} catch (Throwable error) {
			// The game must start even if the loader breaks; the core is then simply missing.
			LOG.warn("Xclipsen Loader failed; starting without the core mod", error);
			loader.status.put("mode", "none");
			loader.status.put("message", "Xclipsen Mod konnte nicht geladen werden: " + error);
		} finally {
			loader.publishStatus();
		}
	}

	private void boot() throws IOException {
		String loaderVersion = version(LOADER_ID);
		String minecraft = version("minecraft");
		files = new LoaderFiles(fabric.getGameDir(), fabric.getConfigDir());
		LoaderFiles.Settings settings = files.readSettings();
		files.writeSettingsIfMissing(settings);
		state = files.readState();
		ModsFolder mods = new ModsFolder(modsDir(), files.stateFile.getParent());
		Path ownJar = originJar(LOADER_ID);

		status.put("loaderVersion", loaderVersion);
		status.put("channel", settings.channel);
		status.put("updates", settings.updates);
		LOG.info("Xclipsen Loader %s (Minecraft %s, channel %s, updates %s)", loaderVersion, minecraft, settings.channel, settings.updates ? "on" : "off");

		// A core JAR loaded straight from mods/ runs in this start; afterwards it goes, unless it is our fallback copy.
		Optional<ModContainer> direct = fabric.getModContainer(CoreInjector.CORE_ID);
		if (direct.isPresent()) {
			handleDirectCore(direct.get(), mods, settings, minecraft, loaderVersion);
			return;
		}
		if (state.fallbackJar != null) {
			// The fallback copy is gone (deleted by hand or replaced): use the cache again.
			state.fallbackJar = null;
			files.writeState(state);
		}

		List<Path> stale = mods.staleXclipsenJars(ownJar);
		if (!stale.isEmpty()) {
			LOG.info("Removing replaced Xclipsen JARs from mods/: %s", stale);
			mods.deleteAfterExit(stale);
			status.put("removedJars", stale.size());
		}

		Channel channel = effectiveChannel(settings.channel);
		status.put("effectiveChannel", channel.name);
		Cached cached = validCache(minecraft);
		Cached chosen = cached;
		if (settings.updates) {
			Cached updated = update(channel, minecraft, loaderVersion, cached, DOWNLOAD_WAIT_SECONDS);
			if (updated != null) chosen = updated;
		}

		if (chosen == null) {
			LOG.warn("No core mod available (%s, nothing valid cached)", settings.updates ? "offline or no build in channel " + channel.name : "updates are off");
			status.put("mode", "none");
			status.putIfAbsent("message", settings.updates
					? "Xclipsen Mod ist noch nicht heruntergeladen (offline?). Beim nächsten Start mit Internet wird er geladen."
					: "Xclipsen Mod ist nicht im Cache und Updates sind aus (config/Xclipsen/loader.json).");
			return;
		}
		load(chosen, mods, minecraft);
	}

	private record Channel(String name, String credential) {
	}

	private record Cached(String version, Path jar) {
	}

	/** `privat` needs the mod backend login of the core (credentials.json); without one this start uses `dev`. */
	private Channel effectiveChannel(String configured) {
		if (!"privat".equals(configured)) return new Channel(configured, null);
		String credential = readCredential();
		if (credential != null) return new Channel("privat", credential);
		LOG.warn("Channel privat needs a mod backend login of this account; using dev for this start");
		status.put("message", "Kanal privat braucht einen Login beim Mod-Backend (/xclipsen login). Dieser Start nutzt dev.");
		return new Channel("dev", null);
	}

	private Cached validCache(String minecraft) {
		if (state.version == null || !minecraft.equals(state.minecraft)) return null;
		Path jar = files.cachedJar(minecraft, state.version);
		if (!Files.isRegularFile(jar)) return null;
		try {
			ReleaseClient.verify(jar, state.sha256, state.signature);
			return new Cached(state.version, jar);
		} catch (IOException e) {
			LOG.warn("Ignoring cached core %s: %s", state.version, e.getMessage());
			return null;
		}
	}

	/**
	 * Asks the backend for the channel's build and downloads it when it should replace [cached]. Returns the new
	 * build if it is ready within [waitSeconds]; otherwise the download finishes in the background for the next start.
	 */
	private Cached update(Channel channel, String minecraft, String loaderVersion, Cached cached, long waitSeconds) {
		ReleaseClient client = new ReleaseClient(loaderVersion);
		ReleaseClient.Build build;
		try {
			build = client.manifest(channel.name, minecraft, loaderVersion, channel.credential, MANIFEST_TIMEOUT);
		} catch (ReleaseClient.PrivateChannelDenied e) {
			LOG.warn("The backend refused channel privat for this account (%s)", e.getMessage());
			status.put("message", "Dieses Konto ist nicht für den Kanal privat freigeschaltet.");
			return null;
		} catch (IOException | RuntimeException e) {
			LOG.warn("Update check failed, using the cached core: %s", e.toString());
			return null;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		}
		if (build == null) {
			LOG.info("Channel %s has no build for Minecraft %s", channel.name, minecraft);
			return null;
		}
		if (!shouldDownload(build.version(), cached, channel.name)) {
			if (cached != null && !channel.name.equals(state.channel)) {
				state.channel = channel.name;
				files.writeState(state);
			}
			LOG.info("Core %s is current for channel %s", cached == null ? "-" : cached.version, channel.name);
			return null;
		}

		LOG.info("Downloading core %s from channel %s", build.version(), channel.name);
		if (build.note() != null && !build.note().isBlank()) status.put("note", build.note());
		CompletableFuture<Cached> download = CompletableFuture.supplyAsync(() -> download(client, build, channel), runnable -> {
			Thread thread = new Thread(runnable, "xclipsen-loader-download");
			thread.setDaemon(true);
			thread.start();
		});
		try {
			return download.get(waitSeconds, TimeUnit.SECONDS);
		} catch (TimeoutException e) {
			if (waitSeconds > 0) LOG.info("Download of %s takes longer than %ss; starting with the cached core, the new one is used next start", build.version(), waitSeconds);
			status.put("pendingVersion", build.version());
			return null;
		} catch (ExecutionException e) {
			LOG.warn("Download of %s failed: %s", build.version(), String.valueOf(e.getCause()));
			return null;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		}
	}

	/** Versions only go up within a channel; after switching channels one step back is allowed once. */
	private boolean shouldDownload(String offered, Cached cached, String channel) {
		if (cached == null) return true;
		if (offered.equals(cached.version)) return false;
		int compared = compareVersions(offered, cached.version);
		if (compared > 0) return true;
		return compared < 0 && !channel.equals(state.channel);
	}

	private Cached download(ReleaseClient client, ReleaseClient.Build build, Channel channel) {
		Path target = files.cachedJar(build.minecraft(), build.version());
		Path temporary = null;
		try {
			Files.createDirectories(target.getParent());
			temporary = Files.createTempFile(target.getParent(), ".download-", ".tmp");
			client.download(build, temporary, channel.credential);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
			synchronized (files) {
				state.minecraft = build.minecraft();
				state.version = build.version();
				state.channel = channel.name;
				state.sha256 = build.sha256();
				state.signature = build.signature();
				files.writeState(state);
			}
			LOG.info("Core %s downloaded and verified", build.version());
			return new Cached(build.version(), target);
		} catch (IOException | RuntimeException e) {
			throw new IllegalStateException(e.getMessage(), e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted", e);
		} finally {
			if (temporary != null) {
				try {
					Files.deleteIfExists(temporary);
				} catch (IOException ignored) {
					// A leftover temporary file is removed with the next prune.
				}
			}
		}
	}

	private void load(Cached chosen, ModsFolder mods, String minecraft) {
		LoaderModMetadata metadata;
		try {
			metadata = CoreInjector.readMetadata(chosen.jar);
			String inside = metadata.getVersion().getFriendlyString();
			if (!chosen.version.equals(inside)) throw new CoreInjector.IncompatibleCore("JAR says version " + inside);
		} catch (CoreInjector.IncompatibleCore | IOException e) {
			LOG.warn("Core %s cannot run here: %s", chosen.version, e.getMessage());
			status.put("mode", "none");
			status.put("message", "Xclipsen Mod " + chosen.version + " passt nicht zu dieser Installation: " + e.getMessage());
			return;
		}
		try {
			CoreInjector.inject(chosen.jar, metadata);
			LOG.info("Loaded core %s", chosen.version);
			status.put("mode", "injected");
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			LOG.warn("Injecting the core failed; copying it to mods/ for the next start", e);
			installFallback(chosen, mods);
			return;
		}
		synchronized (files) {
			String previous = state.lastStartedVersion;
			if (previous != null && !previous.equals(chosen.version)) status.put("previousVersion", previous);
			state.lastStartedVersion = chosen.version;
			files.writeState(state);
			files.pruneCache(minecraft, chosen.version, state.version);
		}
		status.put("coreVersion", chosen.version);
	}

	private void installFallback(Cached chosen, ModsFolder mods) {
		status.put("mode", "fallback");
		try {
			Path copy = mods.installFallback(chosen.jar, chosen.version);
			synchronized (files) {
				state.fallbackJar = copy.getFileName().toString();
				state.lastStartedVersion = null;
				files.writeState(state);
			}
			status.put("restartRequired", true);
			status.put("message", "Xclipsen Mod " + chosen.version + " wurde installiert. Bitte Minecraft neu starten.");
		} catch (IOException e) {
			LOG.warn("Copying the core to mods/ failed: %s", e.toString());
			status.put("message", "Xclipsen Mod konnte nicht geladen werden: " + e.getMessage());
		}
	}

	/** The core came from mods/: our fallback copy keeps running and is replaced by newer builds; others are removed. */
	private void handleDirectCore(ModContainer core, ModsFolder mods, LoaderFiles.Settings settings, String minecraft, String loaderVersion) {
		String version = core.getMetadata().getVersion().getFriendlyString();
		Path jar = core.getOrigin().getKind() == net.fabricmc.loader.api.metadata.ModOrigin.Kind.PATH
				&& core.getOrigin().getPaths().size() == 1 ? core.getOrigin().getPaths().get(0) : null;
		status.put("coreVersion", version);
		boolean fallbackCopy = jar != null && state.fallbackJar != null && mods.contains(jar)
				&& jar.getFileName().toString().equals(state.fallbackJar);
		if (!fallbackCopy) {
			LOG.info("Core %s was loaded directly from %s; it runs this time and is removed afterwards", version, jar);
			status.put("mode", "direct");
			if (jar != null && mods.contains(jar)) {
				mods.deleteAfterExit(List.of(jar));
				status.put("message", "Xclipsen Mod Core " + version + " lag direkt in mods/ und wird nach diesem Start entfernt; ab dem nächsten Start lädt der Loader ihn.");
			}
			// Fill the cache in the background so the next start does not depend on the network.
			if (settings.updates) prefetch(effectiveChannel(settings.channel), minecraft, loaderVersion);
			return;
		}

		status.put("mode", "fallback");
		LOG.info("Core %s runs from the fallback copy in mods/", version);
		if (!settings.updates) return;
		Cached cached = validCache(minecraft);
		Cached newer = update(effectiveChannel(settings.channel), minecraft, loaderVersion, cached, 0);
		Cached replacement = newer != null ? newer : cached;
		if (replacement != null && compareVersions(replacement.version, version) > 0) {
			Path target = mods.dir().resolve("xclipsen-mod-core-" + replacement.version + ".jar");
			mods.replaceAfterExit(List.of(jar), replacement.jar, target);
			synchronized (files) {
				state.fallbackJar = target.getFileName().toString();
				files.writeState(state);
			}
			status.put("pendingVersion", replacement.version);
		}
	}

	private void prefetch(Channel channel, String minecraft, String loaderVersion) {
		Thread thread = new Thread(() -> update(channel, minecraft, loaderVersion, validCache(minecraft), 0), "xclipsen-loader-prefetch");
		thread.setDaemon(true);
		thread.start();
	}

	private String readCredential() {
		String uuid = launchArgument("--uuid");
		if (uuid == null || !UUID_HEX.matcher(uuid.replace("-", "")).matches()) return null;
		String hex = uuid.replace("-", "").toLowerCase(Locale.ROOT);
		String dashed = hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20);
		try {
			if (!Files.isRegularFile(files.credentialsFile)) return null;
			Map<String, Object> json = Json.parseObject(Files.readString(files.credentialsFile, StandardCharsets.UTF_8));
			Map<String, Object> credentials = Json.object(json, "credentials");
			Map<String, Object> entry = credentials == null ? null : Json.object(credentials, ReleaseClient.BACKEND + "|" + dashed);
			if (entry == null) return null;
			String token = Json.string(entry, "token");
			long expiresAt = Json.number(entry, "expiresAt", 0);
			return token != null && CREDENTIAL.matcher(token).matches() && expiresAt > System.currentTimeMillis() ? token : null;
		} catch (IOException | RuntimeException e) {
			LOG.debug("Could not read the mod backend login: %s", e.toString());
			return null;
		}
	}

	private static String launchArgument(String name) {
		try {
			String[] args = FabricLoaderImpl.INSTANCE.getLaunchArguments(false);
			for (int i = 0; i + 1 < args.length; i++) {
				if (name.equals(args[i])) return args[i + 1];
			}
		} catch (RuntimeException ignored) {
			// No launch arguments available.
		}
		return null;
	}

	private void publishStatus() {
		try {
			fabric.getObjectShare().put(STATUS_KEY, Collections.unmodifiableMap(new LinkedHashMap<>(status)));
		} catch (RuntimeException e) {
			LOG.debug("Could not publish the loader status: %s", e.toString());
		}
	}

	private Path modsDir() {
		String override = System.getProperty("fabric.modsFolder");
		return override != null ? Path.of(override) : fabric.getGameDir().resolve("mods");
	}

	private Path originJar(String modId) {
		return fabric.getModContainer(modId)
				.map(ModContainer::getOrigin)
				.filter(origin -> origin.getKind() == net.fabricmc.loader.api.metadata.ModOrigin.Kind.PATH && origin.getPaths().size() == 1)
				.map(origin -> origin.getPaths().get(0))
				.orElse(null);
	}

	private String version(String modId) {
		return fabric.getModContainer(modId)
				.map(container -> container.getMetadata().getVersion().getFriendlyString())
				.orElseThrow(() -> new IllegalStateException(modId + " is not loaded"));
	}

	static int compareVersions(String left, String right) {
		try {
			return Version.parse(left).compareTo(Version.parse(right));
		} catch (VersionParsingException e) {
			return left.compareTo(right);
		}
	}
}
