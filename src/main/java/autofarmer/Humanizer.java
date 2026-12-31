package autofarmer;

import java.util.Random;
import java.util.function.Supplier;

/**
 * Moves the view like a hand on a mouse while mining: turns of varying length along a curve, and a camera that
 * drifts while walking. Only the way to an angle is random; every turn ends exactly on the angle it was given.
 * Contains no Minecraft code, so it can be tested on its own.
 */
class Humanizer {
	// ---- settings: the ones in the Settings record can be changed in the menu, and start with the values here ----

	// 1. how long a turn takes
	static final double TURN_BASE_MS = 300;
	static final double TURN_EXTRA_MS = 300; // a random part of this is added
	static final double SMALL_TURN = 45; // degrees: anything under it is a quick flick
	static final double SMALL_TURN_SCALE = 0.65;
	static final double LARGE_TURN = 100; // degrees: anything over it is a wide sweep
	static final double LARGE_TURN_SCALE = 1.10;

	// 2. how far the curve bends away from a straight line, as a part of the size of the turn
	static final double CURVE_MIN = 0.04;
	static final double CURVE_MAX = 0.14;
	static final double CURVE_LIMIT = 8; // degrees: the most a control point is moved aside

	// 4. the second point on the same block (only if randomizedRotations is on)
	static final double SECOND_AIM_CHANCE = 0.5;
	static final double SECOND_AIM_BASE_MS = 400;
	static final double SECOND_AIM_EXTRA_MS = 400;
	static final double SECOND_AIM_EDGE = 0.2; // blocks: stay this far from the edges of the face
	static final double SECOND_AIM_MIN_SHIFT = 0.15; // blocks: closer to the first point isn't worth moving
	static final int SECOND_AIM_TRIES = 8; // random points to try, because some may be out of sight

	// 5. looking down while walking
	static final double WALK_DOWN_MIN = 10; // degrees
	static final double WALK_DOWN_MAX = 15;
	static final double WALK_DRIFT_MS = 1000; // a new angle about this often
	static final double WALK_DRIFT_VARY_MS = 200; // up to this much sooner or later

	// after a turn: follow the block without a new turn as long as it is off by less than this (degrees)
	private static final double FOLLOW = 3;
	private static final double TICK_MS = 50;

	/** What can be changed in the menu. curve: the most a turn bends, as a part of its size. */
	record Settings(double baseMs, double extraMs, double smallScale, double largeScale, double curve,
			double downMin, double downMax) {
		/** The same turns, taking this part of the time. */
		Settings faster(double part) {
			return new Settings(baseMs * part, extraMs * part, smallScale, largeScale, curve, downMin, downMax);
		}

		static final Settings DEFAULT = new Settings(TURN_BASE_MS, TURN_EXTRA_MS, SMALL_TURN_SCALE, LARGE_TURN_SCALE,
				CURVE_MAX, WALK_DOWN_MIN, WALK_DOWN_MAX);
	}

	/** 3. Ways to start slowly, speed up and slow down again. All go from 0 to 1. One is picked for each turn. */
	enum Easing {
		SINE, SMOOTH, QUAD, CUBIC;

		double at(double t) {
			return switch (this) {
				case SINE -> (1 - Math.cos(Math.PI * t)) / 2;
				case SMOOTH -> t * t * (3 - 2 * t);
				case QUAD -> t < 0.5 ? 2 * t * t : 1 - 2 * (1 - t) * (1 - t);
				case CUBIC -> t < 0.5 ? 4 * t * t * t : 1 - 4 * (1 - t) * (1 - t) * (1 - t);
			};
		}
	}

	private final Random random;
	private final Supplier<Settings> settings; // asked again for every turn, so changes work right away

	// the turn being made
	private double fromYaw, fromPitch;
	private double toYaw, toPitch; // yaw may be outside -180 to 180, so that it is always the short way round
	private int ticks; // how many it takes
	private int done;
	private boolean moved; // the last call to step moved the view along the curve
	private double bend1, bend2; // how far the two control points are moved aside, in degrees
	private Easing easing = Easing.SINE;

	/** The view after the last call to step. */
	float yaw, pitch;

	// looking down while walking
	private double downFrom, downTo;
	private int downTicks;
	private int downDone;

	Humanizer(Random random, Supplier<Settings> settings) {
		this.random = random;
		this.settings = settings;
	}

