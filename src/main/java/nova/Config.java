package nova;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Everything the menu can change, saved to config/nova.json. */
public class Config {
	public String mob = "zombie";
	public boolean attack = true;
	public boolean patrol = true;
	public boolean chase = true;
	public boolean sprint = true;
	public boolean leaps = true;
	public boolean sprintJump = true;
	public boolean showRoute = true;
	public boolean showHud = true;
	public int hudCorner = 0;
	public boolean showInventory = true;
	public int inventoryPlace = 1; // middle left
	public String theme = "Emerald";
	public boolean fallDamage = false;
	public boolean healthStop = true;
	public boolean playerTargets = false;
	public boolean showWaypoints = true;
	public boolean markers = true;
	public String route = "default";
	public double reach = 3.0;
	public double chaseRange = 8.0;
	public double attackDelay = 0.65;
	public double minHealth = 8.0;
	public double huntRange = 48.0;
	public boolean humanLike = true;
	public boolean testLog = false;
	public double fishTimeout = 30.0;
	public double castDelay = 1.0;
	// after a catch
	public boolean useAfter = false; // only read from older settings, see When
	public When useWhen;
	public int useSlot = 2;
	public boolean downAfter = false;
	public When downWhen;
	public int downSlot = 3;
	public double lookTime = 1.5;
	public double switchDelay = 0.15;
	public int afterEvery = 1;
	public String catchText = "reel in, !!!";
	// commission mode
	public int toolSlot = 1;
	public int weaponSlot = 2;
	public int walkerSlot = 0; // 0: the pickaxe, the only thing that hurts Glacite Walkers
	public int hoarderSlot = 0; // 0: the weapon
	public boolean doMithril = true;
	public boolean doTitanium = true;
	public boolean doMobs = true;
	public boolean usePigeon = true;
	public boolean useAspect = true;
	public boolean forgeWarp = true;
	public boolean useAbility = true;
	public boolean fuelStop = true;
	public boolean stopWhenFull = true;
	public boolean sneakMining = true; // hold shift while mining
	public boolean randomizedRotations = true; // sometimes shift to a second point on a block before breaking it
	// farming mode
	public boolean cropView = false; // a view was saved
	public double cropYaw, cropPitch;
	public CropKeys cropKeys = CropKeys.AD;
	public int cropGap = 0; // blocks from row to row, 0: finds out
	public int cropSlot = 0; // of the hoe, 0: whatever is in the hand
	public Map<String, List<double[]>> cropEnds = new HashMap<>();
	// bat firework mode
	public int batHubs = 5; // stops after this many, 0: never
	public boolean batFast = true; // goes on as soon as it can, instead of waiting for batSwap
	public String batSkip = ""; // hubs not to go to, like "3, 7, 20-24"
	public double batSwap = 5; // seconds from one hub to the next, at least
	public boolean bagPing = true; // when the Trick or Treat Bag is full
	public double batPrice = 100, candyPrice = 11; // in thousands of coins
	// mining turns: see the top of Humanizer for what they mean and for the values they start with
	public int turnTime, turnExtra, smallTurnPercent, largeTurnPercent, curvePercent, secondAimPercent;
	public int lookDownFrom, lookDownTo;
	public Map<String, List<double[]>> waypoints = new HashMap<>();

	/** The keys to walk along the rows with. */
	public enum CropKeys {
		AD("swap A/D"), W_AD("hold W, swap A/D"), WS("swap W/S");

		final String text;

		CropKeys(String text) {
			this.text = text;
		}

		CropKeys next() {
			return values()[(ordinal() + 1) % values().length];
		}
	}

	CropKeys cropKeys() {
		return cropKeys == null ? CropKeys.AD : cropKeys;
	}

	/** When fishing uses a hotbar slot. */
	public enum When {
		OFF("OFF"), CATCH("EVERY CATCH"), MOB("MOB ONLY");

		final String text;

		When(String text) {
			this.text = text;
		}

		When next() {
			return values()[(ordinal() + 1) % values().length];
		}
	}

	public Config() {
		resetTurns();
	}

	/** Puts the settings of the mining turns back to the values at the top of Humanizer. */
	void resetTurns() {
		randomizedRotations = true;
		turnTime = (int) Math.round(Humanizer.TURN_BASE_MS);
		turnExtra = (int) Math.round(Humanizer.TURN_EXTRA_MS);
		smallTurnPercent = (int) Math.round(Humanizer.SMALL_TURN_SCALE * 100);
		largeTurnPercent = (int) Math.round(Humanizer.LARGE_TURN_SCALE * 100);
		curvePercent = (int) Math.round(Humanizer.CURVE_MAX * 100);
		secondAimPercent = (int) Math.round(Humanizer.SECOND_AIM_CHANCE * 100);
		lookDownFrom = (int) Math.round(Humanizer.WALK_DOWN_MIN);
		lookDownTo = (int) Math.round(Humanizer.WALK_DOWN_MAX);
	}

