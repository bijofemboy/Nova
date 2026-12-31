package autofarmer;

import autofarmer.Commission.Kind;
import autofarmer.Commission.Pos;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.DisplaySlot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Commission mode for the Dwarven Mines: does in the game what CommissionTask decides. */
class Commissions implements CommissionTask.World {
	private static final int SCAN = 12; // how far to look for blocks, and half of it up and down
	private static final int MAX_BLOCKS = 40;
	private static final int LONG_ROUTE = 20000; // the mines have many levels, so plan further ahead
	// what marks the area in the sidebar: the old symbol, and the ones from the server's resource pack
	private static final char[] AREA_ICONS = {'⏣', '\ue067', '\ue020'};
	private static final double[][] FACES = {{0.5, 0.5, 0.5}, {0.5, 0.95, 0.5}, {0.5, 0.05, 0.5},
			{0.05, 0.5, 0.5}, {0.95, 0.5, 0.5}, {0.5, 0.5, 0.05}, {0.5, 0.5, 0.95}};

	final CommissionTask task = new CommissionTask(this);
	final Walker walker = new Walker();
	final Ability ability = new Ability();
	private int abilityStep; // ticks since it started using the ability, or 0
	private int abilityWait; // ticks of mining with the ability ready, without a good place for it
	private final Warp warp = new Warp(walker, this::select);

	// "Fuel: 2,613/3k" on a drill
	private static final Pattern FUEL = Pattern.compile("Fuel: ([\\d,]+)/([\\d,.]+)(k?)");
	private static final Pattern EMPTY = Pattern.compile("^Your .+ is (close to )?empty! Refuel it");
	private static final double FUEL_WARN = 0.1, FUEL_STOP = 0.01; // parts of a full tank
	private static final int PACKED = 8; // ore blocks close together that make the ability worth it at once
	private static final int CLICKED = 12; // step of using the ability
	private static final int NOT_PACKED = 10 * 20; // ticks to wait for such a place, before using it anywhere

	private final Map<Block, String> ids = new IdentityHashMap<>();
	private int tick;
	private int heldSince;
	private Network map;
	private Pos aimedAt; // the block being mined, and the point on it to look at
	private Vec3 aimPoint;
	private final Random random = new Random();
	private boolean secondAim; // still has to move to a second point on this block, before breaking it
	private boolean shifting; // on the way to that second point
	private boolean hitting;
	private boolean sneaking; // this mode holds the sneak key
	private Pos standFor; // a block that is only in sight while standing up
	private int standSince;
	private List<String> tab = List.of();
	private String zone = "";
	private int lookedAt = -100;
	private boolean fuelWarned;
	private int fuelAt = -100;
	private boolean fuelLow;
	private double fuelLeft = -1; // the last number seen on the drill
	private double emptyAt = -1; // that number when the chat said it is almost empty, or -1

	Commissions() {
		walker.maxNodes = LONG_ROUTE;
		walker.hops = false;
		walker.lookDown = true; // humanized walking, for this mode only
	}

	private static Minecraft client() {
		return Minecraft.getInstance();
	}

	boolean running() {
		return task.running();
	}

	void start(Minecraft client) {
		if (!Farmer.allowed(client) || running()) return;
		AutoFarmer.farmer.stop(client, "waypoint mode stopped");
		AutoFarmer.hunter.stop(client, "hunt mode stopped");
		AutoFarmer.fisher.stop(client, "fishing stopped");
		AutoFarmer.bats.stop(client, "bat fireworks stopped");
		AutoFarmer.crops.stop(client, "farming stopped");
		walker.reset();
		warp.reset();
		lookedAt = fuelAt = -100;
		fuelWarned = false;
		abilityStep = abilityWait = 0;
		ability.start();
		task.start();
	}

	void stop(String reason) {
		task.stop(reason);
	}

	void tick(Minecraft client) {
		tick++;
		walker.tick();
		warp.tick();
		ability.tick();
		learn();
		if (running()) task.tick();
	}

	/** The map of the mines. Read when it is first needed. */
	Network map() {
		if (map == null) map = Config.loadMap();
		return map;
	}

