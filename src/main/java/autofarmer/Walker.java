package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Walks to a mob or a place: plans the route, follows it, and moves the view. Used by hunt and waypoint mode. */
class Walker {
	enum Result { WALKING, ARRIVED, FAILED }

	/** A planned route, and which of the goals it leads to. */
	record Route(List<PathFinder.Node> path, PathFinder finder, int goal) {}

	private static final Set<String> HARMFUL = Set.of("minecraft:cactus", "minecraft:magma_block",
			"minecraft:fire", "minecraft:soul_fire", "minecraft:campfire", "minecraft:soul_campfire",
			"minecraft:sweet_berry_bush", "minecraft:wither_rose", "minecraft:powder_snow",
			"minecraft:cobweb", "minecraft:nether_portal", "minecraft:end_portal");
	private static final double LOOK_AHEAD = 6; // blocks
	private static final double MAX_JUMP = 10; // higher ones only make the search slower
	private static final double MOST_ASIDE = 50; // degrees the view may be away from where it walks
	private static final int TURN_WAIT = 40; // ticks, at most
	private static final double[] AIM_HEIGHTS = {0.6, 0.85, 0.75};

	private final Random random = new Random();
	private int tick;

	// route
	private PathFinder finder;
	private List<PathFinder.Node> path;
	private int step;
	private int planned;
	private Vec3 plannedFor;
	private int stuck;
	private int stuckCheck;
	private Vec3 lastPos;
	private boolean recentre;
	private double plannedJump; // jump height the route was made for
	private boolean flew; // was in the air: may have passed many steps of the route
	private boolean hopping; // in the air from a jump on a straight run
	private int lastStep;
	private final Deque<Escape.Move> escape = new ArrayDeque<>();
	private int escapeTicks;
	private int turnUntil; // a new goal: turn towards it before walking, instead of stepping backwards
	private PathFinder.Move leaping;
	private int progressAt; // when the player last got closer to the next step
	private int progressStep;
	private double progressLeft;
	private int bans;
	private final Set<PathFinder.Node> badSpots = new HashSet<>();
	private final Set<PathFinder.Move> badMoves = new HashSet<>();
	private int badMovesSince;
	private boolean sprinting;

	int maxNodes = PathFinder.MAX_NODES; // how much to look at when planning
	boolean hops = true; // may jump on straight runs to go faster, if that is on in the settings
	// view
	boolean smooth; // speeds up and slows down like a hand on a mouse
	double turnSkill = 1;
	private float yawSpeed;
	private float pitchSpeed;
	private double groundY; // height of the last ground the player stood on
	// humanized mining: only commission mode uses these, so hunting and waypoints look around as before
	final Humanizer human = new Humanizer(random, () -> AutoFarmer.config.turns().faster(this.turnPart));
	double turnPart = 1; // of the time that the turns in the settings take
	boolean lookDown; // look a little down while walking, and let that angle drift
	private Vec3 blockPoint; // the point on a block that the current turn goes to
	private int blockTick; // when lookAtBlock was last called

	/** Call once per tick, before anything else. */
	void tick() {
		tick++;
	}

	/** Forgets the route and everything learned about the last goal. */
	void newGoal(boolean turnFirst) {
		badSpots.clear();
		bans = 0;
		dropPath();
		turnUntil = turnFirst ? tick + TURN_WAIT : 0;
	}

	void reset() {
		badMoves.clear();
		yawSpeed = pitchSpeed = 0;
		newGoal(false);
	}

