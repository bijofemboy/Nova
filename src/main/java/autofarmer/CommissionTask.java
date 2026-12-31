package autofarmer;

import autofarmer.Commission.Job;
import autofarmer.Commission.Kind;
import autofarmer.Commission.Plan;
import autofarmer.Commission.Pos;
import autofarmer.Walker.Result;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides what commission mode does each tick:
 * READ the tab list, SELECT a commission, TRAVEL there, WORK until it is done, RETURN to an emissary, CLAIM.
 * Contains no Minecraft code, so it can be tested on its own: everything in the game goes through World.
 */
class CommissionTask {
	enum State { STOPPED, READ, SELECT, WAIT, TRAVEL, WORK, RETURN, CLAIM }

	/** A slot of the open menu that has an item in it. */
	record Item(int slot, String lore) {}

	/** What the task needs from the game. */
	interface World {
		boolean ready(); // a world is loaded
		boolean healthy();
		boolean inMines();
		boolean full(); // inventory full, and set to stop then
		boolean fuelLow(); // the drill is almost empty, and set to stop then
		void alarm(); // a sound
		boolean screenOpen();
		Pos position();
		boolean grounded(); // not in the middle of a jump or a fall
		String zone(); // the area in the sidebar, or ""
		List<String> tabLines();
		Collection<Kind> allowed();
		void say(String text);

		List<Pos> route(String name); // a route saved under this name, or an empty list
		double distance(Pos to); // to walk
		double distance(Pos from, Pos to);
		boolean canWarp(); // allowed to use /warp forge
		void warpToForge();
		List<Pos> way(Pos to); // points to pass on a long walk, or an empty list
		Result walk(Pos to, double within, Pos after); // after: where it goes next, or null
		Result walkToBlock(Pos block);
		void newGoal();
		void release(); // lets go of all keys

		List<Pos> blocks(Collection<String> ids); // the nearest ones, nearest first
		String block(Pos pos);
		boolean canMine(Pos pos); // close enough and in sight
		double turn(Pos pos); // how far the view has to turn to look at it
		Pos reachable(List<Pos> blocks); // the one that is quickest to walk to, or null
		boolean mine(Pos pos); // false if it can't from here
		boolean hitting(); // the block is under the crosshair

		void hunt(String mob);
		void stopHunting();
		boolean hasTarget();
		int kills();
		int hits();

		boolean hasPigeon();
		boolean usePigeon(); // true once it was used
		boolean clickNpc(Pos near); // true once it was clicked
		List<Item> menu(); // the commissions menu, or null if it isn't open
		void clickSlot(int slot);
		void closeMenu();
	}

	private static final int SECOND = 20;
	private static final int READ_EVERY = 10;
	private static final double ARRIVE = 6; // this close to the spot of an area is enough
	private static final double CLOSE = 14; // or this close, if it can't get any closer
	private static final double NPC_REACH = 2.8;
	private static final int WALK_TIME = 8 * SECOND; // to get to a block
	private static final int BLOCK_TIME = 15 * SECOND; // to break one, as long as it isn't known how fast that goes
	private static final int EMPTY_TIME = 20 * SECOND; // without blocks or mobs
	private static final int WRONG_MOB = 8; // kills or hits without progress
	private static final int BLOCKED = 5 * 60 * SECOND; // a failed plan is left alone this long, then longer
	private static final int LOOK_AGAIN = 4 * SECOND; // for a way to titanium that couldn't be reached
	private static final double WALK_SPEED = 5; // blocks per second, to guess how long handing in takes
	private static final double MENU_TIME = 6; // seconds that opening the menu and claiming takes
	private static final double WARP_COST = 40; // blocks of walking that a warp has to save at least
	private static final int WARP_WAIT = 5 * SECOND; // for the server to do it
	private static final int MENU_TRUST = 6 * SECOND; // how long the tab list may lag behind the menu
	private static final int MAX_IDLE = 10 * 60 * SECOND;

	private final World world;
	State state = State.STOPPED;
	List<Commission> commissions = List.of();
	Plan plan;
	int claimed;

