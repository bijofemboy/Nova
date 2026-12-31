package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Edit single waypoints, switch routes, and copy or paste a route as text. */
class RouteScreen extends Screen {
	private static final int ROWS = 6;
	private final Screen parent;
	private int page;
	private String message = "";

	RouteScreen(Screen parent) {
		super(Component.literal("Edit route"));
		this.parent = parent;
	}

	/** In the middle of the screen. The window is as high as the smallest screen the game has. */
	private int top() {
		return Math.max(0, (height - 240) / 2);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractBackground(graphics, mouseX, mouseY, delta);
		Draw.panel(graphics, width / 2 - 163, top() + 3, 326, 235, Theme.current());
		Draw.card(graphics, width / 2 - 159, top() + 31, 318, 136, Theme.current());
	}

	@Override
	protected void init() {
		Minecraft client = Minecraft.getInstance();
		if (client.level == null || client.player == null) return;
		Config config = AutoFarmer.config;
		String world = Farmer.worldKey(client);
		List<double[]> points = config.points(world);
		int left = width / 2 - 155;

		ThemedBox name = new ThemedBox(font, left, top() + 8, 130, 20, "Route name");
		name.setMaxLength(32);
		name.setValue(config.route);
		addRenderableWidget(name);
		button("Load / new", left + 135, top() + 8, 85, () -> load(name.getValue()));
		button("Next route", left + 225, top() + 8, 85, () -> {
			List<String> routes = config.routes(world);
			load(routes.get((routes.indexOf(config.route) + 1) % routes.size()));
		});

		int pages = Math.max(1, (points.size() + ROWS - 1) / ROWS);
		page = Math.max(0, Math.min(page, pages - 1));
		for (int row = 0; row < ROWS && page * ROWS + row < points.size(); row++) {
			int i = page * ROWS + row;
			int y = top() + 34 + row * 22;
			double[] p = points.get(i);
			label(String.format("%d: %.0f %.0f %.0f", i + 1, p[0], p[1], p[2]), left, y + 6);
			button("Up", left + 110, y, 28, () -> {
				if (i > 0) Collections.swap(points, i, i - 1);
				rebuildWidgets();
			});
			button("Dn", left + 140, y, 28, () -> {
				if (i < points.size() - 1) Collections.swap(points, i, i + 1);
				rebuildWidgets();
			});
			button("Move", left + 170, y, 38, () -> {
				points.set(i, myPosition());
				rebuildWidgets();
			});
			button("+After", left + 210, y, 42, () -> {
				points.add(i + 1, myPosition());
				rebuildWidgets();
			});
			button("Del", left + 254, y, 28, () -> {
				points.remove(i);
				rebuildWidgets();
			});
			button("Go", left + 284, y, 26, () -> {
				AutoFarmer.farmer.goTo(i);
				message = "Next waypoint: " + (i + 1);
				rebuildWidgets();
			});
		}

		button("< Page", left, top() + 169, 70, () -> {
			page--;
			rebuildWidgets();
		});
		label("Page " + (page + 1) + " of " + pages, left + 120, top() + 175);
		button("Page >", left + 240, top() + 169, 70, () -> {
			page++;
			rebuildWidgets();
		});

		button("Add here", left, top() + 191, 100, () -> {
			points.add(myPosition());
			page = (points.size() - 1) / ROWS;
			rebuildWidgets();
		});
		button("Copy route", left + 105, top() + 191, 100, () -> {
			StringBuilder text = new StringBuilder();
			for (double[] p : points) text.append(p[0]).append(' ').append(p[1]).append(' ').append(p[2]).append(';');
			client.keyboardHandler.setClipboard(text.toString());
			message = "Copied " + points.size() + " waypoints";
			rebuildWidgets();
		});
		button("Paste route", left + 210, top() + 191, 100, () -> paste(client, points));

		label(message, left, top() + 219);
		button("Back", left + 210, top() + 213, 100, this::onClose);
	}

	/** Replaces the route with "x y z" entries separated by semicolons or new lines. */
	private void paste(Minecraft client, List<double[]> points) {
		List<double[]> read = new ArrayList<>();
		try {
			for (String entry : client.keyboardHandler.getClipboard().split("[;\\n]")) {
				if (entry.isBlank()) continue;
				String[] n = entry.trim().split("[ ,]+");
				if (n.length != 3) throw new NumberFormatException();
				read.add(new double[] {Double.parseDouble(n[0]), Double.parseDouble(n[1]), Double.parseDouble(n[2])});
			}
		} catch (NumberFormatException e) {
			read.clear();
		}
		if (read.isEmpty()) {
			message = "Clipboard has no route in it";
		} else {
			points.clear();
			points.addAll(read);
			message = "Pasted " + read.size() + " waypoints";
		}
		rebuildWidgets();
	}

	private void load(String route) {
		String clean = route.trim().replace("#", "");
		AutoFarmer.config.route = clean.isEmpty() ? "default" : clean;
		AutoFarmer.farmer.goTo(0);
		page = 0;
		message = "Route: " + AutoFarmer.config.route;
		rebuildWidgets();
	}

	private double[] myPosition() {
		Minecraft client = Minecraft.getInstance();
		return new double[] {client.player.getX(), client.player.getY(), client.player.getZ()};
	}

	private void label(String text, int x, int y) {
		addRenderableWidget(new StringWidget(x, y, font.width(text), 9, Component.literal(text).withColor(Theme.current().text()), font));
	}

	private void button(String text, int x, int y, int w, Runnable action) {
		addRenderableWidget(new ThemedButton(x, y, w, 20, text, action));
	}

	@Override
	public void onClose() {
		Minecraft.getInstance().gui.setScreen(parent);
	}

	@Override
	public void removed() {
		AutoFarmer.config.save();
	}
}
