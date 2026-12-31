package autofarmer;

/**
 * Decides what farming mode does each tick. It walks along a ROW, and at its end it either goes sideways to the next one
 * (SHIFT, then ALIGN to stop in front of it) or has dropped to a lower one (FALL). At a saved end spot it warps back.
 * Contains no Minecraft code, so it can be tested on its own: everything in the game goes through World.
 */
class CropTask {
	enum State { STOPPED, ROW, SHIFT, ALIGN, FALL, WARP }

	// directions, seen from where the player looks. The opposite one is always d ^ 1
	static final int LEFT = 0, RIGHT = 1, FRONT = 2, BACK = 3, NONE = -1;

	/** What the task needs from the game. */
	interface World {
		double x();
		double y();
		double z();
		boolean ground();
		double dirX(int dir); // a step of one block in this direction
		double dirZ(int dir);
		boolean open(int dir, boolean alongX); // true if nothing solid stops the part of that step along this axis
		double run(int dir, boolean alongX, double most); // how many blocks it stays open, up to this many
		int axis(); // 0: the rows go along x, 1: along z, NONE: can't tell from the view
		boolean fast(); // so quick that it would run past the next row
		double endDistance(); // to the closest saved end spot on this level, or a large number
		int broken(); // crops broken since the mode started
		void hold(int dir, boolean attack, boolean slow); // the keys to hold this tick
		void warp();
		void stopped(String why); // with a sound
	}

	private static final int SECOND = 20;
	private static final int NO_CROPS = 10 * SECOND;
	private static final int WARP_WAIT = 6 * SECOND; // for the server to do it
	private static final int WARP_TRIES = 3;
	private static final double AT_END = 1.6; // blocks from an end spot, where the row stops
	private static final double PASS_END = 0.7; // or while walking past it
	private static final double DROP = 0.6; // lower than this is another level
	private static final double DEEPEST = 40; // falling further than this is not part of a farm
	private static final double WIDEST = 12; // blocks to the next row, if nothing shows where it is
	private static final double ENOUGH = 4; // blocks: the path between two rows is not as wide as this
	private static final double LONGEST = 200; // blocks to look along a row
	private static final int WINDOW = 4; // ticks to look back, to tell if it still moves
	private static final int WIGGLES = 3;

	private static final int LOW = 0, HIGH = 1; // sides of a path: towards the lower or the higher coordinates

	private final World world;
	private final boolean[] tried = new boolean[4]; // ways to the next row that didn't lead anywhere, at this end
	private final double[] pastX = new double[WINDOW], pastZ = new double[WINDOW];
	State state = State.STOPPED;
	int warps;
	private int now;
	private int entered;
	private int row; // direction of the row
	private int lastRow;
	private int shift = NONE; // the way to the next row that worked last time
	private int going; // the way it is trying now
	private boolean sides; // rows go left and right; otherwise forward and back
	private boolean alongX; // the axis of the rows
	private double gap; // blocks from row to row, or 0 to find out
	private double length = ENOUGH; // of the last row, as far as it was walked
	private final double[] side = new double[2]; // how far this path goes to the lower and higher coordinates across it, or MAX_VALUE
	private double line; // where this row is, across the rows
	private double rowY; // height of this row
	private double startX, startY, startZ; // where this state began
	private boolean closed; // the next row was out of reach since the shift began
	private double target; // where the next row is, across the rows
	private boolean careful; // sneak while shifting
	private int caught; // ticks without moving, although nothing is in the way
	private int wiggles; // times it stepped back because of that
	private int retries; // of the end of this row
	private int misses; // times it didn't get into this row
	private int landed;
	private int idle; // ticks without breaking anything
	private int broken;
	private int asked; // warps asked for in a row
	private int warpAt; // when the last one was, or -1
	private int arrivedAt;

	CropTask(World world) {
		this.world = world;
	}

	boolean running() {
		return state != State.STOPPED;
	}

	/** sides: rows go left and right. gap: blocks between two rows, 0 if it has to find out. */
	void start(boolean sides, double gap) {
		this.sides = sides;
		this.gap = gap;
		now = 0;
		warps = 0;
		shift = NONE;
		broken = world.broken();
		idle = 0;
		begin();
	}

