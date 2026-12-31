package autofarmer;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/** The menu: a window with item tabs down its left side, in the colors of the chosen theme. */
class FarmerScreen extends Screen {
	private static final int W = 320;
	private static final int H = 226;
	private static final int ROWS = 4;
	private static final int COLUMN = 146; // width of one of the two columns in a card
	private static final int SECOND = 154; // where the second column starts
	private static final int FOOT = H - 23; // the row of buttons at the bottom

	private enum Tab {
		HOME("Home", "Start and stop everything", Items.COMPASS),
		HUNT("Hunt", "Finds and kills the mob you choose", Items.DIAMOND_SWORD),
		WAYPOINTS("Waypoints", "Walks a route and fights on the way", Items.FILLED_MAP),
		FISHING("Fishing", "Reels in and casts again", Items.FISHING_ROD),
		FARMING("Farming", "First type /setspawn at the start of your farm", Items.WHEAT),
		BATS("Bats", "Launches a bat firework in every hub", Items.FIREWORK_ROCKET),
		COMMISSIONS("Commissions", "Does your Dwarven Mines commissions", Items.DIAMOND_PICKAXE),
		STATS("Stats", "What you killed and caught", Items.BOOK),
		LOOK("Look", "Theme and what is shown in the game", Items.PAINTING),
		SETTINGS("Settings", "Shared by all modes", Items.REDSTONE);

		final String title;
		final String about;
		final Item icon;

		Tab(String title, String about, Item icon) {
			this.title = title;
			this.about = about;
			this.icon = icon;
		}
	}

	/** What the commissions tab shows. */
	private enum Page { MAIN, OPTIONS, ITEMS, TURNS }

	private record Card(String title, int x, int y, int w, int h) {}

	private record Label(String text, int x, int y, int color) {}

	private static Tab tab = Tab.HOME;
	private static int page;
	private static boolean catchOptions;
	private static boolean waypointOptions;
	private static Page commissionPage = Page.MAIN;
	private static String cropHint = ""; // why an end spot could not be added

	private final List<Card> cards = new ArrayList<>();
	private final List<Label> labels = new ArrayList<>();
	private boolean choosingKey; // the next key pressed becomes the menu key
	private int left;
	private int top;
	private int side; // width of the tabs: with names if there is room for them

	FarmerScreen() {
		super(Component.literal("AutoFarmer"));
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractBackground(graphics, mouseX, mouseY, delta);
		Theme theme = Theme.current();
		int x = left - 8;
		Draw.panel(graphics, x, top, W, H, theme);
		Draw.roundTop(graphics, x, top, W, 18, 8, theme.raised);
		graphics.fill(x, top + 18, x + W, top + 19, theme.accent);
		graphics.text(font, "AutoFarmer", left, top + 5, theme.accent);
		String status = AutoFarmer.status();
		int sx = x + W - 8 - font.width(status);
		graphics.text(font, status, sx, top + 5, 0xFFFFFFFF);
		Draw.round(graphics, sx - 12, top + 5, 8, 8, 4, 0xFF000000);
		Draw.round(graphics, sx - 11, top + 6, 6, 6, 3, AutoFarmer.running() ? 0xFF46E070 : 0xFFE05050);

		// what this tab is about
		graphics.fakeItem(new ItemStack(tab.icon), left, top + 24);
		graphics.text(font, tab.title, left + 22, top + 24, 0xFFFFFFFF);
		graphics.text(font, tab.about, left + 22, top + 34, theme.muted());
		for (Card card : cards) {
			Draw.card(graphics, card.x, card.y, card.w, card.h, theme);
			graphics.text(font, card.title, card.x + 6, card.y + 3, theme.accent);
		}
		for (Label label : labels) graphics.text(font, label.text, label.x, label.y, label.color);
	}

	@Override
	protected void init() {
		labels.clear();
		cards.clear();
		boolean names = width >= W + 100;
		side = names ? 92 : 28;
		left = Math.max(side + 2, (width - W - side) / 2 + side) + 8;
		top = Math.max(4, (height - H) / 2);
		Minecraft client = Minecraft.getInstance();

		for (Tab t : Tab.values()) {
			ThemedButton button = new ThemedButton(left - 8 - side, top + 20 + t.ordinal() * 20, side - 2, 20, names ? t.title : "", () -> {
				tab = t;
				choosingKey = false;
				rebuildWidgets();
			}).icon(new ItemStack(t.icon)).selected(tab == t);
			if (names) button.leftAligned();
			else button.setTooltip(Tooltip.create(Component.literal(t.title)));
			addRenderableWidget(button);
		}

		switch (tab) {
			case HOME -> homeTab(client);
			case HUNT -> huntTab(client);
			case WAYPOINTS -> waypointTab(client);
			case FISHING -> fishingTab(client);
			case FARMING -> farmingTab(client);
			case BATS -> batTab(client);
			case COMMISSIONS -> commissionTab(client);
			case STATS -> statsTab();
			case LOOK -> lookTab();
			default -> settingsTab();
		}
		button("Done", left + 102, top + FOOT, 100, this::onClose);
	}