	/**
	 * Walks one tick towards the goal. at: where the goal is now. watch: a mob to look at once it is near,
	 * or null. after: where it goes next, to look at near the end of the route, or null.
	 */
	Result go(Minecraft client, LocalPlayer player, PathFinder.Goal goal, Vec3 at, Runnable watch, Vec3 after) {
		Config config = AutoFarmer.config;
		boolean stable = player.onGround() || player.isInWater();
		if (stable) groundY = player.getY();
		PathFinder.Skills skills = skills(player);
		if (stable && Math.abs(skills.jump() - plannedJump) > 0.01) { // jump boost started or ran out
			plannedJump = skills.jump();
			badMoves.clear();
			if (path != null) replan();
		}
		if (tick - badMovesSince > 1200) { // blocks may have changed: give them another chance
			badMoves.clear();
			badMovesSince = tick;
		}
		if (leaping != null && stable) { // landed: remember jumps that don't work out
			PathFinder.Node to = leaping.to();
			boolean left = flat(player, leaping.from()) > 0.9;
			if (left || tick - planned > 100) {
				if (to.h() - player.getY() > 0.7) badMoves.add(leaping);
				leaping = null;
			}
		}
		// a far away goal has to move further before the route is worth changing
		double enough = Math.max(1.5, at.distanceTo(player.position()) * 0.2);
		boolean moved = plannedFor != null && plannedFor.distanceTo(at) > enough;
		if ((path == null || (moved && tick - planned >= 15)) && stable) {
			if (moved) badSpots.clear();
			if (!plan(client, player, goal, at)) return fail(client);
		}
		if (path == null) return Result.WALKING; // in the air: plan after landing
		if (followEscape(client)) return Result.WALKING;

		if (!stable) flew = true;
		else if (flew) { // landed: go on from here, never back to a step it flew over
			flew = false;
			int near = nearest(player);
			if (near > step && flat(player, path.get(near)) < 1.6 && Math.abs(path.get(near).h() - player.getY()) < 0.8) step = near;
		}
		// move on to the furthest nearby step already reached
		for (int i = Math.min(path.size() - 1, step + 7); i >= step; i--) {
			PathFinder.Node node = path.get(i);
			double close = i == path.size() - 1 ? 0.3 : 0.5;
			boolean passed = i < path.size() - 1 && player.onGround() && within(player, node)
					&& passed(player, node, path.get(i + 1));
			if ((flat(player, node) < close || passed) && Math.abs(node.h() - player.getY()) < 0.8) {
				step = i + 1;
				break;
			}
		}
		if (step >= path.size()) { // the end of the route: plan again if this isn't the goal yet
			badSpots.add(path.get(path.size() - 1));
			dropPath();
			release(client);
			return Result.ARRIVED;
		}
		// no closer to the next step for a while: never take that step again, and find another way
		double left = flat(player, path.get(step)) + Math.abs(path.get(step).h() - player.getY()) * 0.5;
		if (step != progressStep || left < progressLeft - 0.25 || tick < turnUntil) {
			progressAt = tick;
			progressStep = step;
			progressLeft = left;
		} else if (tick - progressAt > (skills.boosted() ? 70 : 50) && stable) {
			if (step > 0) badMoves.add(new PathFinder.Move(path.get(step - 1), path.get(step)));
			if (++bans > 5) return fail(client);
			replan();
			resetStuck();
			return Result.WALKING;
		}
		// cut corners where the ground is open, instead of following the block grid
		PathFinder.Node to = path.get(step);
		for (int i = Math.min(path.size() - 1, step + 12); i > step; i--) {
			if (finder.straight(player.getX(), player.getY(), player.getZ(), path.get(i))) {
				to = path.get(i);
				step = i; // the steps before it are no longer needed
				break;
			}
		}
		// a ledge comes next: at a run the jump has to start well before it, so don't wait for the block in front of it
		boolean ledge = player.onGround() && step + 1 < path.size() && jumpNow(player, path.get(step), path.get(step + 1));
		if (ledge) {
			step++;
			to = path.get(step);
		}
		PathFinder.Node before = step > 0 ? path.get(step - 1) : null;
		// slabs, stairs and steps down on the way to it: just keep walking
		boolean walkable = player.onGround() && finder.straight(player.getX(), player.getY(), player.getZ(), to);
		boolean leap = before != null && Math.hypot(to.x() - before.x(), to.z() - before.z()) > 1.5
				&& !finder.straight(player.getX(), player.getY(), player.getZ(), to);

		// fallen or knocked off the route: plan again from here
		boolean tooHigh = !walkable && to.h() - player.getY() > Math.max(1.3, skills.jump() + 0.3);
		boolean onLowHalf = tooHigh && before != null && flat(player, before) < 1.2
				&& before.h() - player.getY() > 0.3 && before.h() - player.getY() < 0.7;
		if (onLowHalf) recentre = true; // low part of a stair: get onto its top before jumping
		boolean offLeap = leap && (flat(player, before) > 1.2 || Math.abs(before.h() - player.getY()) > 0.7);
		if (player.onGround() && !ledge && ((tooHigh && !onLowHalf) || (leap ? offLeap && flat(player, to) > 1.5
				: flat(player, to) > 2.5
						&& !finder.straight(player.getX(), player.getY(), player.getZ(), to)))) {
			replan();
			return Result.WALKING;
		}
		if (recentre && step > 0) {
			if (flat(player, before) < 0.15 || flat(player, before) > 1.2
					|| (!onLowHalf && tick - stuckCheck > 10)) recentre = false;
			else to = before;
		}

		if (tick - stuckCheck >= 10) {
			// hopping on the spot is not getting anywhere either, so height doesn't count
			boolean still = lastPos != null && step == lastStep
					&& Math.hypot(lastPos.x - player.getX(), lastPos.z - player.getZ()) < 0.3;
			stuck = still ? stuck + 1 : 0;
			lastPos = player.position();
			lastStep = step;
			stuckCheck = tick;
			if (stuck > 0 && !player.isInWater() && startEscape(client, player, path.get(step))) return Result.WALKING;
		}

		double dx = to.cx() - player.getX(), dz = to.cz() - player.getZ();
		double distance = Math.hypot(dx, dz);
		if (leap && !recentre) look(player, yaw(to.x() - before.x(), to.z() - before.z()), slope(player));
		else lookAhead(player, to, at, watch, after);
		if (tick < turnUntil) {
			// The view goes to a spot further along the route. Where that bends right at the start, it never faces the first
			// step: once the view has come to rest there is nothing left to wait for, so walk there sideways.
			boolean turning = turnUntil - tick > TURN_WAIT - 5 || Math.abs(yawSpeed) > 4;
			if (turning && Math.abs(turn(yaw(dx, dz) - player.getYRot())) > 60) {
				release(client);
				resetStuck();
				return Result.WALKING;
			}
			turnUntil = 0;
		}

		double rise = to.h() - player.getY();
		if (stable) hopping = false;
		if (hopping && distance > 2) {
			client.options.keyJump.setDown(false);
			move(client, player, dx, dz, true);
			return Result.WALKING;
		}
		if (!stable && (rise < 0 || leaping != null)) {
			steerInAir(client, player, leaping != null);
			return Result.WALKING;
		}
		if (leap && !recentre) {
			leap(client, player, before, to);
			return Result.WALKING;
		}
		boolean moving = steer(client, player, to, dx, dz, config.sprint && distance > 1.2, rise > 0.6 && !walkable);

		boolean jump = player.isInWater() || (stuck >= 2 && moving);
		if (ledge && moving) jump = true;
		else if (moving && rise > 0.6 && player.onGround() && !walkable) {
			// jump just before the ledge, once lined up with it; walk up stairs, unless they face the wrong way
			boolean alongX = Math.abs(dx) > Math.abs(dz);
			double ahead = alongX ? Math.abs(dx) : Math.abs(dz);
			double aside = alongX ? Math.abs(dz) : Math.abs(dx);
			boolean diagonal = before != null && before.x() != to.x() && before.z() != to.z();
			boolean stairs = isStairs(client, to.x(), to.y() - 1, to.z());
			jump |= stairs ? player.horizontalCollision && stuck > 0 : player.horizontalCollision
					|| (before != null && jumpNow(player, before, to))
					|| (diagonal ? distance < 1.35 : ahead < 1.2 && aside < 0.25);
		}
		// on a long straight run, jumping while sprinting is faster
		if (!jump && hops && config.sprintJump && !skills.boosted() && sprinting && player.onGround() && distance > 4.5
				&& Math.abs(rise) < 0.1 && Math.abs(turn(yaw(dx, dz) - player.getYRot())) < 8
				&& finder.roomToJump(player.getX(), player.getZ(), to)) {
			jump = true;
			hopping = true;
		}
		client.options.keyJump.setDown(jump);
		return Result.WALKING;
	}