	private int now; // stands still while paused, so nothing times out behind a menu
	private int entered;
	private int readAt; // when the tab list was last read
	private int away = -1; // ticks outside the mines, or -1
	private int idleSince;
	private final Map<String, Integer> strikes = new HashMap<>();
	private final Map<String, Integer> blocked = new HashMap<>(); // plan or emissary -> skipped until then
	private final Set<String> told = new HashSet<>();

	// travel
	private Trip trip;
	private int warpAt = -1; // when the warp was asked for, or -1
	private boolean warpAsked; // on this trip already
	private int warpFails; // in a row; after two it isn't unlocked, so no more tries
	private int arrivedAt = -1;
	private int spot;

	// work
	private double progress;
	private int progressAt;
	private boolean worked; // there has been progress here
	private Pos block;
	private int walked, mined; // ticks spent on getting to this block, and on breaking it
	private boolean mining; // at the block, not on the way to it
	private int misses; // ticks that the block was not under the crosshair
	private double hardness;
	private double pace; // ticks it took to break the last block, for one of hardness 1; 0: not known yet
	private int pickAt;
	private int titaniumAt; // when to look for a way to titanium again
	private int emptySince;
	private final Map<Pos, Integer> skipped = new HashMap<>();
	private int mob; // which of the job's names
	private int countAt; // kills or hits when this name was started

	// handing in
	private String npc; // null: the pigeon
	private boolean pigeonFailed;
	private int nextAt;
	private int menuAt; // when the menu was first seen, or -1
	private int tries;
	private int clicks;
	private int handInFailures;
	private List<Commission> fromMenu; // what the menu showed after claiming, until the tab list shows it too
	private int fromMenuAt;

	CommissionTask(World world) {
		this.world = world;
	}

	void start() {
		now = 0;
		commissions = List.of();
		plan = null;
		claimed = 0;
		away = -1;
		idleSince = -1;
		strikes.clear();
		blocked.clear();
		told.clear();
		pigeonFailed = false;
		pace = 0;
		handInFailures = 0;
		warpFails = 0;
		warpAt = arrivedAt = -1;
		fromMenu = null;
		enter(State.READ);
		readAt = -1;
		world.say("commissions started");
	}

	void stop(String reason) {
		if (state == State.STOPPED) return;
		letGo();
		state = State.STOPPED;
		world.say(reason);
	}

	boolean running() {
		return state != State.STOPPED;
	}

	/** One line about what it is doing. */
	String status() {
		return switch (state) {
			case STOPPED -> "Stopped";
			case READ, SELECT -> "Choosing";
			case WAIT -> "Nothing to do, waiting";
			case TRAVEL -> "Going to " + plan.area();
			case WORK -> "Working in " + plan.area();
			case RETURN -> npc == null ? "Using the pigeon" : "Going to " + npc;
			case CLAIM -> "Handing in";
		};
	}

	void tick() {
		if (state == State.STOPPED || !safe()) return;
		now++;
		if (now % READ_EVERY == 0) read();
		switch (state) {
			case READ -> {
				// not a list from before a claim
				if (readAt > entered + SECOND) enter(State.SELECT);
				else if (now - entered > 15 * SECOND) {
					stop("stopped: no commissions in the tab list (turn them on with /widgets)");
				}
			}
			case SELECT -> select();
			case WAIT -> {
				if (now - entered > 10 * SECOND) enter(State.READ);
			}
			case TRAVEL -> travel();
			case WORK -> work();
			case RETURN -> goBack();
			case CLAIM -> claim();
			default -> { }
		}
	}

	private void enter(State next) {
		state = next;
		entered = now;
		nextAt = now;
		menuAt = -1;
		tries = 0;
		clicks = 0;
	}

	private void letGo() {
		world.stopHunting();
		world.release();
	}

