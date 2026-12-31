package autofarmer;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Follows a planned route faster by teleporting along it with an Aspect of the End or Aspect of the Void. */
class Warp {
	private static final Pattern RANGE = Pattern.compile("Teleport (\\d+) blocks");
	private static final Pattern COST = Pattern.compile("Mana Cost: ([\\d,]+)");
	private static final double WORTH = 5; // a teleport has to save at least this much walking
	private static final int DEEPEST = 3; // how far it may fall after a teleport
	private static final int WAIT = 20; // ticks for the server to answer

	private final Walker walker;
	private final IntPredicate select; // switches to a hotbar slot; true once it is selected
	private int tick;
	private Vec3 aim; // the point being turned to
	private int aimSince;
	private Vec3 usedAt; // where the player was when it was used, or null
	private int usedTick;
	private int restUntil;
	private int failures;

	Warp(Walker walker, IntPredicate select) {
		this.walker = walker;
		this.select = select;
	}

	/** Call once per tick. */
	void tick() {
		tick++;
	}

	void reset() {
		aim = null;
		usedAt = null;
		failures = 0;
		restUntil = 0;
	}

	/** Call instead of walking a tick. False if there is nothing to teleport to right now, so walk. */
	boolean go(Minecraft client, LocalPlayer player) {
		int slot = AutoFarmer.config.useAspect ? slot(player) : -1;
		if (slot < 0) return false;
		if (usedAt != null) {
			if (player.position().distanceTo(usedAt) > 2.5) {
				usedAt = null;
				failures = 0;
				walker.landed(player);
			} else if (tick - usedTick > WAIT) { // no mana, or not allowed here: walk for a while
				usedAt = null;
				rest(Math.min(200, 40 * ++failures));
			}
			walker.release(client);
			return true;
		}
		if (tick < restUntil) return false;

		String lore = lore(player.getInventory().getNonEquipmentItems().get(slot));
		int range = number(RANGE, lore, 8), cost = number(COST, lore, 50);
		if (!ScreenText.hasMana(cost)) {
			rest(20);
			return false;
		}
		List<Vec3> route = dense(player.position(), walker.ahead());
		if (aim == null) {
			// Not in the middle of a jump: aiming lets go of the keys, so it would fall back down in front of a ledge.
			if (!player.onGround() && !player.isInWater()) return false;
			aim = choose(client, player, route, range);
			aimSince = tick;
			if (aim == null) {
				rest(4); // looking for a spot every tick is a waste
				return false;
			}
		}
		walker.release(client);
		walker.lookAtPoint(player, aim);
		boolean ready = select.test(slot);
		Vec3 eye = player.getEyePosition(), view = view(player);
		if (view.distanceTo(aim.subtract(eye).normalize()) > 0.03) { // not turned far enough yet, 0.03 = 2 degrees
			if (tick - aimSince > 25) {
				aim = null;
				rest(40);
			}
			return true;
		}
		if (!ready) return true;
		aim = null;
		// check again with the real view, and never click on an NPC
		if (!sure(client, player, route, view, range) || client.hitResult instanceof EntityHitResult) {
			rest(20);
			return false;
		}
		KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyUse));
		ScreenText.spend(cost);
		usedAt = player.position();
		usedTick = tick;
		return true;
	}

	/** The route with a point at least every block: straight parts only have their end in it. */
	private static List<Vec3> dense(Vec3 from, List<Vec3> route) {
		List<Vec3> points = new ArrayList<>();
		for (Vec3 to : route) {
			int parts = (int) Math.ceil(to.distanceTo(from));
			for (int i = 1; i <= parts; i++) points.add(from.add(to.subtract(from).scale((double) i / parts)));
			from = to;
		}
		return points;
	}

	private void rest(int ticks) {
		restUntil = tick + ticks;
	}

	/** The point to look at for the teleport that gets furthest along the route, or null. */
	private static Vec3 choose(Minecraft client, LocalPlayer player, List<Vec3> route, int range) {
		Vec3 eye = player.getEyePosition(), best = null;
		double most = WORTH;
		for (Vec3 step : route) {
			double distance = step.distanceTo(player.position());
			if (distance < 4 || distance > range + 3) continue;
			for (double up = 0.5; up < 3; up += 0.8) {
				Vec3 view = step.add(0, up, 0).subtract(eye).normalize();
				double saved = saved(client, eye, route, view, range);
				saved -= 2 * view.distanceTo(view(player)); // rather one that needs little turning
				if (saved > most && sure(client, player, route, view, range)) {
					most = saved;
					best = eye.add(view.scale(range));
				}
			}
		}
		return best;
	}

	/** True if it still ends up on the route when the player or the view moves a bit before the server sees it. */
	private static boolean sure(Minecraft client, LocalPlayer player, List<Vec3> route, Vec3 view, int range) {
		Vec3 eye = player.getEyePosition(), next = eye.add(player.getDeltaMovement());
		for (int i = 0; i < 4; i++) {
			double side = i < 2 ? 0.02 : -0.02, up = i % 2 == 0 ? 0.02 : -0.02; // about a degree
			Vec3 near = view.add(-view.z * side, up, view.x * side).normalize();
			if (saved(client, i % 2 == 0 ? eye : next, route, near, range) < WORTH) return false;
		}
		return true;
	}

	/** How much of the route a teleport in this direction skips, or 0 if it would not end up on the route. */
	private static double saved(Minecraft client, Vec3 eye, List<Vec3> route, Vec3 view, int range) {
		Vec3 end = end(client, eye, view, range);
		if (end == null) return 0;
		double ground = ground(client, end);
		if (Double.isNaN(ground)) return 0;
		double length = 0, saved = 0;
		Vec3 last = eye.add(0, -1.62, 0);
		for (Vec3 step : route) {
			length += step.distanceTo(last);
			last = step;
			if (Math.hypot(step.x - end.x, step.z - end.z) < 1.5 && Math.abs(step.y - ground) < 0.8) saved = length;
		}
		return saved;
	}

	/**
	 * Where the feet end up. The server moves the eyes forward block by block until something is in the
	 * way, and puts the player in the middle of the block they reach.
	 */
	private static Vec3 end(Minecraft client, Vec3 eye, Vec3 view, int range) {
		int far = 0;
		while (far < range && open(client, eye.add(view.scale(far + 1)))) far++;
		if (far < 3) return null;
		for (double d = 0.5; d < far; d += 0.5) { // brushing past a corner may stop it early
			Vec3 at = eye.add(view.scale(d));
			for (int i = 0; i < 4; i++) {
				if (solid(client, at.x + (i % 2 == 0 ? 0.25 : -0.25), at.y, at.z + (i < 2 ? 0.25 : -0.25))) return null;
			}
		}
		Vec3 end = eye.add(view.scale(far));
		double y = Math.floor(end.y);
		if (far == range && !solid(client, end.x, y - 1, end.z)) y--;
		return new Vec3(Math.floor(end.x) + 0.5, y, Math.floor(end.z) + 0.5);
	}

	private static boolean open(Minecraft client, Vec3 at) {
		return !solid(client, at.x, at.y, at.z) && !solid(client, at.x, at.y + 1, at.z);
	}

	private static double cell(Minecraft client, double x, double y, double z) {
		return Walker.cell(client, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
	}

	private static boolean solid(Minecraft client, double x, double y, double z) {
		return cell(client, x, y, z) > 0;
	}

	/** Height of the ground below this spot, or NaN if it is harmful or too far down. */
	private static double ground(Minecraft client, Vec3 at) {
		for (int down = 0; down <= DEEPEST; down++) {
			double c = cell(client, at.x, at.y - down, at.z);
			if (c == PathFinder.HAZARD) return Double.NaN;
			if (c > 0) return at.y - down + c;
		}
		return Double.NaN;
	}

	private static Vec3 view(LocalPlayer player) {
		double yaw = Math.toRadians(player.getYRot()), pitch = Math.toRadians(player.getXRot());
		return new Vec3(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
	}

	// ---- the item ----

	private static int slot(LocalPlayer player) {
		List<ItemStack> items = player.getInventory().getNonEquipmentItems();
		for (int slot = 0; slot < 9; slot++) {
			String name = items.get(slot).getHoverName().getString();
			if (name.contains("Aspect of the End") || name.contains("Aspect of the Void")) return slot;
		}
		return -1;
	}

	private static String lore(ItemStack stack) {
		var lore = stack.get(DataComponents.LORE);
		StringBuilder text = new StringBuilder();
		if (lore != null) {
			for (var line : lore.lines()) text.append(line.getString().replaceAll("§.", "").strip()).append(' ');
		}
		return text.toString();
	}

	private static int number(Pattern pattern, String text, int otherwise) {
		Matcher match = pattern.matcher(text);
		return match.find() ? Integer.parseInt(match.group(1).replace(",", "")) : otherwise;
	}
}