	void stop() {
		state = State.STOPPED;
		world.hold(NONE, false, false);
	}

	/** After a menu was open: everything timed starts again. */
	void resume() {
		idle = 0;
		wiggles = 0;
		if (state == State.STOPPED) return;
		entered = now;
		if (state == State.WARP && warpAt >= 0) warpAt = now;
	}

	private void fail(String why) {
		stop();
		world.stopped(why);
	}

	/** One line about what it is doing. */
	String status() {
		return switch (state) {
			case STOPPED -> "Stopped";
			case ROW -> "Farming a row";
			case SHIFT, ALIGN -> "Going to the next row";
			case FALL -> "Dropping to the next row";
			case WARP -> "Warping back";
		};
	}

	void tick() {
		if (state == State.STOPPED) return;
		now++;
		if (world.broken() != broken) {
			broken = world.broken();
			idle = 0;
		} else if (state != State.WARP && ++idle > NO_CROPS) {
			fail("no crops broken for 10 seconds. Are they fully grown? If yes, check the view, Keys and end spot in the Farming tab");
			return;
		}
		if (state != State.WARP && world.y() < rowY - DEEPEST) {
			fail("fell off the farm");
			return;
		}
		switch (state) {
			case ROW -> row();
			case SHIFT -> shift();
			case ALIGN -> align();
			case FALL -> fall();
			case WARP -> warp();
			default -> { }
		}
		pastX[now % WINDOW] = world.x();
		pastZ[now % WINDOW] = world.z();
	}

	// ---- helpers ----

	private void enter(State next) {
		state = next;
		entered = now;
		startX = world.x();
		startZ = world.z();
	}

	private int age() {
		return now - entered;
	}

	private int first() {
		return sides ? LEFT : FRONT;
	}

	/** How far it has moved along the rows (or across them) in the last few ticks. */
	private double moved(boolean along) {
		int then = (now + WINDOW - Math.min(WINDOW - 1, 3)) % WINDOW;
		return Math.abs(along == alongX ? world.x() - pastX[then] : world.z() - pastZ[then]);
	}

	/** Blocks across the rows since this state began, towards the way it goes. */
	private double across() {
		double part = alongX ? world.dirZ(going) : world.dirX(going);
		return (acrossNow() - line) * Math.signum(part);
	}

	/** True if a row can be walked in this direction. */
	private boolean rowOpen(int dir) {
		return world.open(dir, alongX);
	}

	/** The same for a real row, not only some room in the path that leads from one row to the next. */
	private boolean rowAhead(int dir) {
		return rowOpen(dir) && world.run(dir, alongX, ENOUGH) >= Math.min(ENOUGH, length - 1);
	}

	private double run(int dir, boolean x) {
		return world.run(dir, x, LONGEST);
	}

	private boolean shiftOpen(int dir) {
		double part = alongX ? world.dirZ(dir) : world.dirX(dir);
		return Math.abs(part) > 0.3 && world.run(dir, !alongX, 2) >= 0.5; // less is only the room there is in the row itself
	}

	/** Remembers how wide the path is. Next to an open field that can't be seen. */
	private void measure(int way) {
		double most = gap > 0 ? Math.min(3, gap - 1) : 3, room = world.run(way, !alongX, most);
		int at = higher(way) ? HIGH : LOW;
		if (room < most) side[at] = Math.min(side[at], reach(way, room));
	}

	private double reach(int way, double room) {
		return room + (higher(way) ? acrossNow() : -acrossNow());
	}

	/** True if there is a way out of the path here, not only the room that a wide path has. */
	private boolean leads(int way) {
		double known = side[higher(way) ? HIGH : LOW];
		return shiftOpen(way) && (known == Double.MAX_VALUE || reach(way, world.run(way, !alongX, 5)) - known > 0.6);
	}

	private double acrossNow() {
		return alongX ? world.z() : world.x();
	}

	/** True if the key for the row also pulls to one side. */
	private boolean diagonal() {
		return Math.abs(alongX ? world.dirZ(row) : world.dirX(row)) > 0.3;
	}

	/** The way that goes to the higher coordinates across the rows, or the lower ones. */
	private boolean higher(int way) {
		return (alongX ? world.dirZ(way) : world.dirX(way)) > 0;
	}

	// ---- starting ----