	/** Checks that apply all the time. False if nothing should happen this tick. */
	private boolean safe() {
		if (!world.ready()) { // changing servers
			away = 0;
			return false;
		}
		if (!world.healthy()) {
			stop("stopped: health too low");
			return false;
		}
		if (!world.inMines()) {
			if (away < 0) {
				away = 0;
				letGo();
			}
			if (++away > 15 * SECOND) stop("stopped: not in the Dwarven Mines"); // the tab list needs a moment
			return false;
		}
		if (away >= 0) { // back, but maybe somewhere else: start over
			away = -1;
			if (warpAt >= 0 && world.position().distance(Commission.FORGE) < CLOSE) warpFails = 0; // it went by another server
			warpAt = arrivedAt = -1;
			letGo();
			world.newGoal();
			enter(State.READ);
		}
		if (world.screenOpen() && state != State.CLAIM) { // you opened a menu or the chat
			letGo();
			world.newGoal();
			return false;
		}
		return true;
	}

	private void read() {
		List<Commission> fresh = Commission.parse(world.tabLines());
		if (fresh == null) return; // missing now and then: keep the old list
		if (fromMenu != null) { // the tab list is a few seconds late: don't go back to what was just claimed
			if (now - fromMenuAt < MENU_TRUST && !upToDate(fresh)) return;
			fromMenu = null;
		}
		commissions = fresh;
		readAt = now;
		for (Commission c : fresh) {
			if (c.job() == null && told.add(c.name())) world.say("unknown commission \"" + c.name() + "\", skipping it");
		}
	}

	/** True if the tab list shows the same commissions as the menu did. */
	private boolean upToDate(List<Commission> fresh) {
		return fresh.stream().noneMatch(Commission::done) && fromMenu.stream()
				.allMatch(c -> fresh.stream().anyMatch(f -> f.name().equals(c.name())));
	}

	/** The planned commission as it is now, or null if it is gone. */
	private Commission current() {
		for (Commission c : commissions) {
			if (c.name().equals(plan.commission().name())) return c;
		}
		return null;
	}

	private boolean isBlocked(String key) {
		return blocked.getOrDefault(key, 0) > now;
	}

	private void select() {
		List<Plan> plans = Commission.rank(commissions, world.allowed(), this::distance, strikes);
		boolean noFuel = world.fuelLow() && plans.removeIf(p -> p.commission().job().mining());
		plans.removeIf(p -> isBlocked(p.key()));
		if (commissions.stream().anyMatch(Commission::done) && pickNpc()) {
			idleSince = -1;
			enter(State.RETURN);
		} else if (!plans.isEmpty()) {
			idleSince = -1;
			plan = plans.get(0);
			spot = 0;
			world.say(plan.key() + " (" + Math.round(plan.commission().progress() * 100) + "%)");
			startTravel();
		} else if (noFuel) {
			world.alarm();
			stop("stopped: the drill is almost empty. Refuel it at a Drill Mechanic");
		} else {
			if (idleSince < 0) {
				idleSince = now;
				world.say("no commission I can do right now, waiting");
			}
			if (now - idleSince > MAX_IDLE) stop("stopped: no commission left that I can do");
			else enter(State.WAIT);
		}
	}

	// ---- walking ----

	/** How far it is, by warping to the forge first if that is shorter. */
	private double distance(Pos to) {
		double walk = world.distance(to);
		return mayWarp() ? Math.min(walk, world.distance(Commission.FORGE, to) + WARP_COST) : walk;
	}

	private boolean mayWarp() {
		return warpFails < 2 && world.canWarp();
	}

	/** For a new trip. A warp that was still going on says nothing about whether it works. */
	private void dropWarp() {
		if (warpAt >= 0 && warpFails > 0) warpFails--;
		warpAt = -1;
		warpAsked = false;
	}

	/** Warps to the forge before a trip if that is shorter. True while it is busy with that. */
	private boolean warping(Pos end) {
		if (warpAt < 0) {
			if (warpAsked || !mayWarp() || world.distance(end) <= world.distance(Commission.FORGE, end) + WARP_COST) return false;
			warpAsked = true;
			warpFails++; // until it turns out to work
			warpAt = now;
			arrivedAt = -1;
			world.release();
			world.newGoal();
			world.warpToForge();
			return true;
		}
		if (arrivedAt < 0 && world.position().distance(Commission.FORGE) < CLOSE) {
			arrivedAt = now;
			warpFails = 0;
		}
		if (arrivedAt >= 0 ? now - arrivedAt < SECOND / 2 : now - warpAt < WARP_WAIT) return true; // the world has to load
		if (arrivedAt < 0) world.say("/warp forge didn't work, walking" + (warpFails < 2 ? "" : " from now on"));
		warpAt = arrivedAt = -1;
		return false;
	}

