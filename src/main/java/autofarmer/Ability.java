package autofarmer;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps track of the pickaxe ability by reading the chat: Hypixel says when it was used, when it is ready again, and
 * how long it still takes. Contains no Minecraft code, so it can be tested on its own.
 */
class Ability {
	private static final Pattern USED = Pattern.compile("^You used your (.+) Pickaxe Ability!");
	private static final Pattern READY = Pattern.compile("^(.+) is now available!");
	private static final Pattern COOLDOWN = Pattern.compile("^Your Pickaxe ability is on cooldown for (\\d+)s");
	private static final int SECOND = 20;
	private static final int ANSWER = 3 * SECOND; // the server says something within this time, or it didn't work
	private static final int LONGEST = 200 * SECOND; // if the message that it is ready was missed
	private static final int RETRY = 30 * SECOND; // after no answer
	private static final int NO_ABILITY = 10 * 60 * SECOND; // after no answer three times

	private int tick;
	private int readyAt;
	private int askedAt = -1;
	private int silent; // times without an answer, in a row
	private String name = ""; // only known after it was used

	void tick() {
		tick++;
		if (askedAt < 0 || tick - askedAt <= ANSWER) return;
		askedAt = -1;
		readyAt = tick + (++silent >= 3 ? NO_ABILITY : RETRY);
	}

	/** A line of chat, without colors. */
	void seen(String text) {
		String line = text.strip();
		Matcher match = USED.matcher(line);
		if (match.find()) {
			name = match.group(1);
			answered(LONGEST);
			return;
		}
		match = COOLDOWN.matcher(line);
		if (match.find()) {
			answered(Integer.parseInt(match.group(1)) * SECOND + SECOND / 2);
			return;
		}
		match = READY.matcher(line);
		if (match.find() && match.group(1).equals(name)) readyAt = tick; // other items have abilities too
	}

	private void answered(int wait) {
		askedAt = -1;
		silent = 0;
		readyAt = tick + wait;
	}

	boolean ready() {
		return askedAt < 0 && tick >= readyAt;
	}

	/** The mode was started again: maybe the pickaxe or the ability was changed, so try it even if it didn't work before. */
	void start() {
		if (silent == 0) return; // a real cooldown goes on
		silent = 0;
		askedAt = -1;
		readyAt = tick;
	}

	/** Not possible right here. */
	void later() {
		readyAt = tick + 5 * SECOND;
	}

	/** Call when it was clicked. */
	void asked() {
		askedAt = tick;
	}
}