	/** At the start of the farm: takes the way that goes on, or the longest one if both do. */
	private void begin() {
		int a = first(), b = a ^ 1;
		alongX = Math.abs(world.dirX(a)) >= Math.abs(world.dirZ(a));
		// looking diagonally, one key slides along whichever wall there is: the rows go where there is more room
		if (world.axis() != NONE) alongX = world.axis() == 0;
		else if (Math.abs(Math.abs(world.dirX(a)) - Math.abs(world.dirZ(a))) < 0.5) {
			alongX = Math.max(run(a, true), run(b, true)) >= Math.max(run(a, false), run(b, false));
		}
		rowY = world.y();
		line = gap > 0 ? Math.floor(acrossNow()) + 0.5 : acrossNow(); // the middle, if you didn't start there
		row = a;
		shift = NONE;
		side[LOW] = side[HIGH] = Double.MAX_VALUE;
		clearTried();
		for (int i = 0; i < WINDOW; i++) {
			pastX[i] = world.x();
			pastZ[i] = world.z();
		}
		double left = run(a, alongX), right = run(b, alongX);
		if (left < 0.5 && right < 0.5) {
			lastRow = b;
			if (!nextRow()) fail("no way to go from here. Stand at the start of a row");
			return;
		}
		double middle = line;
		startRow(left >= right ? a : b);
		line = middle;
	}

	private void startRow(int dir) {
		row = dir;
		lastRow = dir;
		side[LOW] = side[HIGH] = Double.MAX_VALUE;
		wiggles = caught = 0;
		rowY = world.y();
		line = acrossNow();
		enter(State.ROW);
		world.hold(row, true, false);
	}

	private void clearTried() {
		for (int i = 0; i < 4; i++) tried[i] = false;
	}

	// ---- walking a row ----

	private void row() {
		if (world.ground() ? world.y() < rowY - DROP : world.y() < rowY - 1) {
			drop();
			return;
		}
		if (world.ground()) rowY = Math.max(world.y(), rowY - 0.1); // farmland, paths and soul sand differ a little
		double done = alongX ? Math.abs(world.x() - startX) : Math.abs(world.z() - startZ);
		if (done > 1.2) {
			clearTried();
			retries = 0;
		}
		if (done > ENOUGH) misses = 0;
		length = Math.max(done, 1.5);
		if (done > 2 && world.endDistance() < PASS_END) {
			goBack();
			return;
		}
		if (wiggles > 0 && age() < 0) { // a step back to get loose
			world.hold(row ^ 1, true, false);
			return;
		}
		world.hold(steer(done < ENOUGH && diagonal()), true, false);
		if (age() < 6 || !world.ground()) return;
		if (moved(alongX) > 0.06) {
			caught = 0;
			if (age() > SECOND) wiggles = 0; // loose again: each one gets its own tries
			int a = sides ? FRONT : RIGHT;
			boolean held = diagonal() && !shiftOpen(higher(a) == (alongX ? world.dirZ(row) : world.dirX(row)) > 0 ? a : a ^ 1); // by a wall
			if (held || !shiftOpen(a) && !shiftOpen(a ^ 1)) line = acrossNow();
			measure(a);
			measure(a ^ 1);
			return;
		}
		if (!rowOpen(row)) endOfRow();
		else if (++caught > SECOND) { // nothing in the way, and still not moving: lag, or caught on something
			caught = 0;
			if (++wiggles > WIGGLES) endOfRow();
			else entered = now + 5;
		}
	}

	/**
	 * Looking diagonally, the key for the row also pulls to one side. At the start of a row, where the path between the
	 * rows is, nothing holds against that: then the other key that goes the same way along the row brings it back.
	 */
	private int steer(boolean start) {
		double off = acrossNow() - line, pull = alongX ? world.dirZ(row) : world.dirX(row);
		if (diagonal() && off * pull <= 0) return row; // it comes back by itself
		int back = sides ? FRONT : RIGHT;
		if (higher(back) == off > 0) back ^= 1;
		if (start && off * Math.signum(pull) >= 0.15) return back;
		// further on only where no wall holds it, like next to plants it can walk into
		return Math.abs(off) > 0.2 && world.run(back ^ 1, !alongX, 2) >= 1 ? back : row;
	}

