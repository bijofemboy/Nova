package autofarmer;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Counts kills per mob and catches, until they are reset or the game closes. */
class Stats {
	private record Hit(LivingEntity mob, String name, int tick) {}

	static final Map<String, Integer> kills = new HashMap<>();
	static final Map<String, Integer> fished = new HashMap<>(); // mobs that came up while fishing
	static int catches;
	static int allKills; // these two are never reset, so commission mode can compare them
	static int allHits;
	private static int activeTicks;
	private static int tick;
	private static final Map<Integer, Hit> hits = new HashMap<>();

	static void hit(Entity entity) {
		allHits++;
		if (entity instanceof LivingEntity mob) hits.put(mob.getId(), new Hit(mob, Hunter.showName(mob), tick));
	}

	/** A mob counts as killed if it dies within three seconds of a hit. */
	static void tick(boolean running) {
		tick++;
		if (running) activeTicks++;
		for (Iterator<Hit> i = hits.values().iterator(); i.hasNext(); ) {
			Hit hit = i.next();
			if (!hit.mob.isAlive()) {
				kills.merge(hit.name, 1, Integer::sum);
				allKills++;
				i.remove();
			} else if (tick - hit.tick > 60) {
				i.remove();
			}
		}
	}

	static void reset() {
		kills.clear();
		fished.clear();
		hits.clear();
		catches = 0;
		AutoFarmer.crops.reset();
		AutoFarmer.bats.reset();
		activeTicks = 0;
	}

	static int total(Map<String, Integer> counts) {
		return counts.values().stream().mapToInt(Integer::intValue).sum();
	}

	/** Kills per hour while a mode was running. */
	static long perHour() {
		return activeTicks < 200 ? 0 : total(kills) * 72000L / activeTicks;
	}

	static String time() {
		int seconds = activeTicks / 20;
		String text = seconds / 60 % 60 + "m " + seconds % 60 + "s";
		return seconds >= 3600 ? seconds / 3600 + "h " + text : text;
	}

	/** Lines like "Zombie-x50", most first. */
	static List<String> lines(Map<String, Integer> counts) {
		List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
		sorted.sort((a, b) -> a.getValue().equals(b.getValue()) ? a.getKey().compareTo(b.getKey())
				: b.getValue() - a.getValue());
		List<String> lines = new ArrayList<>();
		for (Map.Entry<String, Integer> entry : sorted) lines.add(entry.getKey() + "-x" + entry.getValue());
		return lines;
	}
}