	/**
	 * Walks towards a step, allowing for the speed the player already has: it cancels sliding sideways, and
	 * lets go in time before a turn. Without that a fast player overshoots every corner and swings back.
	 */
	private boolean steer(Minecraft client, LocalPlayer player, PathFinder.Node to, double dx, double dz,
			boolean sprint, boolean up) {
		Vec3 speed = player.getDeltaMovement();
		double distance = Math.max(0.01, Math.hypot(dx, dz));
		double x = dx / distance, z = dz / distance;
		double along = speed.x * x + speed.z * z;
		double slide = player.onGround() ? 1.2 : 4; // how many ticks' worth of speed it still slides on
		PathFinder.Node next = step + 1 < path.size() ? path.get(step + 1) : null;
		double nx = next == null ? 0 : next.x() - to.x(), nz = next == null ? 0 : next.z() - to.z();
		boolean turns = next == null || nx * x + nz * z < 0.8 * Math.hypot(nx, nz);
		if (!up && player.onGround() && walksOff(player, speed)) return move(client, player, speed.x, speed.z, sprint); // don't slow down for it
		if (turns && !up && player.onGround() && along * slide > distance) { // it gets there without help
			release(client);
			return true;
		}
		return move(client, player, dx - (speed.x - along * x) * slide, dz - (speed.z - along * z) * slide, sprint);
	}

