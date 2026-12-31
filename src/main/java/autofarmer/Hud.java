package autofarmer;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The small box with kills and catches, drawn over the game. */
class Hud {
	private static final int MAX_MOBS = 6;
	static final String[] CORNERS = {"Top left", "Top right", "Bottom left", "Bottom right"};

	private static int height; // of the box as it is drawn now, or 0

	/** How much room this box takes in a corner, so that the inventory can go next to it. */
	static int taken(boolean right, boolean bottom) {
		int corner = Math.floorMod(AutoFarmer.config.hudCorner, 4);
		return height > 0 && right == (corner % 2 == 1) && bottom == (corner >= 2) ? height + 4 : 0;
	}

	static void draw(GuiGraphicsExtractor graphics, DeltaTracker delta) {
		height = 0;
		Config config = AutoFarmer.config;
		Minecraft client = Minecraft.getInstance();
		if (!config.showHud || client.player == null || client.gui.screen() != null) return;
		boolean running = AutoFarmer.running();
		if (!running && Stats.kills.isEmpty() && Stats.catches == 0 && AutoFarmer.crops.broken == 0 && AutoFarmer.bats.used == 0) return;

		Theme theme = Theme.current();
		Font font = client.font;
		List<String> lines = new ArrayList<>();
		lines.add(Stats.time());
		if (AutoFarmer.commissions.running()) {
			CommissionTask task = AutoFarmer.commissions.task;
			lines.add(Draw.fit(font, task.status(), 160));
			for (Commission c : task.commissions) {
				lines.add(" " + Draw.fit(font, c.name(), 120) + " " + (c.done() ? "DONE" : Math.round(c.progress() * 100) + "%"));
			}
			lines.add("Handed in: " + task.claimed);
		}
		if (AutoFarmer.crops.running || AutoFarmer.crops.broken > 0) {
			if (AutoFarmer.crops.running) lines.add(AutoFarmer.crops.status());
			lines.add("Crops: " + String.format(Locale.US, "%,d", AutoFarmer.crops.broken));
			lines.add(String.format(Locale.US, "%,d", AutoFarmer.crops.perHour()) + " an hour");
		}
		Bats bats = AutoFarmer.bats;
		if (bats.running || bats.used > 0) {
			if (bats.running) {
				if (!bats.hub().isEmpty()) lines.add(bats.hub());
				lines.add(bats.status());
			}
			lines.add("Fireworks: " + bats.used + "  (" + Bats.count(client.player) + " left)");
			lines.add("Purple candy: " + String.format(Locale.US, "%,d", bats.candy));
			lines.add("Profit: " + Bats.coins(bats.profit()) + "  (" + Bats.coins(bats.profitPerHour()) + "/h)");
		}
		if (!Stats.kills.isEmpty() || AutoFarmer.hunter.running) {
			lines.add("Kills: " + Stats.total(Stats.kills) + "  (" + Stats.perHour() + "/h)");
			addMobs(font, lines, Stats.kills);
		}
		if (Stats.catches > 0 || AutoFarmer.fisher.running) {
			lines.add("Catches: " + Stats.catches);
			if (!Stats.fished.isEmpty()) {
				lines.add("Mobs fished: " + Stats.total(Stats.fished));
				addMobs(font, lines, Stats.fished);
			}
		}

		String title = AutoFarmer.status();
		int w = font.width(title) + 14;
		for (String line : lines) w = Math.max(w, font.width(line));
		w += 12;
		int h = 18 + lines.size() * 10 + 3;
		height = h;
		int corner = Math.floorMod(config.hudCorner, 4);
		int x = corner % 2 == 0 ? 6 : graphics.guiWidth() - w - 6;
		int y = corner < 2 ? 6 : graphics.guiHeight() - h - 6;

		Draw.overlay(graphics, x, y, w, h, theme);
		Draw.roundTop(graphics, x + 1, y + 1, w - 2, 13, 5, Theme.alpha(theme.raised, 0xE0));
		Draw.round(graphics, x + 6, y + 4, 6, 6, 3, running ? 0xFF46E070 : 0xFFE05050); // status light
		graphics.text(font, title, x + 16, y + 3, theme.accent);
		int ty = y + 18;
		for (String line : lines) {
			boolean mob = line.startsWith(" ");
			graphics.text(font, line.trim(), x + (mob ? 12 : 6), ty, mob ? 0xFFC8C8C8 : 0xFFFFFFFF);
			ty += 10;
		}
	}

	private static void addMobs(Font font, List<String> lines, Map<String, Integer> counts) {
		List<String> mobs = Stats.lines(counts);
		for (String mob : mobs.subList(0, Math.min(MAX_MOBS, mobs.size()))) lines.add(" " + Draw.fitCount(font, mob, 130));
		if (mobs.size() > MAX_MOBS) lines.add(" +" + (mobs.size() - MAX_MOBS) + " more");
	}
}
