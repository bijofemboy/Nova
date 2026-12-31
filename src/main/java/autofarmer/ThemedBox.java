package autofarmer;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** A text box in the colors of the theme. The text itself is a smaller box without a border inside the frame. */
class ThemedBox extends EditBox {
	private static final int SIDE = 5;
	private static final int TOP = 6;

	ThemedBox(Font font, int x, int y, int w, int h, String name) {
		super(font, x + SIDE, y + TOP, w - 2 * SIDE, h - 2 * TOP, Component.literal(name));
		setBordered(false);
		setTextColor(0xFFFFFFFF);
	}

	@Override
	public void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		Theme theme = Theme.current();
		int x = getX() - SIDE, y = getY() - TOP, right = getRight() + SIDE, bottom = getBottom() + TOP;
		int edge = isFocused() ? theme.accent : isMouseOver(mouseX, mouseY) ? Theme.shade(theme.button, 0.3) : theme.button;
		Draw.round(graphics, x, y, right - x, bottom - y, 5, edge);
		Draw.round(graphics, x + 1, y + 1, right - x - 2, bottom - y - 2, 4, theme.field());
		super.extractWidgetRenderState(graphics, mouseX, mouseY, delta);
	}

	/** The frame counts too, so that clicking its edge also selects the box. */
	@Override
	public boolean isMouseOver(double x, double y) {
		return active && visible && x >= getX() - SIDE && x < getRight() + SIDE && y >= getY() - TOP && y < getBottom() + TOP;
	}
}
