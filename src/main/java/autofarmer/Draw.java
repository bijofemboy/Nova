package autofarmer;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.util.HashMap;
import java.util.Map;

/** Shapes shared by the menu and the on-screen stats. */
class Draw {
	/** A picture of a white rounded box, in real pixels. hole: how thick the line is if it is only an outline, or 0. */
	private record Shape(int w, int h, int radius, int hole) {}

	private static final int SMALL = 80 * 80; // pixels: shapes up to this size are drawn in one piece, which is quicker
	private static final Map<Shape, Identifier> SHAPES = new HashMap<>();

	/** A box with evenly rounded corners. radius: in the same units as the size; at most half of it is used. */
	static void round(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int radius, int color) {
		round(graphics, x, y, w, h, radius, color, true);
	}

	/** The same with only the top corners rounded, for the title bar of a window. */
	static void roundTop(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int radius, int color) {
		round(graphics, x, y, w, h, radius, color, false);
	}

	/**
	 * Drawn in real pixels instead of the bigger ones of the menu, so that the curves are smooth. The parts don't overlap,
	 * so this works with see-through colors too.
	 */
	private static void round(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int radius, int color, boolean bottom) {
		if (w <= 0 || h <= 0) return;
		int scale = Math.max(1, Minecraft.getInstance().getWindow().getGuiScale());
		int left = x * scale, top = y * scale, right = left + w * scale, end = top + h * scale;
		int r = Math.min(radius * scale, Math.min(w, h) * scale / 2);
		graphics.pose().pushMatrix();
		graphics.pose().scale(1f / scale);
		if (bottom && w * scale * h * scale <= SMALL) {
			picture(graphics, new Shape(w * scale, h * scale, r, 0), left, top, 0, 0, w * scale, h * scale, color);
			graphics.pose().popMatrix();
			return;
		}
		int low = bottom ? end - r : end;
		if (r > 0) {
			corner(graphics, left, top, r, 0, 0, color);
			corner(graphics, right - r, top, r, r, 0, color);
			fill(graphics, left + r, top, right - r, top + r, color);
			if (bottom) {
				corner(graphics, left, low, r, 0, r, color);
				corner(graphics, right - r, low, r, r, r, color);
				fill(graphics, left + r, low, right - r, end, color);
			}
		}
		fill(graphics, left, top + r, right, low, color);
		graphics.pose().popMatrix();
	}

	private static void fill(GuiGraphicsExtractor graphics, int x1, int y1, int x2, int y2, int color) {
		if (x2 > x1 && y2 > y1) graphics.fill(x1, y1, x2, y2, color);
	}

	private static void corner(GuiGraphicsExtractor graphics, int x, int y, int r, int u, int v, int color) {
		picture(graphics, new Shape(2 * r, 2 * r, r, 0), x, y, u, v, r, r, color);
	}

	/** Draws a part of the shape, that starts at u, v in it. */
	private static void picture(GuiGraphicsExtractor graphics, Shape shape, int x, int y, int u, int v, int w, int h, int color) {
		graphics.blit(RenderPipelines.GUI_TEXTURED, SHAPES.computeIfAbsent(shape, Draw::paint), x, y, u, v, w, h, shape.w, shape.h, color);
	}

	/** Only the outline of a rounded box, one menu pixel thick. What is behind it stays as it is. */
	static void ring(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int radius, int color) {
		int scale = Math.max(1, Minecraft.getInstance().getWindow().getGuiScale());
		int left = x * scale, top = y * scale, right = left + w * scale, end = top + h * scale;
		int r = Math.min(radius * scale, Math.min(w, h) * scale / 2);
		Shape shape = new Shape(2 * r, 2 * r, r, scale);
		graphics.pose().pushMatrix();
		graphics.pose().scale(1f / scale);
		picture(graphics, shape, left, top, 0, 0, r, r, color);
		picture(graphics, shape, right - r, top, r, 0, r, r, color);
		picture(graphics, shape, left, end - r, 0, r, r, r, color);
		picture(graphics, shape, right - r, end - r, r, r, r, r, color);
		fill(graphics, left + r, top, right - r, top + scale, color);
		fill(graphics, left + r, end - scale, right - r, end, color);
		fill(graphics, left, top + r, left + scale, end - r, color);
		fill(graphics, right - scale, top + r, right, end - r, color);
		graphics.pose().popMatrix();
	}