	/** One walk. Follows a saved route first if there is one, and knows when to give up. */
	private class Trip {
		private final List<Pos> points = new ArrayList<>();
		private final double within;
		private final int deadline;
		private Pos to; // the point being walked to now
		private double stretch = 35;
		private int failures;
		private int waitUntil;
		private int movedAt = now;
		private Pos movedFrom = world.position();

		Trip(List<Pos> route, Pos end, double within) {
			this.within = within;
			Pos here = world.position();
			if (route.isEmpty()) {
				points.addAll(world.way(end));
			} else { // join it at its closest point
				int closest = 0;
				for (int i = 1; i < route.size(); i++) {
					if (here.distance(route.get(i)) < here.distance(route.get(closest))) closest = i;
				}
				points.addAll(route.subList(closest, route.size()));
			}
			if (points.isEmpty() || !points.get(points.size() - 1).equals(end)) points.add(end);
			deadline = now + (int) (90 + here.distance(end) * 1.5) * SECOND;
			world.newGoal();
		}

		Pos end() {
			return points.get(points.size() - 1);
		}

		/** How many of the points to skip: as far ahead as the path finder can manage at once. */
		private int ahead() {
			double length = world.position().distance(points.get(0));
			int i = 0;
			while (i + 1 < points.size()) {
				length += points.get(i).distance(points.get(i + 1));
				if (length > stretch) break;
				i++;
			}
			return i;
		}

		Result tick() {
			if (to == null) to = points.get(ahead());
			Pos here = world.position();
			boolean last = to.equals(end());
			if (here.distance(to) <= (last ? within : 5)) {
				if (last) {
					world.newGoal();
					return Result.ARRIVED;
				}
				points.subList(0, points.indexOf(to) + 1).clear();
				to = null; // the next one is chosen next tick
				return Result.WALKING;
			}
			if (now > deadline) return Result.FAILED;
			if (here.distance(movedFrom) > 3) {
				movedAt = now;
				movedFrom = here;
			}
			if (now < waitUntil) return Result.WALKING;
			// ARRIVED may only be the end of a part of the route: the next call plans the rest
			Pos after = last ? null : points.get(points.indexOf(to) + 1);
			if (world.walk(to, 1, after) != Result.FAILED && now - movedAt <= 6 * SECOND) return Result.WALKING;
			world.release();
			world.newGoal();
			if (++failures > 5 || here.distance(end()) < CLOSE) return Result.FAILED;
			if (!to.equals(points.get(0))) stretch /= 2; // try a shorter part of it
			else if (points.size() > 1) points.remove(0); // that point can't be reached: try the one after it
			to = null;
			waitUntil = now + SECOND / 2; // the world may still be loading
			movedAt = waitUntil;
			return Result.WALKING;
		}
	}

	/** Where to go in an area: the end of your own route if you saved one, then the built-in spots. */
	private List<Pos> spots(String area) {
		List<Pos> spots = new ArrayList<>();
		List<Pos> route = world.route(area);
		if (!route.isEmpty()) spots.add(route.get(route.size() - 1));
		spots.addAll(Commission.AREAS.get(area));
		return spots;
	}

	private void startTravel() {
		trip = null;
		dropWarp();
		enter(State.TRAVEL);
	}