	private void statsTab() {
		card("This session", 46, 36);
		label("Time running: " + Stats.time(), left + 6, top + 59);
		label("Kills: " + Stats.total(Stats.kills) + "  (" + Stats.perHour() + "/h)", left + 6, top + 70);
		label("Catches: " + Stats.catches, left + SECOND, top + 59);
		label("Mobs fished: " + Stats.total(Stats.fished), left + SECOND, top + 70);
		card("Killed", left, 85, 150, 114);
		card("Fished up", left + SECOND, 85, 150, 114);
		column(Stats.lines(Stats.kills), left + 6);
		column(Stats.lines(Stats.fished), left + SECOND + 6);
		button("Reset", left, top + FOOT, 98, () -> {
			Stats.reset();
			rebuildWidgets();
		});
		button("Refresh", left + 206, top + FOOT, 98, this::rebuildWidgets);
	}

	private void column(List<String> lines, int x) {
		int rows = 8;
		for (int i = 0; i < Math.min(rows, lines.size()); i++) {
			boolean more = i == rows - 1 && lines.size() > rows;
			label(more ? "+" + (lines.size() - i) + " more" : Draw.fitCount(font, lines.get(i), 140), x, top + 98 + i * 11);
		}
		if (lines.isEmpty()) labels.add(new Label("Nothing yet", x, top + 98, Theme.current().muted()));
	}

	private void lookTab() {
		Config config = AutoFarmer.config;
		card("Theme", 46, 63);
		for (Theme theme : Theme.values()) {
			int n = theme.ordinal();
			addRenderableWidget(new ThemedButton(third(n % 3), top + 59 + n / 3 * 24, 98, 22, theme.title, () -> {
				config.theme = theme.title;
				rebuildWidgets();
			}).icon(theme.icon()).selected(theme == Theme.current()));
		}
		card("In the game", 112, 80);
		toggle("On-screen stats", config.showHud, left + 4, 125, v -> config.showHud = v);
		button("Stats: " + Hud.CORNERS[Math.floorMod(config.hudCorner, 4)], left + SECOND, top + 125, COLUMN, () -> {
			config.hudCorner = Math.floorMod(config.hudCorner + 1, 4);
			rebuildWidgets();
		});
		toggle("Route and target", config.showRoute, left + 4, 147, v -> config.showRoute = v);
		toggle("Show waypoints", config.showWaypoints, left + SECOND, 147, v -> {
			config.showWaypoints = v;
			config.markers = v;
		});
		int place = Math.floorMod(config.inventoryPlace, InventoryHud.PLACES.length);
		toggle("Show inventory", config.showInventory, left + 4, 169, v -> config.showInventory = v);
		button("Items: " + InventoryHud.PLACES[place], left + SECOND, top + 169, COLUMN, () -> {
			config.inventoryPlace = (place + 1) % InventoryHud.PLACES.length;
			rebuildWidgets();
		});
	}

