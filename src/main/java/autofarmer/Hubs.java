package autofarmer;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Remembers in which hubs a firework was used, and picks the next one. No Minecraft code, so it can be tested alone. */
class Hubs {
	static final int COOLDOWN = 30 * 20; // ticks until the same hub works again
	static final int SPARE = 40; // for lag

	private static final Pattern NAME = Pattern.compile("^SkyBlock Hub #(\\d+)$");
	private static final Pattern PLAYERS = Pattern.compile("Players: (\\d+)/(\\d+)");
	private static final Pattern SERVER = Pattern.compile("Server: (\\S+)");

	/** One hub in the menu. id: its server, because the number may go to another server later. */
	record Hub(int slot, int number, String id, boolean here, boolean full) {
		/** Null if this item is not a hub. */
		static Hub read(int slot, String name, String text) {
			Matcher title = NAME.matcher(name.strip());
			if (!title.find()) return null;
			Matcher players = PLAYERS.matcher(text), server = SERVER.matcher(text);
			boolean full = players.find() && Integer.parseInt(players.group(1)) >= Integer.parseInt(players.group(2));
			return new Hub(slot, Integer.parseInt(title.group(1)), server.find() ? server.group(1) : name.strip(),
					text.contains("Already connected"), full);
		}
	}

	private final Map<String, Integer> readyAt = new HashMap<>();

	/** A firework can't be used in this hub before that tick. */
	void rest(String id, int until) {
		readyAt.merge(id, until, Math::max);
	}

	int readyAt(String id) {
		return readyAt.getOrDefault(id, 0);
	}

	/** Reads a list like "3, 7, 20-24". Null if there is something else in it. */
	static Set<Integer> numbers(String text) {
		Set<Integer> numbers = new HashSet<>();
		for (String part : text.replaceAll("\\s*-\\s*", "-").split("[,;\\s]+")) {
			if (part.isEmpty()) continue;
			if (!part.matches("#?\\d{1,3}(-#?\\d{1,3})?")) return null;
			String[] ends = part.replace("#", "").split("-");
			int first = Integer.parseInt(ends[0]), last = Integer.parseInt(ends[ends.length - 1]);
			for (int i = Math.min(first, last); i <= Math.max(first, last); i++) numbers.add(i);
		}
		return numbers;
	}

	/** The next hub by number after this one that works by then, or else the one that works first. Null if there is none. */
	Hub next(List<Hub> hubs, Set<Integer> skip, int after, int then) {
		Hub best = null;
		for (Hub hub : hubs) {
			if (hub.here || hub.full || skip.contains(hub.number)) continue;
			if (best == null || better(hub, best, after, then)) best = hub;
		}
		return best;
	}

	private boolean better(Hub a, Hub b, int after, int then) {
		int waitA = Math.max(0, readyAt(a.id) - then), waitB = Math.max(0, readyAt(b.id) - then);
		if (waitA != waitB) return waitA < waitB;
		return steps(a.number, after) < steps(b.number, after);
	}

	/** How far on in the circle of hubs. */
	private static int steps(int number, int after) {
		return number > after ? number - after : number - after + 1000;
	}
}