	private void travel() {
		Commission c = current();
		if (c == null || c.done()) {
			finish();
			return;
		}
		if (trip == null) {
			List<Pos> route = spot == 0 ? world.route(plan.area()) : List.of();
			Pos end = spots(plan.area()).get(spot);
			if (route.isEmpty() && warping(end)) return; // your own route starts where you want it to
			trip = new Trip(route, end, route.isEmpty() ? ARRIVE : 2);
		}
		Result result = trip.tick();
		// inside the area with something to mine: no need to go all the way
		boolean early = (now - entered) % 10 == 0 && plan.commission().job().mining()
				&& world.route(plan.area()).isEmpty()
				&& world.zone().equals(plan.area()) && visible(world.blocks(wanted())) != null;
		// the exact spot may be inside a wall: close by is worth a try
		boolean close = result == Result.FAILED && world.position().distance(trip.end()) < CLOSE;
		if (result == Result.ARRIVED || early || close) {
			world.release();
			world.newGoal();
			progress = c.progress();
			progressAt = now;
			worked = false;
			block = null;
			pickAt = now;
			titaniumAt = now;
			emptySince = -1;
			skipped.clear();
			mob = 0;
			countAt = count();
			enter(State.WORK);
		} else if (result == Result.FAILED) {
			nextSpot("can't get there");
		}
	}

	// ---- working ----

	private void work() {
		Commission c = current();
		Job job = plan.commission().job();
		if (c == null || c.done()) {
			finish();
			return;
		}
		if (now % SECOND == 0 && worthClaiming(c)) { // another one is done: hand it in now, and come back after that
			finish();
			return;
		}
		if (c.progress() > progress) {
			progress = c.progress();
			progressAt = now;
			countAt = count();
			worked = true;
			strikes.remove(plan.key());
		} else if (now - progressAt > job.stall() * SECOND) {
			// busy, but it doesn't count: outside the area, or the tool is too weak
			nextSpot("no progress");
			return;
		}
		if (job.mining()) workBlocks();
		else workMobs(job);
	}

	/**
	 * True if another commission is done, and handing it in takes less time than what is left of this one. A finished
	 * commission takes up a place that a new one could have. working: the one being worked on.
	 */
	private boolean worthClaiming(Commission working) {
		if (commissions.stream().noneMatch(Commission::done)) return false;
		// don't walk away from titanium that is half broken
		if (block != null && mining && world.block(block).equals(Commission.TITANIUM_BLOCK)) return false;
		if (usesPigeon()) return working.secondsLeft() > MENU_TIME;
		String nearest = nearestNpc();
		return nearest != null && working.secondsLeft()
				> MENU_TIME + 2 * distance(Commission.TURN_IN.get(nearest)) / WALK_SPEED;
	}

	private void finish() {
		letGo();
		enter(State.READ);
	}

	/** It doesn't work here: try the next spot of the area, then leave this commission alone for a while. */
	private void nextSpot(String why) {
		letGo();
		world.newGoal();
		if (++spot < spots(plan.area()).size()) {
			startTravel();
			return;
		}
		String key = plan.key();
		int times = strikes.merge(key, 1, Integer::sum);
		blocked.put(key, now + BLOCKED * times);
		world.say(key + ": " + why + ", trying something else");
		enter(State.READ);
	}

	/** Titanium too if a commission here wants it. Mithril always, because mining it makes titanium appear. */
	private List<String> wanted() {
		List<String> ids = new ArrayList<>(Commission.MITHRIL_BLOCKS);
		for (Commission c : commissions) {
			Job job = c.job();
			if (job != null && !c.done() && job.kind() == Kind.TITANIUM && job.areas().contains(plan.area())) {
				ids.add(Commission.TITANIUM_BLOCK);
				break;
			}
		}
		return ids;
	}