	private void endOfRow() {
		if (!diagonal() && Math.abs(alongX ? world.x() - startX : world.z() - startZ) < ENOUGH && Math.abs(acrossNow() - line) > 0.2
				&& retries == 0 && ++misses <= 5) { // caught on the corner of the row, or the server put it back before it
			target = line;
			enter(State.ALIGN);
			return;
		}
		if (world.endDistance() < AT_END) {
			goBack();
			return;
		}
		if (nextRow()) return;
		if (rowOpen(row ^ 1)) startRow(row ^ 1); // a single row: farm it the other way
		else if (rowOpen(row)) startRow(row);
		else if (Math.abs(acrossNow() - line) > 0.2 && ++misses <= 5) { // the server put it next to the row
			target = line;
			enter(State.ALIGN);
		} else world.hold(NONE, true, false); // shut in: the crop timer stops it
	}

	/** Starts going to the next row, the same way as last time if that is possible. False if there is no way. */
	private boolean nextRow() {
		return nextRow(true) || nextRow(false);
	}

	private boolean nextRow(boolean strict) {
		int a = sides ? FRONT : RIGHT, b = a ^ 1;
		double slid = acrossNow() - line;
		boolean known = shift >= 0 && (strict ? leads(shift) : shiftOpen(shift));
		boolean sliding = diagonal() && Math.abs(slid) > 0.25 && !(known && higher(shift) != slid > 0); // looking diagonally, the key for the row already went on to the next one
		boolean second = sliding ? higher(b) == slid > 0
				: known ? shift == b
				: world.run(b, !alongX, 5) > world.run(a, !alongX, 5);
		int[] ways = second ? new int[] {b, a} : new int[] {a, b};
		for (int way : ways) {
			if (tried[way] || !(strict ? leads(way) : shiftOpen(way)) && !(sliding && way == ways[0])) continue;
			tried[way] = true;
			tried[way ^ 1] = true; // not straight back to the row it came from
			going = way;
			closed = sliding && (!rowAhead(row ^ 1) || Math.abs(slid) > 1.2); // plants beside it are not the next row yet
			careful = world.fast() || gap > 0;
			enter(State.SHIFT);
			world.hold(going, true, careful);
			return true;
		}
		return false;
	}

	// ---- going to the next row ----

	private void shift() {
		if (world.y() < rowY - DROP) {
			drop();
			return;
		}
		double across = across();
		int back = lastRow ^ 1; // the next row goes the other way
		boolean open = rowAhead(back);
		if (!open) closed = true;
		if (gap > 0) {
			if (across >= gap - Math.max(0.1, moved(!alongX) / 3 * 1.3)) {
				align(back, Math.floor(line) + 0.5 + (higher(going) ? gap : -gap));
				return;
			}
		} else if (closed && open && across > 0.7) {
			align(back, Math.floor(acrossNow()) + 0.5); // the middle of it, to not get caught on its corner
			return;
		}
		if (gap == 0 && !closed && across > ENOUGH + 1.5) {
			fail("can't see where the next row is. Set the row distance in the Farming tab");
			return;
		}
		// looking diagonally, the key to go across would pull it back along the row: the one for the row slides along the wall at its end
		double pull = alongX ? world.dirZ(lastRow) : world.dirX(lastRow);
		boolean slide = open && across > 0.7 && world.axis() == NONE && Math.abs(pull) > 0.4 && Math.abs(pull) < 0.8
				&& higher(lastRow) == higher(going);
		world.hold(slide ? lastRow : going, true, careful);
		boolean still = age() > 6 && moved(!alongX) < 0.03;
		if (!still && across < Math.max(WIDEST, gap + 1)) return;
		if (still && careful && shiftOpen(going)) { // sneaking stops at an edge: this farm drops down here
			careful = false;
			entered = now;
			return;
		}
		if (still && shiftOpen(going) && age() < 2 * SECOND) return; // lag
		if (across > 0.7 && rowOpen(back)) { // no more room, so this is the row
			shift = going;
			startRow(back);
			return;
		}
		if (across < 0.7 && (rowOpen(lastRow) || ++retries <= 1)) { // the server put it back a bit: finish the row first
			retries = Math.max(retries, 1);
			clearTried();
			double was = line;
			startRow(lastRow);
			if (world.axis() != NONE) line = was;
			return;
		}
		// this way leads nowhere
		if (across > 0.7 && rowOpen(lastRow)) {
			shift = going;
			startRow(lastRow);
		} else if (nextRow()) return;
		else if (open) startRow(back);
		else if (rowOpen(lastRow)) startRow(lastRow);
		else world.hold(going, true, careful); // between the rows: only lag can stop it here
	}