	private void homeTab(Minecraft client) {
		Config config = AutoFarmer.config;
		card("Modes", 45, 133);
		huntButton(client, left + 4, 57, COLUMN);
		label("Target: " + shorten(config.mob.isBlank() ? "none" : config.mob, 18), left + SECOND + 4, top + 63);
		waypointButton(client, left + 4, 77, COLUMN);
		int points = client.level == null ? 0 : config.points(Farmer.worldKey(client)).size();
		label(points + (points == 1 ? " point" : " points") + ", route: " + shorten(config.route, 10),
				left + SECOND + 4, top + 83);
		fishingButton(client, left + 4, 97, COLUMN);
		label("Catches: " + Stats.catches, left + SECOND + 4, top + 103);
		commissionButton(client, left + 4, 117, COLUMN);
		label("Handed in: " + AutoFarmer.commissions.task.claimed, left + SECOND + 4, top + 123);
		cropButton(client, left + 4, 137, COLUMN);
		label("Crops: " + AutoFarmer.crops.broken + "  (" + AutoFarmer.crops.perHour() + "/h)", left + SECOND + 4, top + 143);
		batButton(client, left + 4, 157, COLUMN);
		label("Used: " + AutoFarmer.bats.used + ", " + Bats.coins(AutoFarmer.bats.profit()), left + SECOND + 4, top + 163);
		button("Stop everything", left, top + 181, 150, () -> {
			AutoFarmer.stopAll(client);
			rebuildWidgets();
		}).active = AutoFarmer.running();
		String key = AutoFarmer.menuKey.getTranslatedKeyMessage().getString();
		button(choosingKey ? "Press a key... (Esc)" : "Menu key: " + key + "  (change)",
				left + SECOND, top + 181, 150, () -> {
					choosingKey = !choosingKey;
					rebuildWidgets();
				});
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (!choosingKey) return super.keyPressed(event);
		choosingKey = false;
		if (event.key() != InputConstants.KEY_ESCAPE) {
			AutoFarmer.menuKey.setKey(InputConstants.getKey(event));
			KeyMapping.resetMapping();
			Minecraft.getInstance().options.save();
		}
		rebuildWidgets();
		return true;
	}

	private void huntButton(Minecraft client, int x, int y, int w) {
		startButton("hunting", AutoFarmer.hunter.running, x, y, w,
				() -> AutoFarmer.hunter.stop(client, "stopped"), () -> AutoFarmer.hunter.start(client));
	}

	private void waypointButton(Minecraft client, int x, int y, int w) {
		startButton("waypoints", AutoFarmer.farmer.running, x, y, w,
				() -> AutoFarmer.farmer.stop(client, "stopped"), () -> AutoFarmer.farmer.start(client));
	}

	private void fishingButton(Minecraft client, int x, int y, int w) {
		startButton("fishing", AutoFarmer.fisher.running, x, y, w,
				() -> AutoFarmer.fisher.stop(client, "stopped"), () -> AutoFarmer.fisher.start(client));
	}

	private void cropButton(Minecraft client, int x, int y, int w) {
		startButton("farming", AutoFarmer.crops.running, x, y, w,
				() -> AutoFarmer.crops.stop(client, "stopped"), () -> AutoFarmer.crops.start(client));
	}

	private void batButton(Minecraft client, int x, int y, int w) {
		startButton("bats", AutoFarmer.bats.running, x, y, w,
				() -> AutoFarmer.bats.stop(client, "stopped"), () -> AutoFarmer.bats.start(client));
	}

	private void batTab(Minecraft client) {
		Config config = AutoFarmer.config;
		Bats bats = AutoFarmer.bats;
		batButton(client, left, 46, 304);
		card("Hubs", 69, 57);
		tip(whole("Stop after", config.batHubs, left + 6, 82, 0, 100000, v -> config.batHubs = v),
				"Number of hubs, then it stops. 0 goes on until you are out of fireworks.");
		tip(number("Seconds per hub", config.batSwap, left + SECOND, 82, 3, 120, v -> config.batSwap = v),
				"The least time from one hub to the next. With Fast on, only used after the server refused to switch.");
		toggle("Fast", config.batFast, left + 4, 104, v -> config.batFast = v);
		label("Skip hubs", left + SECOND, top + 110);
		EditBox skip = box(left + SECOND + 58, top + 104, 88, config.batSkip);
		skip.setTextColor(Hubs.numbers(config.batSkip) == null ? 0xFFFF6060 : 0xFFFFFFFF);
		skip.setResponder(text -> {
			boolean right = Hubs.numbers(text) != null;
			skip.setTextColor(right ? 0xFFFFFFFF : 0xFFFF6060); // red: not used like this
			if (right) config.batSkip = text.strip();
		});
		tip(skip, "Numbers of the hubs it should not go to, like: 3, 7, 20-24");
		toggle("Bag ping", config.bagPing, left, FOOT, 98, v -> config.bagPing = v);
		card("Prices, in thousands of coins", 128, 35);
		tip(number("One firework", config.batPrice, left + 6, 140, 0, 10000, v -> config.batPrice = v), "What you paid for one.");
		tip(number("One candy", config.candyPrice, left + SECOND, 140, 0, 10000, v -> config.candyPrice = v), "What you sell one Purple Candy for.");
		card("So far", 165, 36);
		label("Fireworks: " + bats.used + (client.player == null ? "" : "  (" + Bats.count(client.player) + " left)"), left + 6, top + 178);
		label("Purple candy: " + bats.candy, left + SECOND + 2, top + 178);
		label("Profit: " + Bats.coins(bats.profit()), left + 6, top + 189);
		label("An hour: " + Bats.coins(bats.profitPerHour()), left + SECOND + 2, top + 189);
	}