	private void workBlocks() {
		if (world.full()) {
			stop("stopped: inventory full");
			return;
		}
		if (world.fuelLow()) { // hand in what is done first, and do mobs if there are any: see select()
			finish();
			return;
		}
		List<String> wanted = wanted();
		if (block != null && !wanted.contains(world.block(block))) { // broken, by you or someone else
			if (mining) {
				// much faster than the others: broken by the pickaxe ability or someone else, so that says nothing
				double fresh = Math.max(5, mined / hardness);
				if (pace == 0 || fresh > pace / 2) pace = fresh;
			}
			block = null;
			world.newGoal();
		}
		if (block == null) {
			if (now >= pickAt) {
				block = pickBlock(wanted);
				pickAt = now + (block == null ? SECOND : 0); // searching takes a while
				misses = 0;
			}
			walked = mined = 0;
			mining = false;
			hardness = block == null ? 1 : Commission.hardness(world.block(block));
			if (block == null) {
				world.release();
				if (emptySince < 0) emptySince = now;
				if (now - emptySince > EMPTY_TIME) nextSpot("nothing to mine");
				return;
			}
			emptySince = -1;
		}
		// Finish a jump first. The block may be in sight from the top of it, but stopping there means falling back down
		// in front of the ledge, and jumping again. Both times keep counting, so that going back and forth ends too.
		boolean jumping = !mining && !world.grounded();
		if (!jumping && world.mine(block)) {
			mining = true;
			mined++;
			misses = world.hitting() ? 0 : misses + 1;
			// something is in the way, or it takes much longer than the others: not worth staring at
			if (misses > 1.5 * SECOND || mined > timeFor()) {
				if (mined > timeFor()) pace = 0; // it may have been a wrong guess
				skipBlock();
			}
		} else {
			mining = false;
			Result result = world.walkToBlock(block);
			boolean there = result == Result.ARRIVED && jumping; // not a reason to give up: it can be mined after landing
			if ((result != Result.WALKING && !there) || ++walked > WALK_TIME) skipBlock();
		}
	}

	/** How long this block may take: three times as long as it should, judging by the last one. */
	private double timeFor() {
		return pace == 0 ? BLOCK_TIME : Math.max(3 * SECOND, pace * hardness * 3);
	}

	private Pos pickBlock(List<String> wanted) {
		List<Pos> found = new ArrayList<>(world.blocks(wanted));
		found.removeIf(b -> skipped.getOrDefault(b, 0) > now);
		Pos seen = visible(found);
		if (seen == null || !world.block(seen).equals(Commission.TITANIUM_BLOCK)) {
			// Titanium close by is worth a walk. Mithril grows back, so it would never run out and make it move.
			List<Pos> titanium = new ArrayList<>(found);
			titanium.removeIf(b -> !world.block(b).equals(Commission.TITANIUM_BLOCK));
			if (!titanium.isEmpty() && now >= titaniumAt) {
				Pos there = world.reachable(titanium);
				if (there != null) return there;
				titaniumAt = now + LOOK_AGAIN; // searching takes a while, so not for every block
			}
		}
		return seen != null ? seen : world.reachable(found); // not just the nearest: that may be behind a wall
	}

	/** The block that can be mined from here: titanium first, then soft ones that need little turning. Or null. */
	private Pos visible(List<Pos> blocks) {
		Pos best = null;
		double least = Double.MAX_VALUE;
		for (Pos b : blocks) {
			String id = world.block(b);
			double turn = id.equals(Commission.TITANIUM_BLOCK) ? -1 : world.turn(b) + Commission.hardness(id) * 0.4;
			if (turn >= least || !world.canMine(b)) continue;
			best = b;
			least = turn;
		}
		return best;
	}

	private void skipBlock() {
		skipped.put(block, now + 120 * SECOND);
		block = null;
		world.release();
		world.newGoal();
	}

	private int count() {
		return plan.commission().job().kind() == Kind.PUNCH ? world.hits() : world.kills();
	}

	private void workMobs(Job job) {
		world.hunt(job.mobs().get(mob));
		if (world.hasTarget()) emptySince = -1;
		else if (emptySince < 0) emptySince = now;
		// Wrong mob: its kills don't count. Wrong name: nothing is found. After any progress the name is right,
		// so an empty place only means waiting for new ones.
		boolean wrong = count() - countAt >= WRONG_MOB;
		boolean nobody = !worked && emptySince >= 0 && now - emptySince > EMPTY_TIME;
		if (!wrong && !nobody) return;
		world.stopHunting();
		emptySince = -1;
		countAt = count();
		if (++mob >= job.mobs().size()) {
			mob = 0;
			nextSpot(wrong ? "these mobs don't count" : "no mobs here");
		}
	}

	// ---- handing in ----

	/** The pigeon, or the closest emissary that hasn't just failed. After 3 failures the King, who always works. */
	private boolean pickNpc() {
		npc = null;
		trip = null;
		dropWarp();
		if (usesPigeon()) return true;
		npc = nearestNpc();
		return npc != null;
	}