	/**
	 * True if this is the moment to jump onto the next step, to come down on top of it without losing speed. Jumping at
	 * the ledge itself means stopping against it and hanging in the air.
	 */
	private boolean jumpNow(LocalPlayer player, PathFinder.Node from, PathFinder.Node to) {
		double rise = to.h() - player.getY();
		if (rise <= 0.6 || to.h() - from.h() <= 0.6) return false; // no ledge, or not the next thing to get onto
		if (Math.hypot(to.x() - from.x(), to.z() - from.z()) > 1.5) return false; // a gap: leap() does those
		if (isStairs(Minecraft.getInstance(), to.x(), to.y() - 1, to.z())) return false;
		if (Math.abs(from.h() - player.getY()) > 0.6
				|| !finder.straight(player.getX(), player.getY(), player.getZ(), from)) return false;
		double dx = to.cx() - player.getX(), dz = to.cz() - player.getZ();
		double distance = Math.hypot(dx, dz), far = Math.max(Math.abs(dx), Math.abs(dz));
		Vec3 speed = player.getDeltaMovement();
		double along = (speed.x * dx + speed.z * dz) / Math.max(0.01, distance);
		if (along < 0.05) return false; // not running at it yet
		double tick = along / 0.546; // on the ground this is how far it gets each tick
		// how far it flies before it is high enough: until then it must not reach the ledge
		double up = jumpPower(player), height = up, part = tick + (player.isSprinting() ? 0.2 : 0), flown = 0;
		boolean first = true;
		while (height < rise) {
			flown += part;
			part = part * (first ? 0.546 : 0.91) + 0.025;
			first = false;
			up = (up - 0.08) * 0.98;
			if (up <= 0) return false; // can't get that high
			height += up;
		}
		double gap = (far - 0.8) * distance / far; // from the player's side to the ledge
		return gap <= flown + tick && finder.meets(player.getX(), player.getZ(), to)
				&& finder.roomToJump(player.getX(), player.getY(), player.getZ(), to);
	}

	/** How fast a jump really starts, with the effects the player has now. */
	private static double jumpPower(LocalPlayer player) {
		return player.getAttributeValue(Attributes.JUMP_STRENGTH) + player.getJumpBoostPower();
	}

	/** How many blocks it runs per tick. */
	private static double pace(LocalPlayer player) {
		double speed = player.getAttributeValue(Attributes.MOVEMENT_SPEED) / (player.isSprinting() ? 1.3 : 1);
		return speed * (AutoFarmer.config.sprint ? 2.8 : 2.15);
	}

	/** How many blocks high a jump goes right now: 1.25 normally, more with jump boost. */
	static double jumpHeight(LocalPlayer player) {
		double height = 0;
		for (double up = Math.min(jumpPower(player), 3); up > 0; up = (up - 0.08) * 0.98) height += up;
		return height;
	}

	private boolean startEscape(Minecraft client, LocalPlayer player, PathFinder.Node to) {
		Vec3 speed = player.getDeltaMovement();
		PathFinder ground = finder(client, player, Set.of());
		escape.clear();
		escape.addAll(new Escape((x, y, z) -> boxes(client, x, y, z), ground::safe).find(
				player.getX(), player.getY(), player.getZ(), speed.x, speed.y, speed.z, player.onGround(),
				jumpPower(player), player.getYRot(), to.cx(), to.h(), to.cz()));
		escapeTicks = 0;
		recentre = false;
		return followEscape(client);
	}

	/** Presses the keys of the way out that was found. Returns false if there is none (any more). */
	private boolean followEscape(Minecraft client) {
		if (escape.isEmpty()) return false;
		Escape.Move move = escape.peek();
		press(client, move.eighth(), true);
		sprint(client, false);
		client.options.keyJump.setDown(move.jump());
		if (++escapeTicks >= Escape.TICKS) {
			escape.poll();
			escapeTicks = 0;
		}
		return true;
	}

	private static List<double[]> boxes(Minecraft client, int x, int y, int z) {
		BlockPos pos = new BlockPos(x, y, z);
		BlockState state = client.level.getBlockState(pos);
		if (state.isAir()) return List.of();
		List<double[]> boxes = new ArrayList<>();
		for (AABB box : state.getCollisionShape(client.level, pos).toAabbs()) {
			boxes.add(new double[] {x + box.minX, y + box.minY, z + box.minZ, x + box.maxX, y + box.maxY, z + box.maxZ});
		}
		return boxes;
	}

	private Result fail(Minecraft client) {
		dropPath();
		release(client);
		return Result.FAILED;
	}

	/** Runs up to the edge in the middle of the block, then jumps. */
	private void leap(Minecraft client, LocalPlayer player, PathFinder.Node from, PathFinder.Node to) {
		int sx = Integer.signum(to.x() - from.x()), sz = Integer.signum(to.z() - from.z());
		double px = player.getX() - from.cx(), pz = player.getZ() - from.cz();
		double ahead = px * sx + pz * sz;
		double aside = Math.abs(px * sz) + Math.abs(pz * sx);
		client.options.keyJump.setDown(false);
		if (aside > 0.3 && ahead > 0.1) { // line up first, by going sideways only
			move(client, player, -px * Math.abs(sz), -pz * Math.abs(sx), false);
			return;
		}
		// sprinting needs the view to face that way
		if (ahead > 0.2 && Math.abs(turn(yaw(sx, sz) - player.getYRot())) > 22) {
			release(client);
			return;
		}
		boolean moving = move(client, player, to.cx() - player.getX(), to.cz() - player.getZ(), true);
		if (moving && ahead > 0.25) {
			client.options.keyJump.setDown(true);
			leaping = new PathFinder.Move(from, to);
		}
	}