	private void farmingTab(Minecraft client) {
		Config config = AutoFarmer.config;
		cropButton(client, left, 46, 304);
		card("Your farm", 70, 80);
		button("Save view", left + 4, top + 83, COLUMN, () -> {
			if (client.player == null) return;
			config.cropView = true;
			config.cropYaw = Crops.straight(client.player.getYRot());
			config.cropPitch = Math.round(client.player.getXRot() * 100) / 100.0;
			rebuildWidgets();
		});
		label(config.cropView ? String.format(Locale.ROOT, "Saved: %.1f / %.1f", config.cropYaw, config.cropPitch)
				: "Not saved: uses your view", left + SECOND + 2, top + 89);
		button("Keys: " + config.cropKeys().text, left + 4, top + 105, COLUMN, () -> {
			config.cropKeys = config.cropKeys().next();
			rebuildWidgets();
		});
		tip(whole("Hoe slot", config.cropSlot, left + SECOND, 105, 0, 9, v -> config.cropSlot = v),
				"Hotbar slot of your hoe, 1 to 9. 0 uses what you hold.");
		tip(whole("Row distance", config.cropGap, left + 6, 127, 0, 20, v -> config.cropGap = v),
				"Blocks from the middle of one row to the next, 1 to 20. 0 finds it. Leave it 0 if your farm drops down.");
		hint("0 = finds it", left + SECOND, 133);
		card("End of the farm", 154, 46);
		List<double[]> ends = client.level == null ? List.of() : AutoFarmer.crops.ends();
		button("Add end spot", third(0), top + 167, 98, () -> {
			if (client.player == null || client.level == null) return;
			cropHint = !client.player.onGround() && !client.player.isInWater() ? "Stand on the ground there first"
					: Crops.elsewhere() ? "This is not your Garden" : "";
			if (cropHint.isEmpty()) {
				AutoFarmer.crops.ends().add(new double[] {client.player.getX(), client.player.getY(), client.player.getZ()});
			}
			rebuildWidgets();
		});
		button("Remove last", third(1), top + 167, 98, () -> {
			cropHint = "";
			if (client.level != null && !AutoFarmer.crops.ends().isEmpty()) AutoFarmer.crops.ends().removeLast();
			rebuildWidgets();
		});
		label(ends.size() + (ends.size() == 1 ? " spot" : " spots"), third(2) + 4, top + 173);
		hint(!cropHint.isEmpty() ? cropHint : AutoFarmer.crops.running ? "Start farming again to use changes"
				: "Stand where the last row ends, then add it", left + 6, 189);
	}

	private void commissionButton(Minecraft client, int x, int y, int w) {
		startButton("commissions", AutoFarmer.commissions.running(), x, y, w,
				() -> AutoFarmer.commissions.stop("stopped"), () -> AutoFarmer.commissions.start(client));
	}

	private void commissionTab(Minecraft client) {
		Config config = AutoFarmer.config;
		if (commissionPage != Page.MAIN) back(() -> commissionPage = Page.MAIN);
		switch (commissionPage) {
			case OPTIONS -> commissionOptions(config);
			case ITEMS -> commissionItems(config);
			case TURNS -> turnOptions(config);
			default -> commissionMain(client, config);
		}
	}

	private void commissionMain(Minecraft client, Config config) {
		commissionButton(client, left, 46, 304);
		card("What to do", 69, 36);
		toggle("Mithril", config.doMithril, third(0), 82, 98, v -> config.doMithril = v);
		toggle("Titanium", config.doTitanium, third(1), 82, 98, v -> config.doTitanium = v);
		toggle("Mobs", config.doMobs, third(2), 82, 98, v -> config.doMobs = v);
		card("Progress", 108, 65);
		CommissionTask task = AutoFarmer.commissions.task;
		label(shorten(task.status(), 44), left + 6, top + 121);
		int i = 0;
		for (Commission c : task.commissions) {
			if (i == 4) break; // two rows of two
			label(shorten(c.name(), 16) + " " + (c.done() ? "DONE" : Math.round(c.progress() * 100) + "%"),
					left + 6 + i % 2 * 150, top + 134 + i / 2 * 11);
			i++;
		}
		hint("Learns paths where you walk. Points known: " + AutoFarmer.commissions.map().points.size(), left + 6, 160);
		page("Options...", 0, Page.OPTIONS);
		page("Hotbar slots...", 1, Page.ITEMS);
		page("Mining turns...", 2, Page.TURNS);
	}

