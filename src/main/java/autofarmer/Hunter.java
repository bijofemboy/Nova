package autofarmer;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Hunt mode: finds the chosen mob that is quickest to walk to, goes there and kills it. */
class Hunter {
	private static final int MAX_CHOICES = 8; // mobs whose routes are compared at once

	final Walker walker = new Walker();
	boolean running;
	private String forced; // the mob commission mode asked for, instead of the one in the menu
	private final List<Vec3> tags = new ArrayList<>(); // name tags of that mob, which float above it

	private final Random random = new Random();
	private final Map<Integer, Integer> ignored = new HashMap<>();
	private final Map<Integer, Vec3> ignoredAt = new HashMap<>();
	private int tick;
	private LivingEntity target;
	private int lastChoice;
	private Walker.Route chosen; // the route found while choosing the mob
	// the mob to go to after this one, worked out during the fight
	private LivingEntity next;
	private Walker.Route nextRoute;
	private Vec3 nextAt;
	private Vec3 nextFrom;
	private int planNextAt;
	private boolean waiting;
	private int glanceAt; // when to look somewhere else while waiting, or 0
	private float glanceFrom, glanceYaw, glancePitch;
	private int pauseUntil;
	private Vec3 noBetterSpot; // where the mob was when a spot above or below it was the best one
	private final Map<Integer, Integer> failures = new HashMap<>();

	// aim and hits
	private double aimSide;
	private double aimUp;
	private int nextHit;
	private int aimSince;
	private int aimTry;

	void start(Minecraft client) {
		if (!Farmer.allowed(client)) return;
		if (AutoFarmer.config.mob.isBlank()) {
			Farmer.say(client, "choose a mob first");
			return;
		}
		AutoFarmer.commissions.stop("commissions stopped");
		AutoFarmer.crops.stop(client, "farming stopped");
		AutoFarmer.farmer.stop(client, "waypoint mode stopped");
		AutoFarmer.fisher.stop(client, "fishing stopped");
		AutoFarmer.bats.stop(client, "bat fireworks stopped");
		begin();
		Farmer.say(client, "hunting " + AutoFarmer.config.mob);
	}

	/** Hunts this mob for commission mode, until stopHunt. Does nothing if it already is. */
	void hunt(String mob) {
		if (running && mob.equals(forced)) return;
		begin();
		forced = mob;
	}

	void stopHunt(Minecraft client) {
		if (forced == null) return;
		forced = null;
		running = false;
		target = null;
		release(client);
	}

	/** While waiting for mobs to come back: looks at something else every few seconds, around where it looked first. */
	private void lookAround(LocalPlayer player) {
		if (glanceAt == 0) {
			glanceFrom = glanceYaw = player.getYRot();
			glancePitch = player.getXRot();
			glanceAt = tick + 10 + random.nextInt(20);
		}
		if (tick >= glanceAt) {
			glanceYaw = glanceFrom + (random.nextFloat() - 0.5f) * 150;
			glancePitch = -8 + random.nextFloat() * 24;
			glanceAt = tick + 30 + random.nextInt(60);
		}
		walker.glance(player, glanceYaw, glancePitch);
	}

	private void begin() {
		glanceAt = 0;
		forced = null;
		ignored.clear();
		ignoredAt.clear();
		failures.clear();
		target = null;
		next = null;
		chosen = null;
		planNextAt = 0;
		waiting = false;
		pauseUntil = 0;
		walker.reset();
		running = true;
	}

	void stop(Minecraft client, String reason) {
		if (!running) return;
		running = false;
		forced = null;
		release(client);
		Farmer.say(client, reason);
	}

	void tick(Minecraft client) {
		tick++;
		walker.tick();
		if (!running) return;
		LocalPlayer player = client.player;
		if (player == null || client.level == null) {
			running = false;
			release(client);
			return;
		}
		Config config = AutoFarmer.config;
		if (!player.isAlive() || (config.healthStop && player.getHealth() < config.minHealth)) {
			stop(client, "stopped: health too low");
			return;
		}
		if (client.gui.screen() != null) { // a menu or chat is open
			release(client);
			walker.newGoal(false);
			return;
		}

		if (forced != null) findTags(client);
		LivingEntity found = findTarget(client, player, config);
		if (found != target) {
			boolean killed = target != null && !target.isAlive();
			target = found;
			noBetterSpot = null;
			walker.newGoal(true);
			if (target != null && chosen != null) walker.follow(player, chosen, target.position());
			chosen = null;
			aimTry = 0;
			aimSince = tick;
			newAim();
			if (config.humanLike) {
				walker.turnSkill = 0.75 + random.nextDouble() * 0.4;
				pauseUntil = Math.max(pauseUntil, tick + (killed ? 5 + random.nextInt(14) : 2 + random.nextInt(5)));
				nextHit = Math.max(nextHit, pauseUntil + 2 + random.nextInt(5));
			}
		}
		walker.smooth = config.humanLike;
		if (target != null) glanceAt = 0;
		if (target == null) {
			release(client);
			if (forced != null) lookAround(player);
			else glanceAt = 0;
			if (!waiting && forced == null) Farmer.say(client, "no reachable " + config.mob + " in range, waiting");
			waiting = true;
			return;
		}
		if (tick < pauseUntil) {
			release(client);
			return;
		}

		double reach = Math.max(2.2, config.reach);
		double distance = Math.sqrt(target.getBoundingBox().distanceToSqr(player.getEyePosition()));
		// from a ledge above or below the mob, first go to its level, unless there is no way there
		boolean steep = PathFinder.steep(player.getX(), player.getY(), player.getZ(), Walker.goal(target, reach));
		if (noBetterSpot != null && noBetterSpot.distanceTo(target.position()) > 1.5) noBetterSpot = null;
		if (distance <= reach && player.hasLineOfSight(target) && (!steep || noBetterSpot != null)) {
			fight(client, player, config, distance, reach);
		}
		else travel(client, player, config);
	}