	/** True if the player comes down on safe ground by just going on like this. drift: for how many ticks' worth of speed. */
	private boolean landsWell(LocalPlayer player, Vec3 speed, double drift, double height) {
		double x = player.getX() + speed.x * drift, z = player.getZ() + speed.z * drift;
		return speed.horizontalDistance() > 0.1 && finder.level(x, height, z)
				&& finder.level(x + Math.signum(speed.x) * 0.3, height, z + Math.signum(speed.z) * 0.3);
	}

	/** True on the last moment before walking off an edge that the route goes down from anyway. */
	private boolean walksOff(LocalPlayer player, Vec3 speed) {
		double x = player.getX() + speed.x, z = player.getZ() + speed.z;
		if (finder.level(x, player.getY(), z) && finder.cellAt(x, player.getY() - 0.1, z) != 0) return false;
		for (int n = step; n < Math.min(path.size(), step + 8); n++) {
			double height = path.get(n).h();
			if (height > player.getY() + 0.1) return false;
			if (height > player.getY() - 0.6) continue;
			double y = player.getY(), fall = -0.08, drift = 1, part = 0.91;
			while (y > height && drift < 12) { // how far it drifts until it is down there
				drift += part;
				part *= 0.91;
				y += fall;
				fall = (fall - 0.08) * 0.98;
			}
			return landsWell(player, speed, drift, height);
		}
		return false;
	}

	/**
	 * Speeds up or brakes in the air, to land on whichever step of the route it is flying towards. After walking off an
	 * edge it just keeps going the way it went, as long as there is ground where it comes down.
	 */
	private void steerInAir(Minecraft client, LocalPlayer player, boolean sprint) {
		client.options.keyJump.setDown(false);
		Vec3 speed = player.getDeltaMovement();
		double bestX = 0, bestZ = 0, best = Double.MAX_VALUE, bestDrift = 0;
		PathFinder.Node to = path.get(step);
		for (int n = step; n < Math.min(path.size(), step + (skills(player).boosted() ? 16 : 8)); n++) {
			PathFinder.Node node = path.get(n);
			if (n > step && node.h() > player.getY()) break;
			double y = player.getY(), fall = speed.y;
			double drift = 0, part = 1;
			for (int i = 0; i < 100 && (fall > 0 || y > node.h()); i++) { // how far it would still drift
				drift += part;
				part *= 0.91;
				y += fall;
				fall = (fall - 0.08) * 0.98;
			}
			double x = node.cx() - player.getX() - speed.x * drift;
			double z = node.cz() - player.getZ() - speed.z * drift;
			if (Math.hypot(x, z) < best - 0.1) {
				best = Math.hypot(x, z);
				bestX = x;
				bestZ = z;
				bestDrift = drift;
				to = node;
			}
		}
		if (!sprint && landsWell(player, speed, bestDrift, to.h())) {
			move(client, player, speed.x, speed.z, AutoFarmer.config.sprint);
			return;
		}
		boolean past = bestX * speed.x + bestZ * speed.z < 0;
		boolean fine = best < (skills(player).boosted() ? 1 : 2.5)
				&& finder.level(to.cx() - bestX, to.h(), to.cz() - bestZ);
		// landing a little further on does no harm, so keep going instead of hanging in the air
		if (best < 0.15 || (past && fine)) move(client, player, speed.x, speed.z, AutoFarmer.config.sprint);
		else if (past || sprint) move(client, player, bestX, bestZ, sprint);
		else move(client, player, to.cx() - player.getX(), to.cz() - player.getZ(), AutoFarmer.config.sprint);
	}

	/**
	 * Where to look while walking: at the mob once it is near and in sight, otherwise well ahead along
	 * the route. Never at the next block, because then every small step would swing the view around.
	 */
	private void lookAhead(LocalPlayer player, PathFinder.Node to, Vec3 at, Runnable watch, Vec3 after) {
		if (watch != null) {
			watch.run();
			return;
		}
		int from = step;
		if (!player.onGround()) { // in a long jump: the next step may be far behind already
			from = nearest(player);
			if (from > step) to = path.get(from);
		}
		double x = to.cx(), z = to.cz();
		// Not where the route comes back past the player, such as the way out of a corner: that would be looking through a
		// wall, away from where it has to walk, and then it waits for the view to turn around.
		boolean limit = player.onGround() && flat(player, to) > 1;
		float ahead = yaw(x - player.getX(), z - player.getZ());
		for (int i = from; i < path.size() && Math.hypot(x - player.getX(), z - player.getZ()) < LOOK_AHEAD; i++) {
			double nx = path.get(i).cx(), nz = path.get(i).cz();
			if (limit && Math.abs(turn(yaw(nx - player.getX(), nz - player.getZ()) - ahead)) > MOST_ASIDE) break;
			x = nx;
			z = nz;
		}
		if (Math.hypot(x - player.getX(), z - player.getZ()) < 2.5) { // the route ends here
			Vec3 next = after != null ? after : at;
			// only part of the way: don't stare at the goal through the walls
			if (after == null && Math.hypot(at.x - x, at.z - z) > 4) next = new Vec3(x, 0, z);
			x = next.x;
			z = next.z;
		}
		double dx = x - player.getX(), dz = z - player.getZ();
		double flat = Math.hypot(dx, dz);
		if (flat < 1) { // on top of it: turning now would only swing the view, so just level it
			look(player, player.getYRot(), slope(player), 0.3f);
			return;
		}
		look(player, yaw(dx, dz), slope(player), 0.3f);
	}

