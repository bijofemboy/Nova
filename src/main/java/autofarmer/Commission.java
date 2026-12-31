package autofarmer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One commission from the tab list, and everything known about the Dwarven Mines ones: what they ask for,
 * where to do them, and which is worth doing first. Contains no Minecraft code, so it can be tested on its own.
 */
record Commission(String name, double progress, boolean done) {
	enum Kind { MITHRIL, TITANIUM, SLAY, PUNCH, EVENT }

	record Pos(double x, double y, double z) {
		double distance(Pos o) {
			return Math.sqrt((x - o.x) * (x - o.x) + (y - o.y) * (y - o.y) + (z - o.z) * (z - o.z));
		}
	}

	/**
	 * What a type of commission asks for. each: rough seconds per block, kill or hit, only used to compare them.
	 * mobs: names to try, most likely first. stall: seconds without progress that mean something is wrong.
	 */
	record Job(Kind kind, int amount, double each, List<String> areas, List<String> mobs, int stall) {
		boolean mining() {
			return kind == Kind.MITHRIL || kind == Kind.TITANIUM;
		}
	}

	/** Doing this commission in this area. */
	record Plan(Commission commission, String area, double score) {
		String key() {
			return commission.name + " in " + area;
		}
	}

	// Where to go in each area, tried in this order. A route saved under the area's name replaces them.
	static final Map<String, List<Pos>> AREAS = new LinkedHashMap<>();
	static final Map<String, Pos> TURN_IN = new LinkedHashMap<>();
	static final Pos FORGE = new Pos(0.5, 149, -68.5); // where /warp forge goes
	static final String KING = "the King";
	static final List<String> MITHRIL_BLOCKS = List.of("minecraft:prismarine", "minecraft:prismarine_bricks",
			"minecraft:dark_prismarine", "minecraft:light_blue_wool", "minecraft:gray_wool", "minecraft:cyan_terracotta");
	private static final List<String> SOFT = List.of("minecraft:gray_wool", "minecraft:cyan_terracotta");
	static final String TITANIUM_BLOCK = "minecraft:polished_diorite";
	private static final Map<String, Job> JOBS = new HashMap<>();
	private static final double SPEED = 5; // blocks per second

	static {
		// checked places to stand: from the Pickobulus guide on the Hypixel forums and the MightyMiner mod
		AREAS.put("Lava Springs", List.of(new Pos(53.5, 198, -23.5), new Pos(39.5, 204, -17.5)));
		AREAS.put("Cliffside Veins", List.of(new Pos(93.5, 145, 51.5), new Pos(72.5, 145, 20.5)));
		AREAS.put("Rampart's Quarry", List.of(new Pos(-40.5, 139, -12.5), new Pos(-57.5, 147, -17.5), new Pos(-84.5, 148, -12.5)));
		AREAS.put("Upper Mines", List.of(new Pos(-110.5, 167, -73.5), new Pos(-144.5, 207, -29.5)));
		AREAS.put("Royal Mines", List.of(new Pos(115.5, 154, 83.5), new Pos(173.5, 153, 19.5)));
		List<String> mines = List.copyOf(AREAS.keySet());
		AREAS.put("Goblin Burrows", List.of(new Pos(-55.5, 135, 153.5), new Pos(-135, 146, 142)));
		AREAS.put("Great Ice Wall", List.of(new Pos(0.5, 128, 143.5)));
		AREAS.put("Treasure Hunter Camp", List.of(new Pos(-114.5, 205, -52.5)));

		TURN_IN.put("Emissary Lilith", new Pos(58, 198, -8));
		TURN_IN.put("Emissary Ceanna", new Pos(42, 134, 22));
		TURN_IN.put("Emissary Carlton", new Pos(-72, 153, -10));
		TURN_IN.put("Emissary Fraiser", new Pos(-132, 174, -50));
		TURN_IN.put("Emissary Wilson", new Pos(171, 150, 31));
		TURN_IN.put("Emissary Eliza", new Pos(-37, 200, -131));
		TURN_IN.put("Emissary Braum", new Pos(89, 198, -92));
		TURN_IN.put(KING, new Pos(129.5, 196, 196.5));

		// some mobs may still have an older or misspelled name on the server
		List<String> walkers = List.of("glacite walker", "ice walker");
		List<String> hoarders = List.of("treasure hoarder", "treasuer hunter");
		JOBS.put("Mithril Miner", new Job(Kind.MITHRIL, 350, 1.5, mines, List.of(), 120));
		JOBS.put("Titanium Miner", new Job(Kind.TITANIUM, 15, 30, mines, List.of(), 480));
		for (String area : mines) {
			JOBS.put(area + " Mithril", new Job(Kind.MITHRIL, 250, 1.5, List.of(area), List.of(), 120));
			JOBS.put(area + " Titanium", new Job(Kind.TITANIUM, 10, 30, List.of(area), List.of(), 480));
		}
		JOBS.put("Goblin Slayer", new Job(Kind.SLAY, 100, 4, List.of("Goblin Burrows"), List.of("goblin"), 120));
		JOBS.put("Glacite Walker Slayer", new Job(Kind.SLAY, 50, 5, List.of("Great Ice Wall"), walkers, 120));
		JOBS.put("Mines Slayer", new Job(Kind.SLAY, 50, 4, List.of("Goblin Burrows", "Great Ice Wall"),
				List.of("goblin", "glacite walker", "ice walker"), 120));
		JOBS.put("Treasure Hoarder Puncher", new Job(Kind.PUNCH, 10, 5, List.of("Treasure Hunter Camp"), hoarders, 180));
		// Sentries stand around fallen stars, which land somewhere else each time: no place to walk to.
		JOBS.put("Star Sentry Puncher", new Job(Kind.PUNCH, 10, 5, List.of(), List.of("star sentry"), 180));
		// These only move during a mining event, so they are not started, only handed in once done.
		for (String event : List.of("Goblin Raid", "Goblin Raid Slayer", "Elusive Goblin Slayer", "Raffle",
				"Lucky Raffle", "2x Mithril Powder Collector", "First Event")) {
			JOBS.put(event, new Job(Kind.EVENT, 1, 0, List.of(), List.of(), 0));
		}
	}