	private void align(int back, double at) {
		shift = going;
		row = back;
		target = at;
		enter(State.ALIGN);
		world.hold(NONE, true, careful);
	}

	/** Comes to a stop in front of the next row, and corrects if it slid past it or the server put it back. */
	private void align() {
		if (world.y() < rowY - DROP) {
			drop();
			return;
		}
		double off = target - acrossNow();
		boolean still = moved(!alongX) < 0.02;
		if (still && age() > 3 && rowAhead(row) && Math.abs(off) < (world.fast() ? 0.25 : 0.15)) {
			startRow(row);
			line = target;
			return;
		}
		if (still && age() > SECOND && Math.abs(off) < 0.25 && !rowOpen(row)) { // in place, but this is where the row ends
			lastRow = row;
			if (nextRow()) return;
		}
		if (age() > 8 * SECOND) {
			if (rowOpen(row)) startRow(row);
			else if (rowOpen(row ^ 1)) startRow(row ^ 1);
			else fail("could not get into the next row. Check the row distance in the Farming tab (0 finds it)");
			return;
		}
		int push = NONE;
		if (age() > 3 && Math.abs(off) > 0.02 && (Math.abs(off) > 0.5 || still)) {
			int a = sides ? FRONT : RIGHT;
			push = higher(a) == off > 0 ? a : a ^ 1;
		}
		world.hold(push, true, Math.abs(off) < 1.5 || world.fast());
	}

	// ---- dropping to a lower row ----

	private void drop() {
		landed = 0;
		enter(State.FALL);
		world.hold(NONE, true, false);
	}

	private void fall() {
		world.hold(NONE, true, false);
		if (!world.ground()) {
			landed = 0;
			return;
		}
		if (++landed < 3) return;
		rowY = world.y();
		line = acrossNow();
		shift = NONE;
		side[LOW] = side[HIGH] = Double.MAX_VALUE;
		clearTried();
		if (world.endDistance() < AT_END) goBack();
		else if (rowOpen(lastRow ^ 1)) startRow(lastRow ^ 1);
		else if (rowOpen(lastRow)) startRow(lastRow);
		else if (!nextRow()) fail("no way to go after dropping down");
	}

	// ---- back to the start ----

	private void goBack() {
		asked = 0;
		warpAt = -1;
		arrivedAt = -1;
		enter(State.WARP);
		world.hold(NONE, false, false);
	}

	private void warp() {
		world.hold(NONE, false, false);
		if (arrivedAt >= 0) { // there: wait until it has landed and the farm is loaded
			if (now - arrivedAt < SECOND || (!world.ground() && now - arrivedAt < 5 * SECOND)) return;
			if (Math.abs(world.x() - startX) + Math.abs(world.y() - startY) + Math.abs(world.z() - startZ) < 0.7 && asked < WARP_TRIES) {
				arrivedAt = warpAt = -1; // back where it was: ask again
				return;
			}
			warps++;
			begin();
			return;
		}
		if (warpAt >= 0) {
			double x = Math.abs(world.x() - startX), y = Math.abs(world.y() - startY), z = Math.abs(world.z() - startZ);
			// lag can put it back along the row it came from, so a short way in that direction could be only that
			if ((alongX ? z : x) > 0.7 || y > 0.5 || (alongX ? x : z) > 10) {
				arrivedAt = now;
				return;
			}
			if (now - warpAt < WARP_WAIT) return;
			if (x + z > 0.7) { // the farm starts close to its end
				arrivedAt = now;
				return;
			}
			if (asked >= WARP_TRIES) {
				fail("/warp garden didn't bring you back to the start");
				return;
			}
		} else if (age() < SECOND / 2) return; // let go of everything first
		startX = world.x();
		startY = world.y();
		startZ = world.z();
		warpAt = now;
		asked++;
		world.warp();
	}
}