	private boolean usesPigeon() {
		return !pigeonFailed && world.hasPigeon();
	}

	/** The emissary to go to, or null if all of them have just failed. */
	private String nearestNpc() {
		List<String> names = new ArrayList<>(Commission.TURN_IN.keySet());
		names.removeIf(this::isBlocked);
		if (handInFailures >= 3 && names.contains(Commission.KING)) names = List.of(Commission.KING);
		return names.stream().min(Comparator.comparingDouble(n -> distance(Commission.TURN_IN.get(n)))).orElse(null);
	}

	private void goBack() {
		if (npc == null) {
			if (world.usePigeon()) {
				enter(State.CLAIM);
				nextAt = now + SECOND;
			} else if (now - entered > 5 * SECOND) handInFailed("can't use");
			return;
		}
		if (trip == null) {
			List<Pos> route = world.route(npc);
			if (route.isEmpty() && warping(Commission.TURN_IN.get(npc))) return;
			trip = new Trip(route, Commission.TURN_IN.get(npc), NPC_REACH);
		}
		Result result = trip.tick();
		if (result == Result.ARRIVED) {
			world.release();
			enter(State.CLAIM);
		} else if (result == Result.FAILED) {
			handInFailed("can't get to");
		}
	}

	private void claim() {
		if (now < nextAt) return;
		List<Item> menu = world.menu();
		if (menu == null) {
			if (clicks > 0) claimedAll(); // the server closed it after a claim
			else if (now - entered > 12 * SECOND) handInFailed("no menu from");
			else if (world.screenOpen()) { // some other menu
				world.closeMenu();
				nextAt = now + SECOND / 2;
			} else if (npc != null && tries < 4 && world.clickNpc(Commission.TURN_IN.get(npc))) {
				tries++;
				nextAt = now + 2 * SECOND;
			}
			return;
		}
		Item done = null;
		for (Item item : menu) {
			// in capitals only: other items may say how many commissions you completed
			if (done == null && item.lore.contains("COMPLETED")) done = item;
		}
		if (done != null && clicks < 8) { // one at a time, because the menu changes after each click
			world.clickSlot(done.slot);
			clicks++;
			nextAt = now + SECOND * 3 / 4;
			return;
		}
		if (menuAt < 0) menuAt = now;
		if (clicks == 0 && now - menuAt < 3 * SECOND) return; // the items arrive a little later than the menu
		if (done == null && clicks > 0) fromMenu = shown(menu);
		world.closeMenu();
		if (done != null || clicks == 0) handInFailed("nothing to claim at");
		else claimedAll();
	}

	private void claimedAll() {
		claimed += clicks;
		handInFailures = 0;
		if (fromMenu != null && !fromMenu.isEmpty()) { // the menu shows the new ones already: no need to wait for the tab list
			commissions = fromMenu;
			fromMenuAt = readAt = now;
			enter(State.SELECT);
			return;
		}
		fromMenu = null;
		enter(State.READ);
	}

	/** The commissions in the menu: one of the lines of each item is its name. */
	private List<Commission> shown(List<Item> menu) {
		List<Commission> shown = new ArrayList<>();
		for (Item item : menu) {
			for (String line : item.lore.split("\n")) {
				String name = line.strip();
				if (!Commission.known(name)) continue;
				// one that was going on already keeps its progress, a new one starts at 0
				double progress = commissions.stream().filter(c -> c.name().equals(name) && !c.done())
						.mapToDouble(Commission::progress).findFirst().orElse(0);
				shown.add(new Commission(name, progress, false));
				break;
			}
		}
		return shown;
	}

	private void handInFailed(String why) {
		letGo();
		if (world.screenOpen()) world.closeMenu();
		if (++handInFailures >= 5) {
			stop("stopped: could not hand in the commissions");
			return;
		}
		world.say(why + " " + (npc == null ? "the pigeon" : npc) + ", trying another way");
		if (npc == null) pigeonFailed = true;
		else blocked.put(npc, now + BLOCKED);
		enter(State.READ);
	}
}