	private void page(String name, int column, Page page) {
		button(name, left + column * 102, top + 177, 100, () -> {
			commissionPage = page;
			rebuildWidgets();
		});
	}

	private void commissionOptions(Config config) {
		card("Options", 46, 102);
		toggle("Use Royal Pigeon", config.usePigeon, left + 4, 59, v -> config.usePigeon = v);
		toggle("Aspect of the End", config.useAspect, left + SECOND, 59, v -> config.useAspect = v);
		toggle("Stop when full", config.stopWhenFull, left + 4, 81, v -> config.stopWhenFull = v);
		toggle("Sneak while mining", config.sneakMining, left + SECOND, 81, v -> config.sneakMining = v);
		toggle("Use /warp forge", config.forgeWarp, left + 4, 103, v -> config.forgeWarp = v);
		toggle("Pickaxe ability", config.useAbility, left + SECOND, 103, v -> config.useAbility = v);
		toggle("Stop at low fuel", config.fuelStop, left + 4, 125, v -> config.fuelStop = v);
	}

	private void commissionItems(Config config) {
		card("Hotbar slots (1-9)", 46, 102);
		mobSlot("Pickaxe", config.toolSlot, 59, 1, v -> config.toolSlot = v);
		mobSlot("Goblins (your weapon)", config.weaponSlot, 81, 1, v -> config.weaponSlot = v);
		mobSlot("Glacite Walkers (0 = pickaxe slot)", config.walkerSlot, 103, 0, v -> config.walkerSlot = v);
		mobSlot("Treasure Hoarders (0 = weapon slot)", config.hoarderSlot, 125, 0, v -> config.hoarderSlot = v);
	}

	/** How the view moves while mining. The limits keep a turn short enough that no block is skipped for it. */
	private void turnOptions(Config config) {
		card("Turning to a block", 46, 80);
		tip(whole("Turn time (ms)", config.turnTime, left + 6, 59, 100, 500, v -> config.turnTime = v),
				"The shortest time for a normal turn. 100 to 500.");
		tip(whole("Extra time (ms)", config.turnExtra, left + SECOND, 59, 0, 500, v -> config.turnExtra = v),
				"Up to this much is added at random. 0 to 500.");
		tip(whole("Small turns (%)", config.smallTurnPercent, left + 6, 81, 30, 100, v -> config.smallTurnPercent = v),
				"Turns under 45 degrees take this part of the time. 30 to 100.");
		tip(whole("Large turns (%)", config.largeTurnPercent, left + SECOND, 81, 100, 120, v -> config.largeTurnPercent = v),
				"Turns over 100 degrees take this part of the time. 100 to 120.");
		tip(whole("Curve (%)", config.curvePercent, left + 6, 103, 0, 40, v -> config.curvePercent = v),
				"How far a turn bends aside, compared to its size. 0 is a straight line, 40 the most.");
		card("Second point on the same block", 128, 36);
		toggle("Second aim point", config.randomizedRotations, left + 4, 141, v -> config.randomizedRotations = v);
		tip(whole("Chance (%)", config.secondAimPercent, left + SECOND, 141, 0, 100, v -> config.secondAimPercent = v),
				"How often it moves to a second point before breaking the block. 0 to 100.");
		card("Looking down while walking", 166, 35);
		tip(whole("From (degrees)", config.lookDownFrom, left + 6, 178, 0, 30, v -> config.lookDownFrom = v), "0 to 30.");
		tip(whole("To (degrees)", config.lookDownTo, left + SECOND, 178, 0, 30, v -> config.lookDownTo = v), "0 to 30.");
		button("Defaults", left + 206, top + FOOT, 98, () -> {
			config.resetTurns();
			rebuildWidgets();
		});
	}

	private void mobSlot(String name, int value, int y, int min, IntConsumer set) {
		label(name, left + 6, top + y + 6);
		wholeBox(value, left + 244, y, 56, min, 9, set);
	}

