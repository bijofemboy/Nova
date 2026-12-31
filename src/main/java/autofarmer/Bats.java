package autofarmer;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bat firework mode: uses one, walks to the Hub Selector, goes to the next hub and starts again. */
class Bats {
	private enum State { ARRIVE, THROW, ANSWER, WALK, TALK, MENU, SWITCH }

	private static final String ITEM = "Bat Firework", NPC = "Hub Selector";
	private static final Vec3 NPC_SPOT = new Vec3(-5.5, 69, -22.5); // since the new hub of January 2026
	private static final double NPC_FAR = 80; // further away than this, that spot can't be right
	private static final double[] NEAR = {2.6, 1.6, 2.1}; // how close to go to the NPC, for each try

	private static final Pattern CANDY = Pattern.compile("^You received ([\\d,]+) Purple Cand");
	private static final Pattern RESTING = Pattern.compile("^You can use this item again in (\\d+)s");
	private static final Pattern REFUSED = Pattern.compile("(?i)wait|too fast|cooldown|slow down|try again|could ?n[o']t|cannot|can't|unable|is full");

	final Walker walker = new Walker();
	final Pointer pointer = new Pointer();
	private final Hubs hubs = new Hubs();
	boolean running;
	int used, candy, rounds;

	private State state = State.ARRIVE;
	private int tick;
	private int activeTicks;
	private int since; // when this state began
	private int wait; // ticks to wait in it
	private int tries;
	private int misses; // fireworks in a row without an answer
	private int failedSwitches;
	private ClientLevel level;
	private int gone; // ticks without a world
	private boolean lost;
	private int elsewhere;
	private int slotSince;
	private Vec3 aim;
	private Vec3 seenNpc;
	private String here = ""; // the server of this hub, once it is known
	private int hereNumber;
	private int restUntil; // of this hub, for as long as its server isn't known
	private Hubs.Hub going;
	private int swapAt; // not before this tick to another hub
	private int clickedAt, lastSwap; // when it clicked a hub, and when it did that for the hub it is in now
	private double minGap; // seconds between two hubs that the server wants, once it refused one
	private int asked = -1; // when it used a firework without waiting for the answer, or -1
	private boolean clicked; // the NPC
	private String answer = ""; // what the chat said about the firework
	private boolean refused;

	Bats() {
		walker.hops = false;
	}

	void start(Minecraft client) {
		if (!Farmer.allowed(client) || running) return;
		if (elsewhere()) {
			Farmer.say(client, "go to the Hub first: bat fireworks only work in the Village");
			return;
		}
		if (slot(client.player) < 0) {
			Farmer.say(client, count(client.player) > 0 ? "put your Bat Fireworks in your hotbar first" : "you have no Bat Fireworks");
			return;
		}
		AutoFarmer.commissions.stop("commissions stopped");
		AutoFarmer.farmer.stop(client, "waypoint mode stopped");
		AutoFarmer.hunter.stop(client, "hunt mode stopped");
		AutoFarmer.fisher.stop(client, "fishing stopped");
		AutoFarmer.crops.stop(client, "farming stopped");
		walker.reset();
		pointer.reset();
		level = client.level;
		rounds = misses = failedSwitches = gone = elsewhere = 0;
		here = "";
		hereNumber = 0;
		restUntil = 0;
		swapAt = 0;
		minGap = 0;
		asked = -1;
		lastSwap = clickedAt = tick - 1000;
		seenNpc = null;
		running = true;
		enter(State.ARRIVE);
		int most = AutoFarmer.config.batHubs;
		Farmer.say(client, "bat fireworks started" + (most > 0 ? ", for " + most + (most == 1 ? " hub" : " hubs") : "") + ". To stop: press "
				+ AutoFarmer.menuKey.getTranslatedKeyMessage().getString() + ", then STOP bats");
	}

	void stop(Minecraft client, String reason) {
		if (!running) return;
		halt(client);
		Farmer.say(client, reason);
	}

	private void halt(Minecraft client) {
		running = false;
		walker.release(client);
		pointer.reset();
	}

