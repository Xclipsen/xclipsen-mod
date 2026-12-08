package de.xclipsen.loader;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.ModContainerImpl;
import net.fabricmc.loader.impl.discovery.ModCandidateImpl;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.ModMetadataParser;
import net.fabricmc.loader.impl.metadata.VersionOverrides;

/**
 * Adds the core JAR to Fabric's mod list while language adapters are being set up (Fabric Loader 0.20.x). After
 * this, Fabric itself collects the core's entrypoints ({@code setupMods}) and registers its Mixin configuration
 * ({@code FabricMixinBootstrap}), exactly as for a JAR from {@code mods/}.
 *
 * <p>{@code setupLanguageAdapters} is iterating {@code FabricLoaderImpl.mods} while this runs, so the field is
 * replaced by a copy instead of being modified.
 */
final class CoreInjector {
	static final String CORE_ID = "xclipsen_mod_core";

	private CoreInjector() {
	}

	/** Thrown when the core JAR itself is unusable here (wrong mod, unmet dependency); a fallback cannot help. */
	static final class IncompatibleCore extends Exception {
		IncompatibleCore(String message) {
			super(message);
		}
	}

	/** Reads and checks the core's metadata; returns it for {@link #inject}. */
	static LoaderModMetadata readMetadata(Path jar) throws IOException, IncompatibleCore {
		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		LoaderModMetadata metadata;
		try (JarFile file = new JarFile(jar.toFile())) {
			ZipEntry entry = file.getEntry("fabric.mod.json");
			if (entry == null) throw new IncompatibleCore("No fabric.mod.json in " + jar.getFileName());
			try (InputStream input = file.getInputStream(entry)) {
				metadata = ModMetadataParser.parseMetadata(input, jar.toString(), Collections.emptyList(),
						new VersionOverrides(), loader.getDependencyOverrides(), loader.isDevelopmentEnvironment());
			}
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw new IncompatibleCore("Unreadable core metadata: " + e);
		}
		if (!CORE_ID.equals(metadata.getId())) throw new IncompatibleCore("Unexpected mod id " + metadata.getId());

		// Fabric's resolver never sees the core, so its required dependencies are checked here.
		for (ModDependency dependency : metadata.getDependencies()) {
			if (dependency.getKind() != ModDependency.Kind.DEPENDS) continue;
			Optional<ModContainer> present = loader.getModContainer(dependency.getModId());
			if (present.isEmpty() || !dependency.matches(present.get().getMetadata().getVersion())) {
				throw new IncompatibleCore("Core requires " + dependency.getModId() + " " + dependency.getVersionRequirements());
			}
		}
		return metadata;
	}

	/** Adds the core to the mod list and the class path. Throws on any mismatch of Fabric's internals. */
	static void inject(Path jar, LoaderModMetadata metadata) throws ReflectiveOperationException {
		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		if (loader.isModLoaded(CORE_ID)) throw new IllegalStateException("Core is already loaded");

		Method createPlain = ModCandidateImpl.class.getDeclaredMethod("createPlain", List.class, LoaderModMetadata.class, boolean.class, Collection.class);
		createPlain.setAccessible(true);
		ModCandidateImpl candidate = (ModCandidateImpl) createPlain.invoke(null, List.of(jar), metadata, false, Collections.emptyList());
		ModContainerImpl container = new ModContainerImpl(candidate);

		Field modsField = FabricLoaderImpl.class.getDeclaredField("mods");
		modsField.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<ModContainerImpl> mods = (List<ModContainerImpl>) modsField.get(loader);
		Map<String, ModContainerImpl> modMap = modMap(loader);

		// Class path first: if it fails, the mod list is still untouched.
		FabricLauncherBase.getLauncher().addToClassPath(jar);

		List<ModContainerImpl> updated = new ArrayList<>(mods);
		updated.add(container);
		modsField.set(loader, updated);
		modMap.put(metadata.getId(), container);
		for (String provided : metadata.getProvides()) modMap.putIfAbsent(provided, container);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, ModContainerImpl> modMap(FabricLoaderImpl loader) {
		try {
			Field field = FabricLoaderImpl.class.getDeclaredField("modMap");
			field.setAccessible(true);
			return (Map<String, ModContainerImpl>) field.get(loader);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("Fabric Loader internals changed", e);
		}
	}
}