	private void startButton(String mode, boolean running, int x, int y, int w, Runnable stop, Runnable start) {
		addRenderableWidget(new ThemedButton(x, top + y, w, 20, (running ? "STOP " : "START ") + mode, () -> {
			if (running) {
				stop.run();
				rebuildWidgets();
			} else {
				onClose();
				start.run();
			}
		}).start(!running));
	}

	private static String shorten(String text, int length) {
		return text.length() > length ? text.substring(0, length) + "..." : text;
	}

	private void settingsTab() {
		Config config = AutoFarmer.config;
		card("Combat", 46, 36);
		number("Reach", config.reach, left + 6, 59, 1, 3, v -> config.reach = v);
		number("Hit delay (s)", config.attackDelay, left + SECOND, 59, 0.1, 5, v -> config.attackDelay = v);
		card("Movement", 84, 79);
		toggle("Sprint", config.sprint, left + 4, 97, v -> config.sprint = v);
		toggle("Sprint-jump", config.sprintJump, left + SECOND, 97, v -> config.sprintJump = v);
		toggle("Jump over gaps", config.leaps, left + 4, 119, v -> config.leaps = v);
		if (minecraft.player != null) { // found out by itself, so there is nothing to set
			label(String.format(Locale.ROOT, "Jump height: %.1f (auto)", Walker.jumpHeight(minecraft.player)), left + SECOND + 2, top + 125);
		}
		toggle("Fall damage", config.fallDamage, left + 4, 141, v -> config.fallDamage = v);
		toggle("Human-like", config.humanLike, left + SECOND, 141, v -> config.humanLike = v);
		card("Safety", 165, 36);
		toggle("Stop at low health", config.healthStop, left + 4, 178, v -> config.healthStop = v);
		number("Min health", config.minHealth, left + SECOND, 178, 1, 20, v -> config.minHealth = v);
		toggle("Test log", config.testLog, left, FOOT, 98, v -> config.testLog = v);
	}

	private void huntTab(Minecraft client) {
		Config config = AutoFarmer.config;
		huntButton(client, left, 46, 304);
		card("Target", 69, 58);
		label("Mob type or name", left + 6, top + 88);
		EditBox mob = box(left + 110, top + 82, 190, config.mob);
		mob.setResponder(text -> config.mob = text.trim().toLowerCase());
		number("Search range", config.huntRange, left + 6, 104, 4, 128, v -> config.huntRange = v);
		toggle("Player-type mobs", config.playerTargets, left + SECOND, 104, v -> config.playerTargets = v);
		card("Nearby (click to choose)", 130, 60);
		button("Refresh", left + 206, top + FOOT, 98, this::rebuildWidgets);
		if (client.level == null || client.player == null) return;

		List<Entity> near = new ArrayList<>();
		for (Entity entity : client.level.entitiesForRendering()) {
			if (Farmer.canTarget(entity)
					&& entity.distanceToSqr(client.player) < config.huntRange * config.huntRange) near.add(entity);
		}
		near.sort(Comparator.comparingDouble(e -> e.distanceToSqr(client.player)));
		Map<String, Boolean> names = new LinkedHashMap<>(); // name -> is a player entity
		for (Entity entity : near) names.putIfAbsent(Hunter.huntName(entity), entity instanceof Player);

		if (names.isEmpty()) hint("No mobs in range", left + 6, 146);
		int i = 0;
		for (Map.Entry<String, Boolean> entry : names.entrySet()) {
			if (i == 6) break; // two rows of three
			String name = entry.getKey();
			boolean isPlayer = entry.getValue();
			boolean picked = name.equals(config.mob);
			addRenderableWidget(new ThemedButton(
					third(i % 3), top + 143 + (i / 3) * 22, 98, 20, isPlayer ? name + " (npc)" : name, () -> {
						config.mob = name;
						if (isPlayer) config.playerTargets = true;
						rebuildWidgets();
					}).selected(picked));
			i++;
		}
	}