	/** The step of the rest of the route that is closest, not looking further than a long jump. */
	private int nearest(LocalPlayer player) {
		int best = step;
		for (int i = step + 1; i < Math.min(path.size(), step + 20); i++) {
			if (flat(player, path.get(i)) < flat(player, path.get(best))) best = i;
		}
		return best;
	}

	/** Up when the route goes up, down when it goes down, level on flat ground, and steady during a jump. */
	private float slope(LocalPlayer player) {
		double length = 0, rise = 0;
		Vec3 last = new Vec3(player.getX(), groundY, player.getZ());
		for (int i = step; i < path.size() && length < 7; i++) {
			PathFinder.Node node = path.get(i);
			length += Math.hypot(node.cx() - last.x, node.cz() - last.z);
			rise = node.h() - groundY;
			last = new Vec3(node.cx(), node.h(), node.cz());
		}
		rise -= Math.max(-1, Math.min(1, rise)); // single slabs and steps are no slope: don't nod at them
		double angle = Math.toDegrees(Math.atan2(rise, Math.max(3, length)));
		float slope = (float) -Math.max(-40, Math.min(40, angle));
		// humanized walking: 10 to 15 degrees below that, drifting. look() turns towards it smoothly.
		return lookDown ? slope + human.walkDown() : slope;
	}

	/**
	 * Looks at the part of the mob closest to eye level, so the view stays level whenever it can.
	 * attempt: above 0 if the last tries were blocked. side and up: how far off the exact middle to aim.
	 */
	void lookAt(LocalPlayer player, LivingEntity mob, int attempt, double side, double up) {
		AABB box = mob.getBoundingBox();
		double height = box.maxY - box.minY;
		double y = Math.max(box.minY + height * 0.3, Math.min(box.maxY - height * 0.15, player.getEyeY() - 0.1));
		if (attempt > 0) y = box.minY + height * AIM_HEIGHTS[attempt % AIM_HEIGHTS.length];
		y += height * up;
		double dx = mob.getX() - player.getX(), dz = mob.getZ() - player.getZ();
		double flat = Math.max(0.5, Math.hypot(dx, dz));
		double shift = side * (box.maxX - box.minX) / flat;
		look(player, yaw(dx - dz * shift, dz + dx * shift),
				(float) -Math.toDegrees(Math.atan2(y - player.getEyeY(), flat)));
	}

	/** Looks at a point, such as a spot on a block. */
	void lookAtPoint(LocalPlayer player, Vec3 point) {
		double dx = point.x - player.getX(), dz = point.z - player.getZ();
		double flat = Math.hypot(dx, dz);
		look(player, flat < 0.05 ? player.getYRot() : yaw(dx, dz),
				(float) -Math.toDegrees(Math.atan2(point.y - player.getEyeY(), flat)));
	}

	/**
	 * Humanized version of lookAtPoint for mining: a timed turn along a curve that ends exactly on the point.
	 * Call every tick. slow: the calm shift to a second point on the block. True once the turn is finished.
	 */
	boolean lookAtBlock(LocalPlayer player, Vec3 point, boolean slow) {
		// the same angles as in lookAtPoint
		double dx = point.x - player.getX(), dz = point.z - player.getZ();
		double flat = Math.hypot(dx, dz);
		float yaw = flat < 0.05 ? player.getYRot() : yaw(dx, dz);
		float pitch = (float) -Math.toDegrees(Math.atan2(point.y - player.getEyeY(), flat));
		// a new turn for another point, after doing something else in between, or when the view was knocked away
		if (!point.equals(blockPoint) || tick - blockTick > 1
				|| human.lost(player.getYRot(), player.getXRot(), yaw, pitch)) {
			human.start(player.getYRot(), player.getXRot(), yaw, pitch, slow);
			blockPoint = point;
		}
		blockTick = tick;
		human.step(yaw, pitch);
		player.setYRot(human.yaw);
		player.setXRot(human.pitch);
		return human.landed();
	}

	/** True if the last thing it did was to turn to a block, so that the frames in between can follow the curve. */
	boolean turningToBlock() {
		return blockPoint != null && blockTick == tick;
	}

