package com.periut.retrodragon;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

import com.periut.retrodragon.window.MacBootstrap;
import com.periut.retrodragon.window.MainThread;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Entry point, and the one setting the mod has.
 *
 * <p>{@code retrodragon.backend} -- a JVM property, the environment variable
 * {@code RETRODRAGON_BACKEND}, or {@code backend=} in
 * {@code config/retrodragon.properties} -- chooses the renderer: {@code auto} (Metal on macOS,
 * OpenGL elsewhere), {@code metal}, {@code opengl}, or {@code legacy} for the game's own
 * fixed-function renderer on an OpenGL 2.1 context.
 */
public final class RetroDragon implements PreLaunchEntrypoint {
	public static final Logger LOGGER = LogManager.getLogger("RetroDragon");

	/** True once it is settled that the game talks to the driver itself. */
	public static volatile boolean legacy;
	/** True once LWJGL's GL classes have been pointed at the renderer, after which legacy is off the table. */
	public static volatile boolean glRewritten;

	private static String backend;

	/**
	 * A launch-time setting: the JVM property {@code retrodragon.<name>}, or failing that the
	 * environment variable {@code RETRODRAGON_<NAME>}, which is easier to set from some launchers.
	 */
	public static String setting(String name) {
		String value = System.getProperty("retrodragon." + name);
		return value != null ? value : System.getenv("RETRODRAGON_" + name.toUpperCase().replace('.', '_'));
	}

	public static synchronized String backend() {
		if (backend == null) {
			String value = setting("backend");
			Path file = FabricLoader.getInstance().getConfigDir().resolve("retrodragon.properties");
			if (value == null && Files.isRegularFile(file)) {
				Properties properties = new Properties();
				try (var in = Files.newInputStream(file)) {
					properties.load(in);
				} catch (Exception e) {
					LOGGER.warn("could not read {}: {}", file, e.toString());
				}
				value = properties.getProperty("backend");
			}
			backend = value == null ? "auto" : value.trim().toLowerCase();
		}
		return backend;
	}

	@Override
	public void onPreLaunch() {
		legacy = backend().equals("legacy");
		if (SelfTest.ENABLED) {
			SelfTest.watch();
		}
		if (System.getProperty("os.name", "").toLowerCase().contains("mac") && !MainThread.available()) {
			relaunchOnFirstThread();
		}
	}

	/**
	 * macOS only lets the process's first thread own a window, and a launcher starts the game on
	 * some other one. So the JVM is started again with {@code -XstartOnFirstThread} and
	 * {@link MacBootstrap} as its main class, which keeps thread 0 for the window and runs the game
	 * beside it; this process stays behind only to pass the exit code along.
	 *
	 * <p>The command is rebuilt from the running JVM rather than from the original arguments:
	 * launcher wrappers read their configuration from a stdin that is already consumed.
	 */
	private static void relaunchOnFirstThread() {
		if (System.getProperty("retrowindow.relaunched") != null) {
			throw new IllegalStateException("RetroDragon could not claim the first thread for the window");
		}
		try {
			List<String> command = new ArrayList<>();
			command.add(ProcessHandle.current().info().command().orElse(System.getProperty("java.home") + "/bin/java"));
			command.add("-Dretrowindow.relaunched=true");
			for (String key : new String[] { "java.library.path", "org.lwjgl.librarypath" }) {
				if (System.getProperty(key) != null) {
					command.add("-D" + key + "=" + System.getProperty(key));
				}
			}
			for (String name : System.getProperties().stringPropertyNames()) {
				if (name.startsWith("fabric.") && !name.equals("fabric.dli.main")) {
					command.add("-D" + name + "=" + System.getProperty(name));
				}
			}
			for (String argument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
				if (!argument.equals("-XstartOnFirstThread")) {
					command.add(argument);
				}
			}
			command.add("-XstartOnFirstThread");
			// The mod's own jar is appended so the system class loader can find MacBootstrap. Appended,
			// not prepended: loom matches its dev mod groups against exact classpath entries.
			command.add("-cp");
			command.add(System.getProperty("java.class.path") + File.pathSeparator + new File(
				MacBootstrap.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getAbsolutePath());
			command.add(MacBootstrap.class.getName());
			// Loader has already appended "/Fabric" to --versionType; a second loader would do it again.
			List<String> arguments = new ArrayList<>(Arrays.asList(FabricLoaderImpl.INSTANCE.getLaunchArguments(false)));
			int flag = arguments.indexOf("--versionType");
			if (flag >= 0 && flag + 1 < arguments.size()) {
				String value = arguments.get(flag + 1);
				if (value.equals("Fabric")) {
					arguments.subList(flag, flag + 2).clear();
				} else if (value.endsWith("/Fabric")) {
					arguments.set(flag + 1, value.substring(0, value.length() - "/Fabric".length()));
				}
			}
			command.addAll(arguments);
			Process child = new ProcessBuilder(command).inheritIO().start();
			Runtime.getRuntime().addShutdownHook(new Thread(child::destroy));
			System.exit(child.waitFor());
		} catch (Exception e) {
			throw new IllegalStateException("RetroDragon could not relaunch the game on the first thread", e);
		}
	}
}