	/** Stops by itself: with a sound. */
	private void quit(Minecraft client, String why) {
		halt(client);
		client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING, 1.5f));
		Farmer.say(client, "stopped: " + why + summary());
	}

	private String summary() {
		return used == 0 ? "" : ". " + used + (used == 1 ? " firework, " : " fireworks, ") + candy + " candy, profit " + coins(profit());
	}

	void reset() {
		used = candy = activeTicks = 0;
	}

	/** In coins, with the prices from the menu. */
	long profit() {
		return Math.round((candy * AutoFarmer.config.candyPrice - used * AutoFarmer.config.batPrice) * 1000);
	}

	long profitPerHour() {
		return activeTicks < 200 ? 0 : profit() * 72000 / activeTicks;
	}

	static String coins(long coins) {
		String minus = coins < 0 ? "-" : "";
		double size = Math.abs(coins);
		if (size >= 1e6) return minus + String.format(Locale.ROOT, "%.1fM", size / 1e6);
		return minus + Math.round(size / 1000) + "k";
	}

	/** True if the tab list says that this is not the Hub. Without a tab list it can't tell. */
	private static boolean elsewhere() {
		for (String line : AutoFarmer.commissions.tabLines()) {
			String text = line.strip();
			if (text.startsWith("Area: ")) return !text.equals("Area: Hub");
		}
		return false;
	}

	private static boolean isBat(ItemStack stack) {
		return !stack.isEmpty() && stack.getHoverName().getString().contains(ITEM);
	}

	private static int slot(LocalPlayer player) {
		for (int slot = 0; slot < 9; slot++) {
			if (isBat(player.getInventory().getItem(slot))) return slot;
		}
		return -1;
	}

	static int count(LocalPlayer player) {
		int count = 0;
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (isBat(stack)) count += stack.getCount();
		}
		return count;
	}

	String status() {
		return switch (state) {
			case ARRIVE, THROW, ANSWER -> tick < rest() ? "Waiting for this hub" : "Launching a firework";
			case WALK, TALK -> "Going to the Hub Selector";
			case MENU -> going == null ? "Picking a hub" : "Picking Hub #" + going.number();
			case SWITCH -> "Going to Hub #" + going.number();
		};
	}

	/** Which hub this is, or an empty text while it isn't known. */
	String hub() {
		return hereNumber > 0 ? "Hub #" + hereNumber : "";
	}

	/** A line of chat from the server, without colors. */
	void chat(String text) {
		if (!running) return;
		String line = text.strip();
		Matcher match = CANDY.matcher(line);
		if (match.find()) candy += Integer.parseInt(match.group(1).replace(",", ""));
		if (line.startsWith("You launched a " + ITEM)) {
			used++;
			misses = 0;
			answer = "launched";
			resting(tick + Hubs.COOLDOWN + Hubs.SPARE);
		}
		match = RESTING.matcher(line);
		if (match.find()) {
			misses = 0;
			answer = "resting";
			resting(tick + Integer.parseInt(match.group(1)) * 20 + Hubs.SPARE);
		}
		// what other players say has a name and a colon in front
		if (state == State.SWITCH && !line.contains(": ") && REFUSED.matcher(line).find()) refused = true;
	}

	private void resting(int until) {
		if (here.isEmpty()) restUntil = Math.max(restUntil, until);
		else hubs.rest(here, until);
	}

	private int rest() {
		return here.isEmpty() ? restUntil : hubs.readyAt(here);
	}

	private static boolean fast() {
		return AutoFarmer.config.batFast;
	}

	private void enter(State next) {
		state = next;
		since = tick;
		tries = 0;
		wait = 0;
		aim = null;
		clicked = refused = false;
		if (next != State.WALK) walker.release(Minecraft.getInstance());
	}

	private int age() {
		return tick - since;
	}

	private int between(int least, int most) {
		return (int) Math.round(walker.human.between(least, most));
	}

	void tick(Minecraft client) {
		tick++;
		walker.turnPart = fast() ? 0.4 : 1;
		pointer.fast = fast();
		walker.tick();
		pointer.frame(); // also while nothing is drawn, such as with the window minimized
		LocalPlayer player = client.player;
		if (lost && player != null) {
			lost = false;
			Farmer.say(client, "bat fireworks stopped: you left the server");
		}
		if (!running) return;
		if (player == null || client.level == null) { // between two servers, or gone
			if (++gone > 20 * 20) {
				halt(client);
				lost = true; // there is no chat to say it in yet
			}
			return;
		}
		gone = 0;
		if (client.level != level) { // another server
			level = client.level;
			boolean mine = state == State.SWITCH; // it asked for that
			here = mine ? going.id() : "";
			hereNumber = mine ? going.number() : 0;
			if (mine) lastSwap = clickedAt;
			restUntil = 0;
			asked = -1;
			seenNpc = null;
			elsewhere = failedSwitches = 0;
			walker.reset();
			pointer.reset();
			enter(State.ARRIVE);
			wait = fast() ? between(2, 5) : between(7, 15);
			return;
		}
		if (!player.isAlive()) {
			quit(client, "you died");
			return;
		}
		if (AutoFarmer.config.healthStop && player.getHealth() < AutoFarmer.config.minHealth) {
			quit(client, "health too low");
			return;
		}
		elsewhere = elsewhere() ? elsewhere + 1 : 0;
		if (elsewhere > 100) {
			quit(client, "this is not the Hub");
			return;
		}
		activeTicks++;
		AbstractContainerScreen<?> menu = menu(client);
		if (client.gui.screen() != null && menu == null) { // you opened a menu or the chat, or a world is loading
			walker.release(client);
			since++;
			return;
		}
		if (asked >= 0 && !answer.isEmpty()) { // the answer came while it was on its way
			asked = -1;
			rounds++;
		}
		if (menu != null && state != State.MENU && state != State.SWITCH) enter(State.MENU);

		switch (state) {
			case ARRIVE -> {
				if (age() >= wait && player.onGround()) enter(State.THROW);
			}
			case THROW -> launch(client, player);
			case ANSWER -> answered(client);
			case WALK -> walk(client, player);
			case TALK -> talk(client, player);
			case MENU -> pick(client, menu);
			case SWITCH -> {
				if (age() > (!refused ? 200 : fast() ? 15 : 60)) {
					if (++failedSwitches >= 4) {
						quit(client, "the server doesn't let you go to another hub");
						return;
					}
					if (menu != null) player.closeContainer();
					swapAt = tick + 60;
					if (fast()) { // too soon after the last one: from now on wait as long as the server wants
						minGap = Math.max(AutoFarmer.config.batSwap, (clickedAt - lastSwap) / 20.0 + 0.5);
						swapAt = Math.max(tick + 10, lastSwap + (int) Math.round(minGap * 20));
						if (minGap > 15) swapAt = tick + 60; // that wasn't the reason
						minGap = Math.min(minGap, 8);
					}
					enter(State.WALK);
				}
			}
		}
	}

	// ---- the firework ----

	private void launch(Minecraft client, LocalPlayer player) {
		int slot = slot(player);
		if (slot < 0) {
			quit(client, count(player) > 0 ? "no Bat Fireworks left in your hotbar" : "out of Bat Fireworks");
			return;
		}
		if (player.getInventory().getSelectedSlot() != slot) {
			player.getInventory().setSelectedSlot(slot);
			slotSince = tick;
		}
		if (aim == null) { // the ground on the way to the Hub Selector, a little to one side
			Vec3 way = npc(client, player).subtract(player.position());
			double angle = Math.atan2(way.z, way.x) + walker.human.between(-0.35, 0.35) + tries * 1.3;
			double far = walker.human.between(1.3, 2.1);
			aim = player.position().add(Math.cos(angle) * far, 0, Math.sin(angle) * far);
			wait = age() + 30;
		}
		boolean landed = walker.lookAtBlock(player, aim, false);
		if (!landed || tick - slotSince < (fast() ? 2 : 4) || tick < rest()) {
			if (tick < rest()) wait = age() + 30;
			return;
		}
		if (client.hitResult != null && client.hitResult.getType() == HitResult.Type.BLOCK) {
			answer = "";
			use(client);
			int most = AutoFarmer.config.batHubs;
			if (fast() && (most == 0 || rounds + 1 < most)) { // the answer comes on the way
				asked = tick;
				enter(State.WALK);
				return;
			}
			int was = tries;
			enter(State.ANSWER);
			tries = was;
		} else if (age() > wait) { // someone stands in front of it
			aim = null;
			if (++tries > 5) enter(State.WALK);
		}
	}

	private void answered(Minecraft client) {
		if (answer.isEmpty()) {
			if (age() < 50) return;
			if (++misses >= 4) {
				quit(client, "your Bat Fireworks don't launch. Read what the chat says about it");
				return;
			}
			enter(misses % 2 == 1 ? State.THROW : State.WALK); // once more here, then in the next hub
			return;
		}
		if (wait == 0) {
			wait = age() + between(2, 7);
			rounds++;
		}
		if (age() < wait) return; // the candy is counted in the next line of chat
		int most = AutoFarmer.config.batHubs;
		if (most > 0 && rounds >= most) {
			halt(client);
			client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING, 1.5f));
			Farmer.say(client, "done with " + rounds + (rounds == 1 ? " hub" : " hubs") + summary());
			return;
		}
		enter(State.WALK);
	}

	private static void use(Minecraft client) {
		KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client.options.keyUse));
	}

	// ---- the Hub Selector ----

	/** Where the Hub Selector stands: by the name above it, or else where it was in January 2026. */
	private Vec3 npc(Minecraft client, LocalPlayer player) {
		for (Entity entity : client.level.entitiesForRendering()) {
			if (Farmer.isRealPlayer(entity) || !entity.getName().getString().replaceAll("§.", "").strip().equals(NPC)) continue;
			seenNpc = new Vec3(entity.getX(), Math.min(entity.getY(), player.getY() + 3), entity.getZ());
			LivingEntity body = body(client, seenNpc);
			if (body != null) seenNpc = body.position();
			break;
		}
		return seenNpc != null ? seenNpc : NPC_SPOT;
	}

	/** The NPC that can be clicked at this place. Its name is an entity of its own. */
	private static LivingEntity body(Minecraft client, Vec3 spot) {
		LivingEntity best = null;
		for (Entity entity : client.level.entitiesForRendering()) {
			if (!Farmer.canTarget(entity) || flat(entity.position(), spot) > 1.5 || Math.abs(entity.getY() - spot.y) > 4) continue;
			if (best == null || flat(entity.position(), spot) < flat(best.position(), spot)) best = (LivingEntity) entity;
		}
		return best;
	}

	private static double flat(Vec3 a, Vec3 b) {
		return Math.hypot(a.x - b.x, a.z - b.z);
	}

	private void walk(Minecraft client, LocalPlayer player) {
		Vec3 npc = npc(client, player);
		if (seenNpc == null && player.position().distanceTo(npc) > NPC_FAR || age() > 40 * 20) {
			quit(client, "can't find the Hub Selector");
			return;
		}
		if (age() < wait) return;
		// fast: already looks at the NPC on the last blocks, and clicks it from as far away as that works
		LivingEntity body = fast() && flat(player.position(), npc) < 5 ? body(client, npc) : null;
		if (body != null) {
			if (aim == null) aim = aim(body);
			if (tick >= swapAt - 20 && click(client, npc)) return;
		}
		Runnable watch = body == null ? null : () -> walker.lookAtBlock(player, aim, false);
		switch (walker.go(client, player, PathFinder.Goal.place(npc.x, npc.y, npc.z, NEAR[0]), npc, watch, null)) {
			case ARRIVED -> enter(State.TALK);
			case FAILED -> {
				walker.release(client);
				wait = age() + 20;
				if (++tries >= 5) quit(client, "can't walk to the Hub Selector from here");
			}
			default -> { }
		}
	}

	private Vec3 aim(LivingEntity body) {
		return new Vec3(body.getX(), body.getY() + body.getBbHeight() * walker.human.between(0.6, 0.85), body.getZ());
	}

	/** Clicks the NPC if it is under the crosshair, and then waits for its menu. */
	private boolean click(Minecraft client, Vec3 npc) {
		// never another player: that would open their profile
		if (!(client.hitResult instanceof EntityHitResult hit) || Farmer.isRealPlayer(hit.getEntity())
				|| flat(hit.getEntity().position(), npc) > 1.5) return false;
		use(client);
		if (state != State.TALK) enter(State.TALK);
		clicked = true;
		wait = age() + 40;
		return true;
	}

	/** Clicks the NPC, but only shortly before it may go to another hub. */
	private void talk(Minecraft client, LocalPlayer player) {
		if (age() > 30 * 20) {
			quit(client, "the Hub Selector doesn't open its menu");
			return;
		}
		Vec3 npc = npc(client, player);
		LivingEntity body = body(client, npc);
		if (body == null) return; // not loaded yet
		if (tries > 0 && !clicked && flat(player.position(), npc) > NEAR[tries % NEAR.length] + 0.3) { // someone was in the way
			walker.go(client, player, PathFinder.Goal.place(npc.x, npc.y, npc.z, NEAR[tries % NEAR.length]), npc, null, null);
			return;
		}
		walker.release(client);
		if (aim == null) {
			aim = aim(body);
			wait = age() + 60;
		}
		if (!walker.lookAtBlock(player, aim, false)) return;
		if (tick < swapAt - 20) {
			wait = age() + 60;
			return;
		}
		if (!clicked && click(client, npc)) return;
		if (age() > wait) {
			clicked = false;
			aim = null;
			tries++;
		}
	}

	private static AbstractContainerScreen<?> menu(Minecraft client) {
		return client.gui.screen() instanceof AbstractContainerScreen<?> screen
				&& screen.getTitle().getString().contains("SkyBlock Hub Selector") ? screen : null;
	}

	private static List<Hubs.Hub> read(AbstractContainerScreen<?> menu) {
		List<Hubs.Hub> list = new ArrayList<>();
		for (Slot slot : menu.getMenu().slots) {
			if (slot.container instanceof Inventory || !slot.hasItem()) continue;
			StringBuilder text = new StringBuilder();
			var lore = slot.getItem().get(DataComponents.LORE);
			if (lore != null) {
				for (var line : lore.lines()) text.append(plain(line.getString())).append('\n');
			}
			Hubs.Hub hub = Hubs.Hub.read(slot.index, plain(slot.getItem().getHoverName().getString()), text.toString());
			if (hub != null) list.add(hub);
		}
		return list;
	}

	private static String plain(String text) {
		return text.replaceAll("§.", "");
	}

	/** Moves the mouse to the next hub and clicks it. */
	private void pick(Minecraft client, AbstractContainerScreen<?> menu) {
		if (menu == null) { // closed
			going = null;
			enter(State.TALK);
			return;
		}
		if (age() < (fast() ? 2 : 4)) return; // the items come a little after the menu
		List<Hubs.Hub> list = read(menu);
		if (list.isEmpty()) {
			if (age() > 100) quit(client, "the Hub Selector shows no hubs");
			return;
		}
		for (Hubs.Hub hub : list) {
			if (!hub.here()) continue;
			if (here.isEmpty() && restUntil > 0) hubs.rest(hub.id(), restUntil);
			here = hub.id();
			hereNumber = hub.number();
		}
		if (age() < 10 && list.stream().noneMatch(Hubs.Hub::here)) return; // not all there yet
		Set<Integer> skip = Hubs.numbers(AutoFarmer.config.batSkip);
		if (skip == null) skip = Set.of();
		Hubs.Hub chosen = null;
		for (Hubs.Hub hub : list) {
			// stay with the one the mouse is going to, unless it filled up
			if (pointer.at(hub.slot()) && going != null && hub.id().equals(going.id()) && !hub.full() && !hub.here()) chosen = hub;
		}
		if (chosen == null) {
			chosen = hubs.next(list, skip, hereNumber, Math.max(tick, swapAt) + 40);
			if (chosen == null) {
				if (age() > 200) quit(client, skip.isEmpty() ? "all the other hubs are full" : "all the hubs that you don't skip are full");
				return;
			}
			going = chosen;
			pointer.moveTo(menu, menu.getMenu().getSlot(chosen.slot()));
			return;
		}
		if (!pointer.ready() || tick < swapAt) return;
		if (asked >= 0) { // still no answer about the firework
			if (tick - asked < 50) return;
			asked = -1;
			if (++misses >= 4) {
				quit(client, "your Bat Fireworks don't launch. Read what the chat says about it");
				return;
			}
		}
		pointer.click();
		clickedAt = tick;
		swapAt = tick + (int) Math.round((fast() ? minGap : AutoFarmer.config.batSwap) * 20);
		enter(State.SWITCH);
	}
}