	static PathFinder.Goal goal(LivingEntity mob, double reach) {
		AABB box = mob.getBoundingBox();
		return new PathFinder.Goal(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ,
				mob.getEyeY(), Math.max(2.2, reach) - 0.5, false);
	}

	/** Drops the route but keeps count of how long the player has been stuck. */
	private void replan() {
		path = null;
		recentre = false;
	}

	private static boolean within(LocalPlayer player, PathFinder.Node node) {
		return Math.floor(player.getX()) == node.x() && Math.floor(player.getZ()) == node.z();
	}

	/** True if the player is already past the middle of this block, on the way to the next one. */
	private static boolean passed(LocalPlayer player, PathFinder.Node node, PathFinder.Node next) {
		return (player.getX() - node.cx()) * (next.x() - node.x())
				+ (player.getZ() - node.cz()) * (next.z() - node.z()) > 0;
	}

	/** The shortest route to any of these goals, or null. */
	Route route(Minecraft client, LocalPlayer player, List<PathFinder.Goal> goals) {
		return route(client, player, goals, maxNodes);
	}

	Route route(Minecraft client, LocalPlayer player, List<PathFinder.Goal> goals, int nodes) {
		PathFinder search = finder(client, player, Set.of());
		search.maxNodes = nodes;
		List<PathFinder.Node> found = search.find(player.getX(), player.getY(), player.getZ(), goals);
		return found == null ? null : new Route(found, search, search.reached);
	}

	/** Uses a route that was planned before. at: where its goal is. */
	void follow(LocalPlayer player, Route route, Vec3 at) {
		if (route.path.size() < 2) return; // nothing to walk: go() looks closer
		path = route.path;
		finder = route.finder;
		planned = tick;
		plannedFor = at;
		firstStep(player);
	}

	/** After a teleport: goes on from the furthest step of the route that is right here, or plans again. */
	void landed(LocalPlayer player) {
		if (path == null) return;
		for (int i = path.size() - 1; i >= 0; i--) {
			double above = player.getY() - path.get(i).h();
			if (flat(player, path.get(i)) > 1.6 || above < -1 || above > 3.5) continue;
			step = i;
			leaping = null;
			hopping = false;
			recentre = false;
			escape.clear();
			resetStuck();
			return;
		}
		dropPath();
	}

	/** The rest of the route, for drawing it. */
	List<Vec3> ahead() {
		List<Vec3> points = new ArrayList<>();
		if (path == null) return points;
		for (PathFinder.Node node : path.subList(Math.min(step, path.size()), path.size())) {
			points.add(new Vec3(node.cx(), node.h(), node.cz()));
		}
		return points;
	}

	private boolean plan(Minecraft client, LocalPlayer player, PathFinder.Goal goal, Vec3 at) {
		finder = finder(client, player, badSpots);
		for (int attempt = 0; attempt < 6; attempt++) {
			path = finder.find(player.getX(), player.getY(), player.getZ(), goal);
			if (path == null || path.size() > 1 || flat(player, path.get(0)) > 0.3) break;
			badSpots.add(path.get(0)); // already here, but this spot isn't good enough
			path = null;
		}
		planned = tick;
		plannedFor = at;
		if (path == null) return false;
		firstStep(player);
		return true;
	}

	private void firstStep(LocalPlayer player) {
		step = 0;
		// leaning over an edge above the first block: step down to it before going on
		PathFinder.Node first = path.get(0);
		boolean leapNext = path.size() > 1 && Math.hypot(path.get(1).x() - first.x(), path.get(1).z() - first.z()) > 1.5;
		boolean offBlock = player.getY() - first.h() > 0.6 && (leapNext || flat(player, first) > 0.8);
		if (path.size() > 1 && !offBlock) step = 1; // the first one is where you already are
	}

	private PathFinder finder(Minecraft client, LocalPlayer player, Set<PathFinder.Node> badSpots) {
		PathFinder finder = new PathFinder((x, y, z) -> cell(client, x, y, z), badSpots, badMoves, skills(player));
		finder.maxNodes = maxNodes;
		return finder;
	}

	private static PathFinder.Skills skills(LocalPlayer player) {
		Config config = AutoFarmer.config;
		int drop = !config.fallDamage ? 40 : player.getHealth() - 2 < config.minHealth + 2 ? 3 : 5;
		return new PathFinder.Skills(drop, config.fallDamage, config.leaps,
				Math.min(MAX_JUMP, jumpHeight(player) - 0.1), // a little to spare
				Math.min(jumpPower(player), 3), pace(player));
	}