	/** Remembers where you walk in the mines, also while this mode is off. */
	private void learn() {
		if (!ready() || !inMines()) return;
		map().walked(position(), client().player.onGround());
		if (map.changed && tick % 1200 == 0) Config.saveMap(map);
	}

	// ---- reading the game ----

	/** Reads the tab list and the sidebar, twice a second at most. */
	private void look() {
		if (tick - lookedAt < 10) return;
		lookedAt = tick;
		Minecraft client = client();
		tab = List.of();
		zone = "";
		if (client.getConnection() == null || client.level == null) return;

		List<PlayerInfo> entries = new ArrayList<>(client.getConnection().getOnlinePlayers());
		// the same order as on the screen
		entries.sort(Comparator.<PlayerInfo>comparingInt(p -> -p.getTabListOrder())
				.thenComparing(p -> p.getTeam() == null ? "" : p.getTeam().getName())
				.thenComparing(p -> p.getProfile().name(), String::compareToIgnoreCase));
		List<String> lines = new ArrayList<>();
		for (PlayerInfo entry : entries) {
			if (entry.getTabListDisplayName() != null) lines.add(plain(entry.getTabListDisplayName().getString()));
		}
		tab = lines;

		var board = client.level.getScoreboard();
		var sidebar = board.getDisplayObjective(DisplaySlot.SIDEBAR);
		if (sidebar == null) return;
		for (var entry : board.listPlayerScores(sidebar)) {
			var team = board.getPlayersTeam(entry.owner());
			String line = team != null ? team.getPlayerPrefix().getString() + team.getPlayerSuffix().getString()
					: entry.display() != null ? entry.display().getString() : entry.owner();
			line = plain(line);
			for (char icon : AREA_ICONS) {
				int at = line.indexOf(icon);
				if (at >= 0) zone = line.substring(at + 1).strip();
			}
		}
	}

	private static String plain(String text) {
		return text.replaceAll("§.", "").replace('’', '\'');
	}

	@Override
	public boolean ready() {
		return client().player != null && client().level != null;
	}

	@Override
	public boolean healthy() {
		LocalPlayer player = client().player;
		Config config = AutoFarmer.config;
		return player.isAlive() && !(config.healthStop && player.getHealth() < config.minHealth);
	}

	@Override
	public boolean inMines() {
		look();
		for (String line : tab) {
			if (line.strip().startsWith("Area: ")) return line.strip().equals("Area: Dwarven Mines");
		}
		return Commission.AREAS.containsKey(zone) || zone.equals("Dwarven Mines");
	}

	@Override
	public boolean full() {
		if (!AutoFarmer.config.stopWhenFull) return false;
		for (ItemStack stack : client().player.getInventory().getNonEquipmentItems()) {
			if (stack.isEmpty()) return false;
		}
		return true;
	}

	/** Reads how much is left in the drill, once a second. False for a pickaxe without fuel. Warns once at 10%. */
	@Override
	public boolean fuelLow() {
		if (tick - fuelAt < 20) return fuelLow && AutoFarmer.config.fuelStop;
		fuelAt = tick;
		fuelLow = false;
		var lore = client().player.getInventory().getNonEquipmentItems().get(Math.clamp(AutoFarmer.config.toolSlot, 1, 9) - 1).get(DataComponents.LORE);
		if (lore == null) return false;
		for (var line : lore.lines()) {
			Matcher match = FUEL.matcher(plain(line.getString()));
			if (!match.find()) continue;
			double left = Double.parseDouble(match.group(1).replace(",", ""));
			double full = Double.parseDouble(match.group(2).replace(",", "")) * (match.group(3).isEmpty() ? 1 : 1000);
			if (emptyAt >= 0 && left > emptyAt + full * 0.02) emptyAt = -1; // refuelled
			fuelLeft = left;
			fuelLow = left <= full * FUEL_STOP || emptyAt >= 0;
			if (left > full * FUEL_WARN) fuelWarned = false;
			else if (!fuelWarned && !(fuelLow && AutoFarmer.config.fuelStop)) { // else it stops, and says so
				fuelWarned = true;
				alarm();
				say("drill fuel is low: " + match.group(1) + " left. Refuel it soon at a Drill Mechanic");
			}
		}
		return fuelLow && AutoFarmer.config.fuelStop;
	}