	private void fishingTab(Minecraft client) {
		Config config = AutoFarmer.config;
		Fisher fisher = AutoFarmer.fisher;
		fishingButton(client, left, 46, 304);
		if (catchOptions) {
			catchOptions(config);
			return;
		}
		card("Casting", 69, 69);
		number("Recast after (s)", config.fishTimeout, left + 6, 82, 3, 600, v -> config.fishTimeout = v);
		number("Cast delay (s)", config.castDelay, left + SECOND, 82, 0.2, 120, v -> config.castDelay = v);
		label("Catch text", left + 6, top + 110);
		EditBox text = box(left + 94, top + 104, 206, config.catchText);
		text.setResponder(value -> config.catchText = value);
		hint("Separate several texts with commas", left + 94, 127);
		boolean use = config.useWhen() != Config.When.OFF, down = config.downWhen() != Config.When.OFF;
		String after = !use && !down ? "nothing"
				: (use ? "slot " + config.useSlot + when(config.useWhen()) : "") + (use && down ? ", " : "")
				+ (down ? "look down + slot " + config.downSlot + when(config.downWhen()) : "");
		button("After a catch: " + after, left, top + 141, 304, () -> {
			catchOptions = true;
			rebuildWidgets();
		});
		card("Seen so far", 164, 36);
		label("Catches: " + fisher.catches + "   Mobs: " + fisher.mobs
				+ (fisher.lastMob.isEmpty() ? "" : " (" + shorten(fisher.lastMob, 14) + ")"), left + 6, top + 177);
		label("Last text: " + (fisher.lastText.isEmpty() ? "none yet" : shorten(fisher.lastText, 36)),
				left + 6, top + 188);
		button("Refresh", left + 206, top + FOOT, 98, this::rebuildWidgets);
	}

	private static String when(Config.When when) {
		return when == Config.When.MOB ? " (mob)" : "";
	}

	private void catchOptions(Config config) {
		card("After a catch", 69, 102);
		button("Use slot: " + config.useWhen().text, left + 4, top + 82, COLUMN, () -> {
			config.useWhen = config.useWhen().next();
			rebuildWidgets();
		});
		whole("Slot (1-9)", config.useSlot, left + SECOND, 82, 1, 9, v -> config.useSlot = v);
		button("Look down: " + config.downWhen().text, left + 4, top + 104, COLUMN, () -> {
			config.downWhen = config.downWhen().next();
			rebuildWidgets();
		});
		whole("Slot (1-9)", config.downSlot, left + SECOND, 104, 1, 9, v -> config.downSlot = v);
		number("Look time (s)", config.lookTime, left + 6, 126, 0.2, 10, v -> config.lookTime = v);
		whole("Every x catches", config.afterEvery, left + SECOND, 126, 1, 1000, v -> config.afterEvery = v);
		number("Switch delay (s)", config.switchDelay, left + 6, 148, 0.05, 5, v -> config.switchDelay = v);
		hint("If both run, the top one goes first. Mobs skip \"every x\".", left, 177);
		back(() -> catchOptions = false);
	}

	/** Leaves a page that was opened from a tab. */
	private void back(Runnable action) {
		button("< Back", left, top + FOOT, 98, () -> {
			action.run();
			rebuildWidgets();
		});
	}

	private EditBox whole(String name, int value, int x, int y, int min, int max, IntConsumer set) {
		label(name, x, top + y + 6);
		return wholeBox(value, x + boxAt(x), y, 56, min, max, set);
	}

	private EditBox wholeBox(int value, int x, int y, int w, int min, int max, IntConsumer set) {
		EditBox box = box(x, top + y, w, String.valueOf(value));
		box.setResponder(text -> {
			try {
				int parsed = Integer.parseInt(text.trim()), used = Math.clamp(parsed, min, max);
				box.setTextColor(parsed == used ? 0xFFFFFFFF : 0xFFFF6060); // red: not used like this
				set.accept(used);
			} catch (NumberFormatException e) {
				// half-typed number: keep the old value
			}
		});
		return box;
	}