	Humanizer.Settings turns() {
		return new Humanizer.Settings(turnTime, turnExtra, smallTurnPercent / 100.0, largeTurnPercent / 100.0,
				curvePercent / 100.0, lookDownFrom, lookDownTo);
	}

	When useWhen() {
		return useWhen != null ? useWhen : useAfter ? When.CATCH : When.OFF;
	}

	When downWhen() {
		return downWhen != null ? downWhen : downAfter ? When.CATCH : When.OFF;
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** The file in the config folder, first copied from the one of before the mod was called Nova. */
	private static Path renamed(String name, String before) {
		Path file = FabricLoader.getInstance().getConfigDir().resolve(name);
		Path old = file.resolveSibling(before);
		if (!Files.exists(file) && Files.exists(old)) {
			try {
				Files.copy(old, file);
			} catch (IOException e) {
				System.err.println("Nova could not copy " + before + ": " + e);
			}
		}
		return file;
	}

	private static Path file() {
		return renamed("nova.json", "autofarmer.json");
	}

	static Config load() {
		if (!Files.exists(file())) return new Config();
		try {
			Config config = GSON.fromJson(Files.readString(file()), Config.class);
			if (config != null) return config;
		} catch (IOException | RuntimeException e) {
			System.err.println("Nova could not read its settings: " + e);
		}
		try { // keep the damaged file, because saving would overwrite your waypoints
			Files.copy(file(), file().resolveSibling("nova-damaged.json"), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			System.err.println("Nova could not back up its settings: " + e);
		}
		return new Config();
	}

	void save() {
		try {
			Files.writeString(file(), GSON.toJson(this));
		} catch (IOException e) {
			System.err.println("Nova could not save its settings: " + e);
		}
	}

	/** Where the farm ends in this world, and it has to warp back. */
	List<double[]> cropEnds(String world) {
		if (cropEnds == null) cropEnds = new HashMap<>();
		return cropEnds.computeIfAbsent(world, k -> new ArrayList<>());
	}

	List<double[]> points(String world) {
		return waypoints.computeIfAbsent(key(world), k -> new ArrayList<>());
	}

	private String key(String world) {
		return route.equals("default") ? world : world + "#" + route;
	}

	private static Path mapFile() {
		return renamed("nova-mines.json", "autofarmer-mines.json");
	}

	/** The map of the mines that comes with the mod, plus the paths that were learned so far. */
	static Network loadMap() {
		Network map = new Network();
		try (InputStream in = Config.class.getResourceAsStream("/assets/nova/mines.json")) {
			if (in != null) map.merge(GSON.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), Network.class));
		} catch (IOException | RuntimeException e) {
			System.err.println("Nova could not read its own map of the mines: " + e);
		}
		try {
			if (Files.exists(mapFile())) map.merge(GSON.fromJson(Files.readString(mapFile()), Network.class));
		} catch (IOException | RuntimeException e) {
			System.err.println("Nova could not read the paths it learned: " + e);
		}
		map.changed = false;
		return map;
	}

	static void saveMap(Network map) {
		try {
			Files.writeString(mapFile(), GSON.toJson(map));
			map.changed = false;
		} catch (IOException e) {
			System.err.println("Nova could not save its map of the mines: " + e);
		}
	}

	/** The hotbar slot (1 to 9) of the item to hit this mob with in commission mode. */
	int slotFor(String mob) {
		if (mob.contains("walker")) return walkerSlot > 0 ? walkerSlot : toolSlot;
		if (mob.startsWith("treasu")) return hoarderSlot > 0 ? hoarderSlot : weaponSlot;
		return weaponSlot;
	}

	/** The route saved under this name in this world, or an empty list. Capital letters don't matter. */
	List<double[]> saved(String world, String name) {
		String key = world + "#" + name;
		for (Map.Entry<String, List<double[]>> entry : waypoints.entrySet()) {
			if (entry.getKey().equalsIgnoreCase(key)) return entry.getValue();
		}
		return List.of();
	}

	/** Names of the saved routes in this world. */
	List<String> routes(String world) {
		TreeSet<String> names = new TreeSet<>();
		names.add("default");
		for (String key : waypoints.keySet()) {
			if (key.startsWith(world + "#") && !waypoints.get(key).isEmpty()) {
				names.add(key.substring(world.length() + 1));
			}
		}
		return new ArrayList<>(names);
	}
}
