package com.periut.retrodragon.window;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * The window's identity on Linux: an app id, and on Wayland a {@code .desktop} file to go with it.
 *
 * <p>SDL hands {@link #APP_ID} to the compositor as the Wayland app id and to X11 as WM_CLASS. X11
 * also takes the icon straight from the window, but Wayland has no {@code _NET_WM_ICON}: GNOME and
 * KDE find a toplevel's icon and name through the desktop entry whose {@code StartupWMClass} matches
 * the app id, and without one the dock shows a generic icon whatever {@code SDL_SetWindowIcon} said.
 * So a hidden ({@code NoDisplay}) entry and its icon are written into the user's XDG data directory
 * for as long as the game runs, and removed again on exit.
 *
 * <p>{@code retrodragon.desktopfile=false} skips writing anything.
 */
final class LinuxDesktop {
	static final String APP_ID = "com.mojang.minecraft";

	private static final List<Path> written = new ArrayList<>();

	private LinuxDesktop() {
	}

	/** After SDL_Init, before the window is mapped. */
	static void install(String title) {
		if (!"wayland".equals(org.lwjgl.sdl.SDLVideo.SDL_GetCurrentVideoDriver())
			|| "false".equals(com.periut.retrodragon.RetroDragon.setting("desktopfile"))
			|| com.periut.retrodragon.SelfTest.ENABLED || !written.isEmpty()) {
			return;
		}
		try (InputStream template = LinuxDesktop.class.getResourceAsStream("/assets/legacy-lwjgl3/" + APP_ID + ".desktop");
			InputStream icon = LinuxDesktop.class.getResourceAsStream("/assets/retrodragon/icons/256.png")) {
			if (template == null || icon == null) {
				return;
			}
			Path data = dataHome();
			Path iconFile = data.resolve("icons").resolve("minecraft.png");
			Files.createDirectories(iconFile.getParent());
			Files.copy(icon, iconFile, StandardCopyOption.REPLACE_EXISTING);
			written.add(iconFile);

			Path entry = data.resolve("applications").resolve(APP_ID + ".desktop");
			Files.createDirectories(entry.getParent());
			Files.writeString(entry, String.format(new String(template.readAllBytes(), StandardCharsets.UTF_8),
				title, iconFile.toAbsolutePath()));
			written.add(entry);

			Runtime.getRuntime().addShutdownHook(new Thread(LinuxDesktop::uninstall, "retrodragon-desktop-file"));
			refresh(entry.getParent());
		} catch (IOException | RuntimeException e) {
			com.periut.retrodragon.RetroDragon.LOGGER.warn("could not write the Wayland desktop entry: {}", e.toString());
		}
	}

	private static void uninstall() {
		for (Path path : written) {
			try {
				Files.deleteIfExists(path);
			} catch (IOException ignored) {
			}
		}
		if (!written.isEmpty()) {
			refresh(written.get(written.size() - 1).getParent());
		}
	}

	private static void refresh(Path applications) {
		try {
			new ProcessBuilder("update-desktop-database", applications.toAbsolutePath().toString()).start();
		} catch (IOException ignored) {
			// not installed everywhere, and most compositors notice the file without it
		}
	}

	private static Path dataHome() {
		String xdg = System.getenv("XDG_DATA_HOME");
		if (xdg != null && !xdg.isEmpty()) {
			return Paths.get(xdg);
		}
		return Paths.get(System.getProperty("user.home")).resolve(".local/share");
	}
}
