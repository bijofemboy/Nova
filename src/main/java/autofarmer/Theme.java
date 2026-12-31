package autofarmer;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** The colors of the menu, the on-screen stats and the route line. */
enum Theme {
	EMERALD("Emerald", Items.EMERALD, 0xFF101813, 0xFF1C2A21, 0xFF2C4235, 0xFF3FD98A),
	NETHER("Nether", Items.BLAZE_POWDER, 0xFF1A0E0E, 0xFF2E1616, 0xFF4A2020, 0xFFFF6A3D),
	END("End", Items.ENDER_PEARL, 0xFF120E1C, 0xFF211935, 0xFF372A57, 0xFFC38BFF),
	OCEAN("Ocean", Items.HEART_OF_THE_SEA, 0xFF0C151D, 0xFF142738, 0xFF1F3F59, 0xFF4CC9FF),
	GOLD("Gold", Items.GOLD_INGOT, 0xFF19150B, 0xFF2D2613, 0xFF493D1C, 0xFFFFCC4D),
	STONE("Stone", Items.COBBLESTONE, 0xFF1E1E1E, 0xFF2F2F2F, 0xFF4A4A4A, 0xFFE0E0E0);

	final String title;
	private final Item icon;
	final int panel;
	final int raised;
	final int button;
	final int accent;

	Theme(String title, Item icon, int panel, int raised, int button, int accent) {
		this.title = title;
		this.icon = icon;
		this.panel = panel;
		this.raised = raised;
		this.button = button;
		this.accent = accent;
	}

	/** Made when needed, because items are not ready before a world is loaded. */
	ItemStack icon() {
		return new ItemStack(icon);
	}

	static Theme current() {
		for (Theme theme : values()) {
			if (theme.title.equals(AutoFarmer.config.theme)) return theme;
		}
		return EMERALD;
	}

	/** Normal text: nearly white, with a hint of the accent. */
	int text() {
		return shade(accent, 0.82);
	}

	/** Text that matters less, such as hints. */
	int muted() {
		return mix(accent, 0xFF8C8C8C, 0.7);
	}

	/** The background of a group of settings. */
	int card() {
		return mix(panel, raised, 0.6);
	}

	/** The inside of a text box. */
	int field() {
		return shade(panel, -0.4);
	}

	private static int mix(int a, int b, double part) {
		int result = 0xFF000000;
		for (int shift = 0; shift <= 16; shift += 8) {
			int from = a >> shift & 255, to = b >> shift & 255;
			result |= (int) Math.round(from + (to - from) * part) << shift;
		}
		return result;
	}

	/** Mixes white (above 0) or black (below 0) into a color. */
	static int shade(int color, double amount) {
		int to = amount > 0 ? 255 : 0;
		double part = Math.abs(amount);
		int result = color & 0xFF000000;
		for (int shift = 0; shift <= 16; shift += 8) {
			int c = color >> shift & 255;
			result |= (int) Math.round(c + (to - c) * part) << shift;
		}
		return result;
	}

	static int alpha(int color, int alpha) {
		return color & 0xFFFFFF | alpha << 24;
	}
}