	/** How long a mithril block takes to mine compared to the softest kind. */
	static double hardness(String block) {
		return SOFT.contains(block) ? 1 : block.equals("minecraft:light_blue_wool") ? 3
				: block.equals(TITANIUM_BLOCK) ? 4 : 1.6;
	}

	/** What it asks for, or null if this mod doesn't know it. */
	Job job() {
		return JOBS.get(name);
	}

	/** True if this is the name of a commission this mod knows, also of ones it can't do. */
	static boolean known(String name) {
		return JOBS.containsKey(name);
	}

	/** A rough guess of how long the rest of it takes. */
	double secondsLeft() {
		return job().amount * (1 - progress) * job().each;
	}

	// ---- reading the tab list ----

	private static final Pattern LINE = Pattern.compile("(.+): (DONE|\\d+(?:[.,]\\d+)?%)");

	/**
	 * Reads the "Commissions:" part, which ends at the first line that isn't indented. Returns null if it
	 * isn't there at all: still loading, or turned off in /widgets.
	 */
	static List<Commission> parse(List<String> lines) {
		List<Commission> found = null;
		for (String raw : lines) {
			String line = raw.replaceAll("§.", "").replace('’', '\'');
			if (found == null) {
				if (line.strip().startsWith("Commissions")) found = new ArrayList<>();
				continue;
			}
			if (!line.startsWith(" ")) break;
			Matcher match = LINE.matcher(line.strip());
			if (!match.matches()) continue;
			String value = match.group(2);
			boolean done = value.equals("DONE");
			double part = done ? 1 : Double.parseDouble(value.replace("%", "").replace(',', '.')) / 100;
			found.add(new Commission(match.group(1), Math.min(1, part), done));
		}
		return found;
	}

	// ---- choosing ----

	/**
	 * Every sensible commission and area, best first: the most commissions finished per second, walking
	 * included. Others that move along on the way count too, so Mithril Miner is done in Lava Springs if Lava
	 * Springs Mithril is active. Each earlier failure halves the score.
	 */
	static List<Plan> rank(List<Commission> all, Collection<Kind> allowed, ToDoubleFunction<Pos> distance,
			Map<String, Integer> strikes) {
		List<Plan> plans = new ArrayList<>();
		for (Commission c : all) {
			Job job = c.job();
			if (c.done || job == null || job.kind == Kind.EVENT || !allowed.contains(job.kind)) continue;
			for (String area : job.areas) {
				double walk = Double.MAX_VALUE;
				for (Pos spot : AREAS.get(area)) walk = Math.min(walk, distance.applyAsDouble(spot) / SPEED);
				double work = c.secondsLeft();
				double finished = 1;
				for (Commission other : all) {
					if (!other.equals(c) && helps(job, area, other)) {
						finished += Math.min(1, work / Math.max(1, other.secondsLeft()));
					}
				}
				String key = new Plan(c, area, 0).key();
				double score = finished / (walk + work + 1) * Math.pow(0.5, strikes.getOrDefault(key, 0));
				plans.add(new Plan(c, area, score));
			}
		}
		plans.sort((a, b) -> Double.compare(b.score, a.score));
		return plans;
	}

	/** True if doing this job in this area also moves the other commission forward. */
	private static boolean helps(Job job, String area, Commission other) {
		Job o = other.job();
		if (o == null || other.done || !o.areas.contains(area)) return false;
		if (job.mining()) return o.mining(); // titanium turns up while mining mithril
		return o.kind == job.kind && o.mobs.stream().anyMatch(job.mobs::contains);
	}
}