	/** Starts a turn from the current view. slow: the calm shift to a second point, instead of a normal turn. */
	void start(float yaw, float pitch, float targetYaw, float targetPitch, boolean slow) {
		fromYaw = yaw;
		fromPitch = pitch;
		toYaw = yaw + wrap(targetYaw - yaw);
		toPitch = targetPitch;
		done = 0;
		double size = Math.hypot(toYaw - fromYaw, toPitch - fromPitch);
		double ms = slow ? SECOND_AIM_BASE_MS + random.nextDouble() * SECOND_AIM_EXTRA_MS : turnTime(settings.get(), size, random.nextDouble());
		ticks = Math.max(1, (int) Math.round(ms / TICK_MS)); // the game moves the view 20 times a second
		double side = random.nextBoolean() ? 1 : -1; // the coin flip: drift to the left or the right of the line
		bend1 = side * bend(size);
		bend2 = side * bend(size);
		easing = Easing.values()[random.nextInt(Easing.values().length)];
	}

	/** How long a turn takes. extra: from 0 to 1, how much of the random part to add. */
	static double turnTime(Settings set, double degrees, double extra) {
		double ms = set.baseMs + extra * set.extraMs;
		if (degrees < SMALL_TURN) return ms * set.smallScale;
		return degrees > LARGE_TURN ? ms * set.largeScale : ms;
	}

	private double bend(double size) {
		double most = settings.get().curve;
		return Math.min(CURVE_LIMIT, size * between(most * CURVE_MIN / CURVE_MAX, most));
	}

	/**
	 * Moves on by one tick and sets yaw and pitch. The target is given again each time, because the angle to a
	 * block changes while the player is still sliding to a stop: that way the end is right all the same.
	 */
	void step(float targetYaw, float targetPitch) {
		toYaw += wrap(targetYaw - toYaw);
		toPitch = targetPitch;
		moved = !landed();
		if (moved) done++;
		if (landed()) { // exactly the target, without rounding errors from the curve
			yaw = (float) toYaw;
			pitch = (float) toPitch;
			return;
		}
		yaw = (float) yawAt(done);
		pitch = (float) Math.max(-90, Math.min(90, pitchAt(done)));
	}

	// Cubic Bezier. The control points are at 1/3 and 2/3 of the straight line, moved aside at a right angle to it.
	// At those places t is also the part of the line that is behind, so the speed depends on the easing only.
	// tick: how many ticks into the turn, and may be in between two.

	private double yawAt(double tick) {
		double dy = toYaw - fromYaw, dp = toPitch - fromPitch;
		double side = -dp / Math.max(1e-6, Math.hypot(dy, dp));
		return bezier(easing.at(tick / ticks), fromYaw, fromYaw + dy / 3 + side * bend1, fromYaw + dy * 2 / 3 + side * bend2, toYaw);
	}

	private double pitchAt(double tick) {
		double dy = toYaw - fromYaw, dp = toPitch - fromPitch;
		double side = dy / Math.max(1e-6, Math.hypot(dy, dp));
		return bezier(easing.at(tick / ticks), fromPitch, fromPitch + dp / 3 + side * bend1, fromPitch + dp * 2 / 3 + side * bend2, toPitch);
	}

	/** For drawing: how far the curve is from a straight line between the last two ticks. part: 0 to 1 between them. */
	float yawOff(double part) {
		if (!moved) return 0;
		return (float) (yawAt(done - 1 + part) - yawAt(done - 1) * (1 - part) - yawAt(done) * part);
	}

	float pitchOff(double part) {
		if (!moved) return 0;
		return (float) (pitchAt(done - 1 + part) - pitchAt(done - 1) * (1 - part) - pitchAt(done) * part);
	}

	private static double bezier(double t, double a, double b, double c, double d) {
		double u = 1 - t;
		return u * u * u * a + 3 * u * u * t * b + 3 * u * t * t * c + t * t * t * d;
	}

	/** True once the turn has reached its target. */
	boolean landed() {
		return done >= ticks;
	}

	/** True if the view was moved away from the target after landing, such as by a hit: that needs a new turn. */
	boolean lost(float yaw, float pitch, float targetYaw, float targetPitch) {
		return landed() && Math.hypot(wrap(targetYaw - yaw), targetPitch - pitch) > FOLLOW;
	}

	/** How far to look down while walking, in degrees. Call once per tick of walking. */
	float walkDown() {
		if (downDone >= downTicks) { // about once a second: drift to a new angle
			Settings set = settings.get();
			downFrom = downTicks == 0 ? between(set.downMin, set.downMax) : downTo;
			downTo = between(set.downMin, set.downMax);
			downTicks = Math.max(1, (int) Math.round((WALK_DRIFT_MS
					+ between(-WALK_DRIFT_VARY_MS, WALK_DRIFT_VARY_MS)) / TICK_MS));
			downDone = 0;
		}
		downDone++;
		return (float) (downFrom + (downTo - downFrom) * Easing.SMOOTH.at((double) downDone / downTicks));
	}

	double between(double min, double max) {
		return min + random.nextDouble() * (max - min);
	}

	/** The same angle, between -180 and 180. */
	private static double wrap(double degrees) {
		return ((degrees + 180) % 360 + 360) % 360 - 180;
	}
}