	private void waypointTab(Minecraft client) {
		waypointButton(client, left, 46, 200);
		button(waypointOptions ? "Back to route" : "Options...", left + 204, top + 46, 100, () -> {
			waypointOptions = !waypointOptions;
			rebuildWidgets();
		});
		if (waypointOptions) {
			waypointOptions();
			return;
		}
		if (client.level == null || client.player == null) return;
		List<double[]> points = AutoFarmer.config.points(Farmer.worldKey(client));
		int pages = Math.max(1, (points.size() + ROWS - 1) / ROWS);
		page = Math.max(0, Math.min(page, pages - 1));

		button("Add here", left, top + 69, 100, () -> {
			points.add(new double[] {client.player.getX(), client.player.getY(), client.player.getZ()});
			page = (points.size() - 1) / ROWS;
			rebuildWidgets();
		});
		button("Routes, copy...", left + 102, top + 69, 100, () -> client.gui.setScreen(new RouteScreen(this)));
		button("Clear all", left + 204, top + 69, 100, () -> {
			points.clear();
			rebuildWidgets();
		});

		card("Route: " + shorten(AutoFarmer.config.route, 30), 92, 104);
		if (points.isEmpty()) hint("No waypoints yet. Stand somewhere and press Add here.", left + 6, 109);
		for (int i = page * ROWS; i < Math.min(points.size(), (page + 1) * ROWS); i++) {
			int n = i;
			int y = top + 105 + (i % ROWS) * 22;
			double[] p = points.get(i);
			label((i + 1) + ":  " + (int) Math.floor(p[0]) + " " + (int) Math.floor(p[1]) + " "
					+ (int) Math.floor(p[2]), left + 6, y + 6);
			button("Up", left + 158, y, 34, () -> move(points, n, n - 1));
			button("Down", left + 194, y, 40, () -> move(points, n, n + 1));
			button("Delete", left + 236, y, 64, () -> {
				points.remove(n);
				rebuildWidgets();
			});
		}

		button("<", left, top + FOOT, 24, () -> {
			page--;
			rebuildWidgets();
		});
		label((page + 1) + " / " + pages, left + 30, top + FOOT + 6);
		button(">", left + 74, top + FOOT, 24, () -> {
			page++;
			rebuildWidgets();
		});
	}

	private void waypointOptions() {
		Config config = AutoFarmer.config;
		card("On the way", 69, 58);
		toggle("Follow waypoints", config.patrol, left + 4, 82, v -> config.patrol = v);
		toggle("Attack mobs", config.attack, left + SECOND, 82, v -> config.attack = v);
		toggle("Chase mobs", config.chase, left + 4, 104, v -> config.chase = v);
		number("Chase range", config.chaseRange, left + SECOND, 104, 0, 32, v -> config.chaseRange = v);
		label("Attacks: " + shorten(config.mob.isBlank() ? "nothing" : config.mob, 40), left, top + 133);
		hint("Choose the mob in the Hunt tab, and what is shown in Look.", left, 146);
	}

	private void move(List<double[]> points, int from, int to) {
		if (to < 0 || to >= points.size()) return;
		Collections.swap(points, from, to);
		page = to / ROWS;
		rebuildWidgets();
	}

	private void label(String text, int x, int y) {
		labels.add(new Label(text, x, y, Theme.current().text()));
	}

	/** A line that explains something, less bright than a label. */
	private void hint(String text, int x, int y) {
		labels.add(new Label(text, x, top + y, Theme.current().muted()));
	}

	/** A group of settings over the whole width. Its first row goes 13 below y. */
	private void card(String title, int y, int h) {
		card(title, left, y, 304, h);
	}

	private void card(String title, int x, int y, int w, int h) {
		cards.add(new Card(title, x, top + y, w, h));
	}

	/** Where the first, second or third of three buttons in a card goes. */
	private int third(int i) {
		return left + 4 + i * 99;
	}

	/** Boxes end at the same place as the buttons above and below them, in both columns. */
	private int boxAt(int x) {
		return x < left + SECOND ? 88 : 90;
	}

	private static void tip(EditBox box, String text) {
		box.setTooltip(Tooltip.create(Component.literal(text)));
	}

	private ThemedButton button(String text, int x, int y, int w, Runnable action) {
		return addRenderableWidget(new ThemedButton(x, y, w, 20, text, action));
	}

	private void toggle(String name, boolean value, int x, int y, Consumer<Boolean> set) {
		toggle(name, value, x, y, COLUMN, set);
	}

	private void toggle(String name, boolean value, int x, int y, int w, Consumer<Boolean> set) {
		addRenderableWidget(new ThemedButton(x, top + y, w, 20, name, () -> {
			set.accept(!value);
			rebuildWidgets();
		}).toggle(value));
	}

	private EditBox box(int x, int y, int w, String value) {
		EditBox box = new ThemedBox(font, x, y, w, 20, "value");
		box.setMaxLength(64);
		box.setValue(value);
		return addRenderableWidget(box);
	}

	private EditBox number(String name, double value, int x, int y, double min, double max, DoubleConsumer set) {
		label(name, x, top + y + 6);
		EditBox box = box(x + boxAt(x), top + y, 56, String.valueOf(value));
		box.setResponder(text -> {
			try {
				double parsed = Double.parseDouble(text);
				if (parsed >= min && parsed <= max) set.accept(parsed);
			} catch (NumberFormatException e) {
				// half-typed number: keep the old value
			}
		});
		return box;
	}

	@Override
	public void removed() {
		cropHint = "";
		AutoFarmer.config.save();
	}
}
