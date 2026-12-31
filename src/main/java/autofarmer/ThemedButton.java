package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/** A button in the colors of the theme, with an optional icon or on/off switch. */
class ThemedButton extends Button {
	private static final int RED = 0xFF9C3030;

	private final String text;
	private ItemStack icon;
	private Boolean on; // null: not a switch
	private Boolean start; // null: a normal button
	private boolean selected;
	private boolean left; // text on the left, for the tabs

	ThemedButton(int x, int y, int w, int h, String text, Runnable action) {
		super(x, y, w, h, Component.literal(text), button -> action.run(), Button.DEFAULT_NARRATION);
		this.text = text;
	}

	ThemedButton icon(ItemStack stack) {
		icon = stack;
		return this;
	}

	ThemedButton leftAligned() {
		left = true;
		return this;
	}

	ThemedButton toggle(boolean value) {
		on = value;
		return this;
	}

	/** The accent color to start a mode, red to stop it. */
	ThemedButton start(boolean value) {
		start = value;
		return this;
	}

	ThemedButton selected(boolean value) {
		selected = value;
		return this;
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		Theme theme = Theme.current();
		Font font = Minecraft.getInstance().font;
		int x = getX(), y = getY(), w = getWidth(), h = getHeight();
		boolean hover = isHovered() && active;
		int color = start != null ? start ? Theme.shade(theme.accent, -0.45) : RED : selected ? Theme.shade(theme.accent, -0.55) : theme.button;
		if (hover) color = Theme.shade(color, 0.14);
		Draw.button(graphics, x, y, w, h, color, selected ? Theme.shade(theme.accent, -0.2) : Theme.shade(color, 0.16), hover);

		int ty = y + (h - 8) / 2;
		int textColor = active ? 0xFFFFFFFF : theme.muted();
		if (on != null) { // name on the left, switch on the right
			graphics.text(font, Draw.fit(font, text, w - 36), x + 6, ty, textColor);
			int sx = x + w - 26, sy = y + (h - 10) / 2;
			Draw.round(graphics, sx, sy, 20, 10, 5, 0xFF000000);
			Draw.round(graphics, sx + 1, sy + 1, 18, 8, 4, on ? theme.accent : theme.field());
			int knob = on ? sx + 10 : sx;
			Draw.round(graphics, knob, sy, 10, 10, 5, 0xFF000000); // dark edge, to stand out in light themes
			Draw.round(graphics, knob + 1, sy + 1, 8, 8, 4, 0xFFF2F2F2);
			return;
		}
		int iconWidth = icon == null ? 0 : text.isEmpty() ? 16 : 20;
		String shown = Draw.fit(font, text, w - 8 - iconWidth);
		int tx = left ? x + 5 : x + (w - iconWidth - font.width(shown)) / 2;
		if (icon != null) graphics.fakeItem(icon, tx, y + (h - 16) / 2);
		graphics.text(font, shown, tx + iconWidth, ty, textColor);
	}
}