	private static Identifier paint(Shape shape) {
		NativeImage image = new NativeImage(shape.w, shape.h, true);
		for (int x = 0; x < shape.w; x++) {
			for (int y = 0; y < shape.h; y++) {
				double part = covered(x, y, shape.w, shape.h, shape.radius);
				int in = shape.hole;
				if (in > 0) part -= covered(x - in, y - in, shape.w - 2 * in, shape.h - 2 * in, shape.radius - in);
				image.setPixel(x, y, (int) Math.round(part * 255) << 24 | 0xFFFFFF);
			}
		}
		String name = "shape_" + shape.w + "_" + shape.h + "_" + shape.radius + "_" + shape.hole;
		Identifier id = Identifier.fromNamespaceAndPath("autofarmer", name);
		DynamicTexture texture = new DynamicTexture(() -> "autofarmer " + name, image);
		texture.upload();
		Minecraft.getInstance().getTextureManager().register(id, texture);
		return id;
	}

	/** How much of this pixel is inside a rounded box of this size, from 0 to 1: that makes the edge smooth. */
	private static double covered(int x, int y, int w, int h, int r) {
		if (x < 0 || y < 0 || x >= w || y >= h) return 0;
		int inside = 0;
		for (int i = 0; i < 64; i++) {
			double px = x + (i % 8 + 0.5) / 8, py = y + (i / 8 + 0.5) / 8;
			double dx = px - Math.clamp(px, r, Math.max(r, w - r)), dy = py - Math.clamp(py, r, Math.max(r, h - r));
			if (dx * dx + dy * dy <= (double) r * r) inside++;
		}
		return inside / 64.0;
	}

	/** A button: dark edge, and a lighter line inside it that is the same on all sides. */
	static void button(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int color, int line, boolean glow) {
		round(graphics, x, y, w, h, 5, glow ? Theme.current().accent : 0xFF000000);
		round(graphics, x + 1, y + 1, w - 2, h - 2, 4, line);
		round(graphics, x + 2, y + 2, w - 4, h - 4, 3, color);
	}

	/** A window: dark frame with an accent line inside it. */
	static void panel(GuiGraphicsExtractor graphics, int x, int y, int w, int h, Theme theme) {
		round(graphics, x - 2, y - 2, w + 4, h + 4, 10, 0xFF000000);
		round(graphics, x - 1, y - 1, w + 2, h + 2, 9, Theme.shade(theme.accent, -0.35));
		round(graphics, x, y, w, h, 8, theme.panel);
	}

	/** A group of settings: a slightly lighter area with a thin accent edge. */
	static void card(GuiGraphicsExtractor graphics, int x, int y, int w, int h, Theme theme) {
		round(graphics, x, y, w, h, 6, Theme.shade(theme.accent, -0.6));
		round(graphics, x + 1, y + 1, w - 2, h - 2, 5, theme.card());
	}

	/** A see-through box over the game, with a thin accent edge. */
	static void overlay(GuiGraphicsExtractor graphics, int x, int y, int w, int h, Theme theme) {
		round(graphics, x, y, w, h, 6, Theme.alpha(theme.panel, 0xC8));
		ring(graphics, x, y, w, h, 6, Theme.shade(theme.accent, -0.15));
	}

	/** Like fit, but for lines like "Zombie-x50": shortens the name and keeps the count. */
	static String fitCount(Font font, String line, int width) {
		int at = line.lastIndexOf("-x");
		if (at < 0) return fit(font, line, width);
		String count = line.substring(at);
		return fit(font, line.substring(0, at), width - font.width(count)) + count;
	}

	/** Cuts text that is too long, ending it with dots. */
	static String fit(Font font, String text, int width) {
		if (font.width(text) <= width) return text;
		while (!text.isEmpty() && font.width(text + "..") > width) text = text.substring(0, text.length() - 1);
		return text + "..";
	}
}