	// ---- choosing a mob ----

	/** The name shown in the Hunt tab. Levels and health ("[Lv5] Ghoul 20/20") are left out, as they change. */
	static String huntName(Entity entity) {
		if (!(entity instanceof Player) && entity.hasCustomName()) return clean(entity.getPlainTextName());
		return Farmer.targetName(entity);
	}

	/** The name shown in the stats: like huntName, but with its capital letters. */
	static String showName(Entity entity) {
		if (entity.hasCustomName()) return tidy(entity.getPlainTextName());
		return Farmer.targetName(entity).replace('_', ' ');
	}

	private static String clean(String name) {
		return tidy(name).toLowerCase();
	}

	private static String tidy(String name) {
		String text = name
				.replaceAll("\\S*\\d\\S*", " ")
				.replaceAll("[^\\p{L}'_: -]", " ")
				.replaceAll("\\s+", " ").trim();
		return text.isEmpty() ? name.trim() : text;
	}

	static boolean matches(Entity entity, String wanted, Config config) {
		if (!Farmer.canTarget(entity)) return false;
		if (entity instanceof Player) {
			return config.playerTargets && entity.getPlainTextName().toLowerCase().contains(wanted);
		}
		String id = Farmer.entityId(entity);
		if (id.equals(wanted) || id.endsWith(":" + wanted)) return true;
		return entity.hasCustomName() && clean(entity.getPlainTextName()).contains(clean(wanted));
	}

	/** True for the mob being hunted. */
	private boolean wants(Entity entity, Config config) {
		if (forced == null) return matches(entity, config.mob.trim().toLowerCase(), config);
		if (!Farmer.canTarget(entity)) return false;
		if (entity.getPlainTextName().toLowerCase().contains(forced)) return true;
		for (Vec3 tag : tags) {
			double up = tag.y - entity.getY();
			if (Math.hypot(tag.x - entity.getX(), tag.z - entity.getZ()) < 0.6 && up > -0.5 && up < 3.5) return true;
		}
		return false;
	}

	private void findTags(Minecraft client) {
		tags.clear();
		for (Entity entity : client.level.entitiesForRendering()) {
			if (entity.hasCustomName() && Farmer.entityId(entity).equals("minecraft:armor_stand")
					&& entity.getPlainTextName().toLowerCase().contains(forced)) tags.add(entity.position());
		}
	}

	/** The nearest match. Keeps the current mob unless another one is clearly closer. */
	private LivingEntity findTarget(Minecraft client, LocalPlayer player, Config config) {
		List<LivingEntity> found = candidates(client, player, config);
		if (found.isEmpty()) return null;
		boolean stable = player.onGround() || player.isInWater();
		if (found.contains(target)) {
			boolean closer = found.get(0).distanceToSqr(player) < target.distanceToSqr(player) * 0.36;
			if (!closer || tick - lastChoice < 20 || !stable) return target;
		} else if (nextStillGood(player, found)) {
			lastChoice = tick;
			chosen = nextRoute;
			LivingEntity mob = next;
			next = null;
			return mob;
		}
		if (!stable) return null; // in the air: choose after landing
		lastChoice = tick;
		List<LivingEntity> group = found.subList(0, Math.min(MAX_CHOICES, found.size()));
		Walker.Route route = walker.route(client, player, goals(group, config));
		if (route == null) { // none of them can be reached
			for (LivingEntity mob : group) giveUpOn(mob);
			pauseUntil = Math.max(pauseUntil, tick + 8);
			return null;
		}
		LivingEntity best = group.get(route.goal());
		if (best != target) chosen = route;
		return best;
	}

	/** Mobs on the list in range that aren't being skipped, nearest first. */
	private List<LivingEntity> candidates(Minecraft client, LocalPlayer player, Config config) {
		List<LivingEntity> found = new ArrayList<>();
		if (forced == null && config.mob.isBlank()) return found;
		for (Entity entity : client.level.entitiesForRendering()) {
			if (!wants(entity, config)) continue;
			double distance = Math.sqrt(entity.distanceToSqr(player));
			if (distance > config.huntRange) continue;
			if (ignored.getOrDefault(entity.getId(), 0) > tick) {
				// unless it has walked right up to the player since
				Vec3 then = ignoredAt.get(entity.getId());
				if (distance > 3.5 || then == null || then.distanceTo(entity.position()) < 1) continue;
				ignored.remove(entity.getId());
			}
			found.add((LivingEntity) entity);
		}
		found.sort(Comparator.comparingDouble(mob -> mob.distanceToSqr(player)));
		return found;
	}