	static double cell(Minecraft client, int x, int y, int z) {
		BlockPos pos = new BlockPos(x, y, z);
		BlockState state = client.level.getBlockState(pos);
		if (state.isAir()) return 0;
		if (HARMFUL.contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString())
				|| client.level.getFluidState(pos).is(FluidTags.LAVA)) return PathFinder.HAZARD;
		VoxelShape shape = state.getCollisionShape(client.level, pos);
		if (!shape.isEmpty()) return shape.max(Direction.Axis.Y);
		return client.level.getFluidState(pos).is(FluidTags.WATER) ? PathFinder.WATER : 0;
	}

	private static boolean isStairs(Minecraft client, int x, int y, int z) {
		return BuiltInRegistries.BLOCK.getKey(client.level.getBlockState(new BlockPos(x, y, z)).getBlock())
				.toString().contains("stairs");
	}

	private static double flat(LocalPlayer player, PathFinder.Node node) {
		return Math.hypot(node.cx() - player.getX(), node.cz() - player.getZ());
	}

	private void dropPath() {
		path = null;
		recentre = false;
		plannedFor = null;
		leaping = null;
		escape.clear();
		hopping = false;
		resetStuck();
	}

	void resetStuck() {
		stuck = 0;
		lastPos = null;
		stuckCheck = tick;
		progressAt = tick;
		progressStep = -1;
	}

	// ---- controls ----

	private static float yaw(double dx, double dz) {
		return (float) Math.toDegrees(Math.atan2(-dx, dz));
	}

	/** Turns the head for one tick. */
	/** Turns there without hurry. */
	void glance(LocalPlayer player, float yaw, float pitch) {
		boolean was = smooth; // that way of turning is quick, and keeps shaking a little
		smooth = false;
		look(player, yaw, pitch, 0.12f);
		smooth = was;
	}

	private void look(LocalPlayer player, float yaw, float pitch) {
		look(player, yaw, pitch, 0.5f);
	}

	/** part: how much of the angle that is left to turn at once. Lower is calmer. */
	private void look(LocalPlayer player, float yaw, float pitch, float part) {
		float yawLeft = turn(yaw - player.getYRot());
		float pitchLeft = pitch - player.getXRot();
		if (smooth) {
			// speeds up, slows down and slightly overshoots, with a little hand shake
			yawSpeed = swing(yawSpeed, yawLeft);
			pitchSpeed = swing(pitchSpeed, pitchLeft);
		} else {
			yawSpeed = Math.max(-18f, Math.min(18f, yawLeft * part));
			pitchSpeed = Math.max(-18f, Math.min(18f, pitchLeft * part));
		}
		player.setYRot(player.getYRot() + yawSpeed);
		player.setXRot(Math.max(-90f, Math.min(90f, player.getXRot() + pitchSpeed)));
	}

	/** The same angle, between -180 and 180. */
	private static float turn(float degrees) {
		return (degrees % 360 + 540) % 360 - 180;
	}

	/**
	 * Walks in a direction with whichever of W, A, S and D fit it best, without turning the view.
	 * Returns false if that would mean walking off a cliff or into something harmful.
	 */
	boolean move(Minecraft client, LocalPlayer player, double dx, double dz, boolean sprint) {
		float side = turn(yaw(dx, dz) - player.getYRot()); // 0 = straight ahead, 90 = to the right
		if (player.onGround() && Math.abs(side) > 100 && Math.hypot(dx, dz) > 2) { // a long way: turn first
			release(client);
			return false;
		}
		int eighth = Math.round(side / 45);
		double angle = Math.toRadians(player.getYRot() + eighth * 45);
		boolean safe = !player.onGround() || finder(client, player, Set.of()).safe(
				player.getX() - Math.sin(angle) * 0.7, player.getY(), player.getZ() + Math.cos(angle) * 0.7);
		press(client, eighth, safe);
		sprint(client, safe && sprint && eighth == 0);
		return safe;
	}

	/** Holds the keys for a direction, in steps of 45 degrees to the right of the view. */
	private static void press(Minecraft client, int eighth, boolean on) {
		client.options.keyUp.setDown(on && Math.abs(eighth) <= 1);
		client.options.keyDown.setDown(on && Math.abs(eighth) >= 3);
		client.options.keyRight.setDown(on && eighth >= 1 && eighth <= 3);
		client.options.keyLeft.setDown(on && eighth <= -1 && eighth >= -3);
	}

	private float swing(float speed, float left) {
		double next = speed * 0.45 + left * 0.3 * turnSkill;
		next += random.nextGaussian() * (0.08 + Math.abs(next) * 0.04);
		return (float) Math.max(-32, Math.min(32, next));
	}

	private void sprint(Minecraft client, boolean on) {
		if (on == sprinting) return;
		client.options.keySprint.setDown(on);
		sprinting = on;
	}

	void release(Minecraft client) {
		client.options.keyUp.setDown(false);
		client.options.keyDown.setDown(false);
		client.options.keyLeft.setDown(false);
		client.options.keyRight.setDown(false);
		client.options.keyJump.setDown(false);
		sprint(client, false);
	}
}
