package com.periut.retrodragon.mixin;

import com.periut.retrodragon.asm.Public;
import net.minecraft.client.gui.screen.Screen;
import org.lwjgl.opengl.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(Screen.class)
public class ScreenClipboardMixin {

	/**
	 * @author moehreag
	 * @reason beta reads the clipboard through AWT, which is headless here; the window has its own
	 */
	@Overwrite
	public static String getClipboard(){
		return Display.getClipboard();
	}

	/**
	 * @author moehreag
	 * @reason Fix clipboard access on the LWJGL3 backends
	 */
	//@Overwrite
	@Public
	private static void setClipboard(String string){
		Display.setClipboard(string);
	}
}