	private static List<PathFinder.Goal> goals(List<LivingEntity> mobs, Config config) {
		List<PathFinder.Goal> goals = new ArrayList<>();
		for (LivingEntity mob : mobs) goals.add(Walker.goal(mob, config.reach));
		return goals;
	}

	/** During a fight: works out which mob to go to afterwards, and how. */
	private void planNext(Minecraft client, LocalPlayer player, Config config) {
		if (tick < planNextAt || !player.onGround()) return;
		planNextAt = tick + 25;
		next = null;
		List<LivingEntity> others = candidates(client, player, config);
		others.remove(target);
		if (others.isEmpty()) return;
		others = others.subList(0, Math.min(MAX_CHOICES, others.size()));
		nextRoute = walker.route(client, player, goals(others, config));
		if (nextRoute == null) {
			planNextAt = tick + 100; // that took a while, so don't repeat it often
			return;
		}
		next = others.get(nextRoute.goal());
		nextAt = next.position();
		nextFrom = player.position();
	}

	private boolean nextStillGood(LocalPlayer player, List<LivingEntity> found) {
		return next != null && found.contains(next) && next.position().distanceTo(nextAt) < 2
				&& player.position().distanceTo(nextFrom) < 1;
	}

	LivingEntity target() {
		return running && target != null && target.isAlive() ? target : null;
	}

	/** Can't get there: try again in 2 seconds, then every 5 if it keeps failing. */
	private void giveUp(Minecraft client) {
		giveUpOn(target);
		pauseUntil = tick + 8; // spreads out the route searches when many mobs are out of reach
		walker.newGoal(false);
		release(client);
	}

	private void giveUpOn(LivingEntity mob) {
		ignore(mob, failures.merge(mob.getId(), 1, Integer::sum) > 2 ? 100 : 40);
	}

	private void ignore(LivingEntity mob, int ticks) {
		ignored.put(mob.getId(), tick + ticks);
		ignoredAt.put(mob.getId(), mob.position());
	}

	// ---- fighting ----

	private void fight(Minecraft client, LocalPlayer player, Config config, double distance, double reach) {
		waiting = false;
		failures.remove(target.getId());
		walker.resetStuck();
		planNext(client, player, config);
		if (config.humanLike && random.nextInt(25) == 0) newAim();
		lookAtTarget(player, config);

		double dx = target.getX() - player.getX(), dz = target.getZ() - player.getZ();
		if (distance > reach - 0.5 || (aimTry > 0 && distance > 1.4)) {
			// follow it if it backs off, or if something like tall grass is in the way
			walker.move(client, player, dx, dz, false);
			client.options.keyJump.setDown(player.isInWater() || (aimTry > 0 && player.horizontalCollision));
		} else {
			release(client);
			client.options.keyJump.setDown(player.isInWater());
		}

		if (onTarget(client, config)) {
			aimSince = tick;
			if (tick < nextHit) return;
			// the same as clicking the left mouse button once
			KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyAttack));
			double delay = config.attackDelay * 20;
			if (config.humanLike) delay *= 1 + Math.min(0.6, Math.abs(random.nextGaussian()) * 0.18);
			nextHit = tick + (int) Math.ceil(delay);
			TestLog.event("hit", huntName(target));
			Stats.hit(((EntityHitResult) client.hitResult).getEntity());
		} else if (tick - aimSince > 12) {
			aimSince = tick;
			if (++aimTry >= 8) {
				ignore(target, 200);
				walker.newGoal(false);
				release(client);
			}
		}
	}

	private boolean onTarget(Minecraft client, Config config) {
		return client.hitResult instanceof EntityHitResult hit
				&& wants(hit.getEntity(), config);
	}

	private void lookAtTarget(LocalPlayer player, Config config) {
		walker.lookAt(player, target, aimTry, config.humanLike ? aimSide : 0, config.humanLike ? aimUp : 0);
	}

	private void newAim() {
		aimSide = (random.nextDouble() - 0.5) * 0.4;
		aimUp = (random.nextDouble() - 0.5) * 0.16;
	}

	private void travel(Minecraft client, LocalPlayer player, Config config) {
		aimSince = tick;
		boolean near = target.distanceToSqr(player) < 6 * 6
				&& Math.abs(target.getY() - player.getY()) < 1.3 && player.hasLineOfSight(target);
		Walker.Result result = walker.go(client, player, Walker.goal(target, config.reach), target.position(),
				near ? () -> lookAtTarget(player, config) : null, null);
		if (result == Walker.Result.FAILED) giveUp(client);
		else if (result == Walker.Result.ARRIVED) noBetterSpot = target.position();
	}

	private void release(Minecraft client) {
		walker.release(client);
	}
}