	/** A line of chat from the server, without colors. */
	void chat(String text) {
		ability.seen(text);
		// in case the number on the drill is late
		if (EMPTY.matcher(text.strip()).find()) emptyAt = Math.max(0, fuelLeft);
	}

	@Override
	public void alarm() {
		client().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING, 1.5f));
	}

	@Override
	public boolean screenOpen() {
		return client().gui.screen() != null;
	}

	@Override
	public Pos position() {
		return pos(client().player.position());
	}

	@Override
	public boolean grounded() {
		return client().player.onGround() || client().player.isInWater();
	}

	@Override
	public String zone() {
		look();
		return zone;
	}

	@Override
	public List<String> tabLines() {
		look();
		return tab;
	}

	@Override
	public Collection<Kind> allowed() {
		Config config = AutoFarmer.config;
		Set<Kind> kinds = EnumSet.noneOf(Kind.class);
		if (config.doMithril) kinds.add(Kind.MITHRIL);
		if (config.doTitanium) kinds.add(Kind.TITANIUM);
		if (config.doMobs) kinds.addAll(List.of(Kind.SLAY, Kind.PUNCH));
		return kinds;
	}

	@Override
	public void say(String text) {
		Farmer.say(client(), text);
	}

	private static Pos pos(Vec3 v) {
		return new Pos(v.x, v.y, v.z);
	}

	private static Vec3 vec(Pos p) {
		return new Vec3(p.x(), p.y(), p.z());
	}

	// ---- walking ----

	@Override
	public List<Pos> route(String name) {
		List<Pos> route = new ArrayList<>();
		for (double[] p : AutoFarmer.config.saved(Farmer.worldKey(client()), name)) route.add(new Pos(p[0], p[1], p[2]));
		return route;
	}

	@Override
	public double distance(Pos to) {
		return map().distance(position(), to);
	}

	@Override
	public double distance(Pos from, Pos to) {
		return map().distance(from, to);
	}

	@Override
	public boolean canWarp() {
		return AutoFarmer.config.forgeWarp && client().getConnection() != null;
	}

	@Override
	public void warpToForge() {
		client().getConnection().sendCommand("warp forge");
	}

	@Override
	public List<Pos> way(Pos to) {
		return map().way(position(), to);
	}

	@Override
	public Walker.Result walkToBlock(Pos block) {
		attack(false);
		sneak(false);
		abilityStep = 0;
		double x = block.x(), y = block.y(), z = block.z();
		// a place to stand from which the middle of the block is in reach and in sight
		return walker.go(client(), client().player,
				new PathFinder.Goal(x, y, z, x + 1, y + 1, z + 1, y + 0.5, 4, false), vec(block), null, null);
	}

	@Override
	public Walker.Result walk(Pos to, double within, Pos after) {
		attack(false);
		sneak(false);
		if ((after != null || position().distance(to) > 12) && warp.go(client(), client().player)) return Walker.Result.WALKING;
		return walker.go(client(), client().player,
				PathFinder.Goal.place(to.x(), to.y(), to.z(), within), vec(to), null,
				after == null ? null : vec(after));
	}

	@Override
	public void newGoal() {
		walker.newGoal(false);
	}

	@Override
	public void release() {
		walker.release(client());
		attack(false);
		sneak(false);
		aimedAt = null;
		standFor = null;
		abilityStep = 0;
	}

	// ---- mining ----

	private String id(BlockPos pos) {
		return ids.computeIfAbsent(client().level.getBlockState(pos).getBlock(),
				block -> BuiltInRegistries.BLOCK.getKey(block).toString());
	}

	private static BlockPos at(Pos p) {
		return new BlockPos((int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z()));
	}

	@Override
	public String block(Pos pos) {
		return id(at(pos));
	}

	@Override
	public List<Pos> blocks(Collection<String> wanted) {
		Pos here = position();
		BlockPos middle = at(here);
		List<Pos> found = new ArrayList<>();
		for (int x = -SCAN; x <= SCAN; x++) {
			for (int z = -SCAN; z <= SCAN; z++) {
				for (int y = -SCAN / 2; y <= SCAN / 2; y++) {
					BlockPos pos = new BlockPos(middle.getX() + x, middle.getY() + y, middle.getZ() + z);
					if (wanted.contains(id(pos))) found.add(new Pos(pos.getX(), pos.getY(), pos.getZ()));
				}
			}
		}
		found.sort(Comparator.comparingDouble(here::distance));
		// titanium is rare, so never cut it off the list
		List<Pos> kept = new ArrayList<>();
		for (Pos p : found) {
			if (kept.size() < MAX_BLOCKS || block(p).equals(Commission.TITANIUM_BLOCK)) kept.add(p);
		}
		return kept;
	}

	/** A point on the block that can be hit from here, or null. */
	private Vec3 aim(BlockPos pos) {
		for (double[] face : FACES) {
			Vec3 point = new Vec3(pos.getX() + face[0], pos.getY() + face[1], pos.getZ() + face[2]);
			if (hit(pos, point) != null) return point;
		}
		return null;
	}

	/** Where the block is hit when looking at this point, or null if it can't be hit there. Was a part of aim(). */
	private BlockHitResult hit(BlockPos pos, Vec3 point) {
		Minecraft client = client();
		LocalPlayer player = client.player;
		Vec3 eye = player.getEyePosition();
		double reach = Math.min(4.5, player.blockInteractionRange()) - 0.1;
		// a little past the point, so that the ray surely ends inside the block
		Vec3 end = point.add(point.subtract(eye).normalize().scale(0.1));
		BlockHitResult hit = client.level.clip(new ClipContext(eye, end,
				ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos)
				&& hit.getLocation().distanceTo(eye) <= reach ? hit : null;
	}

	/** Another random point on the side of the block that is being looked at, or null if none can be hit. */
	private Vec3 secondPoint(BlockPos pos) {
		BlockHitResult first = hit(pos, aimPoint);
		if (first == null) return null;
		Vec3 from = first.getLocation();
		Direction.Axis axis = first.getDirection().getAxis(); // this coordinate stays the same: it is the side itself
		for (int i = 0; i < Humanizer.SECOND_AIM_TRIES; i++) {
			Vec3 point = new Vec3(axis == Direction.Axis.X ? from.x : pos.getX() + onFace(),
					axis == Direction.Axis.Y ? from.y : pos.getY() + onFace(),
					axis == Direction.Axis.Z ? from.z : pos.getZ() + onFace());
			if (point.distanceTo(from) < Humanizer.SECOND_AIM_MIN_SHIFT) continue;
			BlockHitResult hit = hit(pos, point);
			if (hit != null && hit.getDirection() == first.getDirection()) return point;
		}
		return null;
	}

	private double onFace() {
		return walker.human.between(Humanizer.SECOND_AIM_EDGE, 1 - Humanizer.SECOND_AIM_EDGE);
	}

	@Override
	public boolean canMine(Pos pos) {
		return aim(at(pos)) != null;
	}

	@Override
	public double turn(Pos pos) {
		LocalPlayer player = client().player;
		Vec3 to = new Vec3(pos.x() + 0.5, pos.y() + 0.5, pos.z() + 0.5).subtract(player.getEyePosition()).normalize();
		return to.distanceTo(player.getViewVector(1));
	}

	@Override
	public Pos reachable(List<Pos> blocks) {
		List<PathFinder.Goal> goals = new ArrayList<>();
		for (Pos b : blocks) {
			goals.add(new PathFinder.Goal(b.x(), b.y(), b.z(), b.x() + 1, b.y() + 1, b.z() + 1, b.y() + 0.5, 4, false));
		}
		if (goals.isEmpty()) return null;
		Walker.Route route = walker.route(client(), client().player, goals, 4000);
		return route == null ? null : blocks.get(route.goal());
	}

	/** Looks at the block and holds the left mouse button, from the first time a block is under the crosshair. */
	@Override
	public boolean mine(Pos pos) {
		Minecraft client = client();
		if (!pos.equals(aimedAt) || tick % 10 == 0) { // keep the same point, so that the view stays still
			Vec3 point = aim(at(pos));
			if (point == null && abilityStep > 0) { // stood up for the ability, and this block is only in sight while sneaking
				if (abilityStep <= CLICKED) ability.later();
				abilityStep = 0;
				sneak(AutoFarmer.config.sneakMining && !pos.equals(standFor));
				return true;
			}
			if (point == null) {
				if (sneaking) { // sneaking lowers the eyes: stand up for this block before giving up on it
					standFor = pos;
					standSince = tick;
				}
				if (pos.equals(standFor) && tick - standSince < 5) { // standing up takes a moment
					attack(false);
					sneak(false);
					walker.release(client);
					aimedAt = null;
					return true;
				}
				aimedAt = null; // it walks now, so choose a new point after that: this one may be on the far side
				return false;
			}
			if (!pos.equals(aimedAt)) { // a new block: flip the coin for a second point on it
				aimPoint = point;
				shifting = false;
				secondAim = AutoFarmer.config.randomizedRotations
						&& random.nextInt(100) < AutoFarmer.config.secondAimPercent;
			} else if (hit(at(pos), aimPoint) == null) { // moved: the point is out of sight, but the block isn't
				aimPoint = point;
				secondAim = shifting = false;
			}
			aimedAt = pos;
		}
		walker.newGoal(false);
		walker.release(client);
		sneak(AutoFarmer.config.sneakMining && !pos.equals(standFor));
		boolean ready = select(AutoFarmer.config.toolSlot - 1);
		// was lookAtPoint: now a timed, curved turn that ends on the same angle
		boolean landed = walker.lookAtBlock(client.player, aimPoint, shifting);
		if (landed && secondAim) {
			Vec3 second = shifting ? null : secondPoint(at(pos));
			if (second != null) { // the first turn is done: from the next tick on, shift to the second point
				aimPoint = second;
				shifting = true;
			} else { // the shift is done too, or there is no other point to shift to
				secondAim = shifting = false;
			}
		}
		hitting = client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
				&& hit.getBlockPos().equals(at(pos));
		if (useAbility(pos, ready && landed)) return true;
		// Starts on the first block once it is aimed at. After that the key stays down while the view moves on to the
		// next blocks, until release() or walking lets go of it.
		boolean holding = client.options.keyAttack.isDown();
		attack(ready && (holding || hitting && !secondAim));
		return true;
	}

	/**
	 * Clicks the right mouse button once when the pickaxe ability is ready and the ore is under the crosshair. Lets go
	 * of the other keys for that, because the game ignores the click while a block is being broken. True while busy.
	 */
	private boolean useAbility(Pos pos, boolean aimed) {
		if (abilityStep == 0) {
			if (!AutoFarmer.config.useAbility || !aimed || !hitting || !ability.ready()) return false;
			// Pickobulus breaks what is around the spot it hits, so aim it at a place with a lot of ore
			if (++abilityWait < NOT_PACKED && oreAround(at(pos)) < PACKED) return false;
			abilityWait = 0;
		}
		attack(false);
		sneak(false);
		abilityStep++;
		if (abilityStep >= 4 && abilityStep <= CLICKED && hitting) { // standing up moves the view a little
			use();
			ability.asked();
			abilityStep = CLICKED + 1;
		} else if (abilityStep == CLICKED) { // something is in the way from up here: try again at another block
			ability.later();
			abilityStep = 0;
		} else if (abilityStep > CLICKED + 3) abilityStep = 0;
		return true;
	}

	private int oreAround(BlockPos middle) {
		int ore = 0;
		for (BlockPos pos : BlockPos.betweenClosed(middle.offset(-2, -2, -2), middle.offset(2, 2, 2))) {
			String id = id(pos);
			if (Commission.MITHRIL_BLOCKS.contains(id) || id.equals(Commission.TITANIUM_BLOCK)) ore++;
		}
		return ore;
	}

	@Override
	public boolean hitting() {
		return hitting;
	}

	private static void attack(boolean on) {
		hold(client().options.keyAttack, on);
	}

	/** Holds the sneak key, or lets go of it if this mode was holding it: never of your own key press. */
	private void sneak(boolean on) {
		if (on || sneaking) hold(client().options.keyShift, on);
		sneaking = on;
	}

	static void hold(KeyMapping key, boolean on) {
		if (key.isDown() == on) return;
		key.setDown(on);
		if (key.isDown() != on) key.setDown(!on); // this key is set to "toggle" in the controls
	}

	/** Switches to a hotbar slot (0 to 8). True once it is selected. */
	private boolean select(int slot) {
		Inventory inventory = client().player.getInventory();
		if (inventory.getSelectedSlot() == slot) return tick - heldSince > 3;
		inventory.setSelectedSlot(slot); // not with the number key: that may be bound to something else
		heldSince = tick;
		return false;
	}

	// ---- mobs ----

	@Override
	public void hunt(String mob) {
		attack(false);
		sneak(false);
		if (select(AutoFarmer.config.slotFor(mob) - 1)) AutoFarmer.hunter.hunt(mob);
	}

	@Override
	public void stopHunting() {
		AutoFarmer.hunter.stopHunt(client());
	}

	@Override
	public boolean hasTarget() {
		return AutoFarmer.hunter.target() != null;
	}

	@Override
	public int kills() {
		return Stats.allKills;
	}

	@Override
	public int hits() {
		return Stats.allHits;
	}

	// ---- handing in ----

	private int pigeonSlot() {
		if (!AutoFarmer.config.usePigeon) return -1;
		List<ItemStack> items = client().player.getInventory().getNonEquipmentItems();
		for (int slot = 0; slot < 9; slot++) {
			if (items.get(slot).getHoverName().getString().contains("Royal Pigeon")) return slot;
		}
		return -1;
	}

	@Override
	public boolean hasPigeon() {
		return pigeonSlot() >= 0;
	}

	@Override
	public boolean usePigeon() {
		int slot = pigeonSlot();
		if (slot < 0 || !select(slot)) return false;
		use();
		return true;
	}

	/** The same as clicking the right mouse button once. */
	private static void use() {
		KeyMapping.click(KeyMappingHelper.getBoundKeyOf(client().options.keyUse));
	}

	@Override
	public boolean clickNpc(Pos near) {
		Minecraft client = client();
		Vec3 spot = vec(near);
		LivingEntity npc = null;
		for (Entity entity : client.level.entitiesForRendering()) {
			if (!Farmer.canTarget(entity) || entity.position().distanceTo(spot) > 4) continue;
			if (npc == null || entity.position().distanceTo(spot) < npc.position().distanceTo(spot)) {
				npc = (LivingEntity) entity;
			}
		}
		if (npc == null) return false;
		walker.lookAt(client.player, npc, 0, 0, 0);
		// the name above an NPC is an entity of its own, and clicking it works too
		if (!(client.hitResult instanceof EntityHitResult hit)
				|| hit.getEntity().position().distanceTo(npc.position()) > 1.5) return false;
		use();
		return true;
	}

	private static AbstractContainerScreen<?> container() {
		return client().gui.screen() instanceof AbstractContainerScreen<?> screen ? screen : null;
	}

	@Override
	public List<CommissionTask.Item> menu() {
		AbstractContainerScreen<?> screen = container();
		if (screen == null) return null;
		String title = screen.getTitle().getString().toLowerCase();
		if (!title.contains("commission") && !title.contains("emissary")) return null;
		List<CommissionTask.Item> items = new ArrayList<>();
		for (Slot slot : screen.getMenu().slots) {
			if (slot.container instanceof Inventory || !slot.hasItem()) continue;
			StringBuilder text = new StringBuilder();
			var lore = slot.getItem().get(DataComponents.LORE);
			if (lore != null) {
				for (var line : lore.lines()) text.append(plain(line.getString())).append('\n');
			}
			items.add(new CommissionTask.Item(slot.index, text.toString()));
		}
		return items;
	}

	@Override
	public void clickSlot(int slot) {
		AbstractContainerScreen<?> screen = container();
		if (screen == null) return;
		client().gameMode.handleContainerInput(screen.getMenu().containerId, slot, 0, ContainerInput.PICKUP, client().player);
	}

	@Override
	public void closeMenu() {
		if (container() != null) client().player.closeContainer();
	}
}
