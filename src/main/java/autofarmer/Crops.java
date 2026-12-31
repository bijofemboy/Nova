package autofarmer;

import net.fabricmc.fabric.api.event.client.player.ClientPlayerBlockBreakEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.ToggleKeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.Collections;
import java.util.List;
import java.util.Set;

/** Farming mode: does in the game what CropTask decides. */
class Crops implements CropTask.World {
	private static final Set<String> CROPS = Set.of("wheat", "carrots", "potatoes", "beetroots", "nether_wart", "sugar_cane",
			"melon", "pumpkin", "carved_pumpkin", "cactus", "cactus_flower", "cocoa", "red_mushroom", "brown_mushroom",
			"red_mushroom_block", "brown_mushroom_block", "mushroom_stem", "sunflower", "rose_bush");
	private static final Set<String> GROWING = Set.of("wheat", "carrots", "potatoes", "beetroots", "nether_wart", "cocoa");
	private static final Set<String> STACKED = Set.of("sugar_cane", "cactus"); // grow back from the lowest one
	private static final double STEP = 0.6; // what the player can walk up
	private static final double PART = 0.2; // a smaller part of a step sideways doesn't count
	private static final double ROOM = 0.45; // a row is 0.4 blocks wider than the player, so that much doesn't mean there is a way
	private static final int DEEP = 40; // blocks down without anything: not a lower row, but nothing
	private static final float TURN = 12; // degrees a tick, to the saved view

	final CropTask task = new CropTask(this);
	boolean running;
	int broken;
	private int activeTicks;
	private boolean paused;
	private boolean turning;
	private int gap;
	private int ignored; // ticks in which a held key did nothing
	private int turnedFor;
	private boolean lost; // stopped because the world was gone
	private int elsewhere; // ticks outside the Garden
	private float yaw, pitch;
	private Config.CropKeys keys = Config.CropKeys.AD;

	void register() {
		ClientPlayerBlockBreakEvents.AFTER.register((level, player, pos, state) -> {
			if (running && crop(state)) broken++;
		});
	}

	private static boolean crop(BlockState state) {
		String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		return CROPS.contains(name);
	}

	/**
	 * True if what is under the crosshair may be broken: only crops. Between the rows it looks at the ground or a wall,
	 * and would dig through the farm.
	 */
	boolean mayBreak() {
		Minecraft client = client();
		return client.level != null && client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
				&& ripe(client.level, hit.getBlockPos());
	}

	/** Leaves young plants alone, and the lowest block of cane and cactus, or the whole plant would be gone. */
	private static boolean ripe(Level level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		if (!crop(state)) return false;
		String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		if (STACKED.contains(name)) return level.getBlockState(pos.below()).is(state.getBlock());
		if (GROWING.contains(name)) {
			for (Property<?> property : state.getProperties()) {
				if (property instanceof IntegerProperty age && age.getName().equals("age")) {
					return state.getValue(age).equals(Collections.max(age.getPossibleValues()));
				}
			}
		}
		return true;
	}

	private static Minecraft client() {
		return Minecraft.getInstance();
	}

	private static LocalPlayer player() {
		return client().player;
	}

	void start(Minecraft client) {
		if (!Farmer.allowed(client) || running) return;
		Config config = AutoFarmer.config;
		if (elsewhere()) {
			Farmer.say(client, "farming only works in the Garden");
			return;
		}
		if (config.cropSlot > 0 && client.player.getInventory().getItem(Math.min(config.cropSlot, 9) - 1).isEmpty()) {
			Farmer.say(client, "hotbar slot " + config.cropSlot + " is empty. Put your hoe there, or change Hoe slot in the Farming tab");
			return;
		}
		AutoFarmer.commissions.stop("commissions stopped");
		AutoFarmer.farmer.stop(client, "waypoint mode stopped");
		AutoFarmer.hunter.stop(client, "hunt mode stopped");
		AutoFarmer.fisher.stop(client, "fishing stopped");
		AutoFarmer.bats.stop(client, "bat fireworks stopped");
		LocalPlayer player = client.player;
		yaw = (float) (config.cropView ? config.cropYaw : straight(player.getYRot()));
		pitch = config.cropView ? (float) config.cropPitch : player.getXRot();
		keys = config.cropKeys();
		broken = 0;
		activeTicks = 0;
		elsewhere = 0;
		gap = config.cropGap;
		ignored = 0;
		paused = false;
		turning = true;
		turnedFor = 0;
		task.warps = 0;
		running = true;
		Farmer.say(client, "farming started. To stop: press " + AutoFarmer.menuKey.getTranslatedKeyMessage().getString() + ", then STOP farming"
				+ (ends().isEmpty() ? ". No end spot saved, so it can't warp back at the end" : ""));
	}

	void stop(Minecraft client, String reason) {
		if (!running) return;
		running = false;
		task.stop();
		Farmer.say(client, reason);
	}

	@Override
	public void stopped(String why) {
		running = false;
		hold(CropTask.NONE, false, false); // again, now it doesn't sneak at an edge anymore
		alarm();
		Farmer.say(client(), "stopped: " + why);
	}

	/** Stops by itself: with a sound. */
	private void quit(String why) {
		task.stop();
		stopped(why);
	}

	private static void alarm() {
		client().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING, 1.5f));
	}

	/** True if the tab list says that this is not the Garden. Without a tab list it can't tell. */
	static boolean elsewhere() {
		for (String line : AutoFarmer.commissions.tabLines()) {
			String text = line.strip();
			if (text.startsWith("Area: ")) return !text.equals("Area: Garden") && !text.equals("Area: The Garden");
		}
		return false;
	}

	List<double[]> ends() {
		return AutoFarmer.config.cropEnds(Farmer.worldKey(client()));
	}

	void reset() {
		broken = 0;
		activeTicks = 0;
	}

	/** What it is doing, for the box on the screen. */
	String status() {
		return turning ? "Turning to the view" : task.status();
	}

	/** Straightens a view that is almost straight, or it would drift out of the row. Diagonal ones count too. */
	static double straight(float yaw) {
		double view = Mth.wrapDegrees(yaw), near = Math.round(view / 45) * 45;
		return Math.abs(view - near) <= 4 ? near : Math.round(view * 100) / 100.0;
	}

	/** Crops per hour while it was running. */
	long perHour() {
		return activeTicks < 200 ? 0 : broken * 72000L / activeTicks;
	}

	void tick(Minecraft client) {
		if (lost && client.player != null) {
			lost = false;
			Farmer.say(client, "farming stopped: you left the server or were moved to another one");
		}
		if (!running) return;
		LocalPlayer player = client.player;
		Config config = AutoFarmer.config;
		if (player == null || client.level == null) { // left the server
			running = false;
			task.stop();
			alarm();
			lost = true; // there is no chat to say it in yet
			return;
		}
		if (!player.isAlive()) {
			quit("you died");
			return;
		}
		if (config.healthStop && player.getHealth() < config.minHealth) {
			quit("health too low");
			return;
		}
		elsewhere = elsewhere() ? elsewhere + 1 : 0;
		if (elsewhere > 100) {
			quit("not in the Garden");
			return;
		}
		if (client.gui.screen() != null) { // you opened a menu or the chat
			if (!paused) hold(CropTask.NONE, false, false);
			paused = true;
			return;
		}
		if (paused) {
			paused = false;
			task.resume();
		}
		if (config.cropSlot > 0) player.getInventory().setSelectedSlot(Math.min(config.cropSlot, 9) - 1);
		if (player.getAbilities().flying) { // the same as pressing jump twice
			player.getAbilities().flying = false;
			player.onUpdateAbilities();
		}
		look(player);
		if (turning) {
			// after a warp too: the first steps have to go the right way
			if (++turnedFor < 60 && (Math.abs(Mth.wrapDegrees(yaw - player.getYRot())) > 0.01 || !player.onGround())) return;
			turning = false;
			task.start(keys != Config.CropKeys.WS, gap);
		}
		if (!running) return;
		activeTicks++;
		task.tick();
		if (running && ignored > 40) quit("another mod controls your movement keys. Turn off Custom Keybinds in SkyHanni's Garden settings");
	}

	/** Turns to the saved view, and stays on it exactly. */
	private void look(LocalPlayer player) {
		float turn = Mth.wrapDegrees(yaw - player.getYRot());
		player.setYRot(player.getYRot() + Mth.clamp(turn, -TURN, TURN));
		player.setXRot(player.getXRot() + Mth.clamp(pitch - player.getXRot(), -TURN, TURN));
	}

	// ---- for the task ----

	@Override
	public double x() {
		return player().getX();
	}

	@Override
	public double y() {
		return player().getY();
	}

	@Override
	public double z() {
		return player().getZ();
	}

	@Override
	public boolean ground() {
		return player().onGround() || player().isInWater();
	}

	@Override
	public double dirX(int dir) {
		return -Math.sin(angle(dir));
	}

	@Override
	public double dirZ(int dir) {
		return Math.cos(angle(dir));
	}

	private double angle(int dir) {
		int side = keys == Config.CropKeys.W_AD ? 45 : 90; // holding W too, it goes diagonally
		int turn = dir == CropTask.LEFT ? -side : dir == CropTask.RIGHT ? side : dir == CropTask.BACK ? 180 : 0;
		return Math.toRadians(yaw + turn);
	}

	@Override
	public boolean open(int dir, boolean alongX) {
		return free(player().getBoundingBox().deflate(0.001), dir, alongX, ROOM);
	}

	private boolean free(AABB box, int dir, boolean alongX, double far) {
		double part = alongX ? dirX(dir) : dirZ(dir);
		if (Math.abs(part) < PART) return false;
		double by = Math.signum(part) * far;
		AABB there = alongX ? box.move(by, 0, 0) : box.move(0, 0, by);
		if (!empty(there) && !step(box, there, STEP) && !step(box, there, 0.13)) return false;
		// at an edge the player stands with only a corner on the floor
		return floor(there.minX, there.minY, there.minZ) || floor(there.maxX, there.minY, there.minZ)
				|| floor(there.minX, there.minY, there.maxZ) || floor(there.maxX, there.minY, there.maxZ);
	}

	private static boolean step(AABB box, AABB there, double up) {
		return empty(there.move(0, up, 0)) && empty(box.move(0, up, 0));
	}

	private static boolean empty(AABB box) {
		return client().level.noCollision(player(), box);
	}

	@Override
	public double run(int dir, boolean alongX, double most) {
		double part = alongX ? dirX(dir) : dirZ(dir);
		if (Math.abs(part) < PART) return 0;
		AABB box = player().getBoundingBox().deflate(0.001);
		double step = Math.signum(part) * 0.5;
		for (int i = 0; i < most * 2; i++) {
			if (!free(box, dir, alongX, 0.5)) return i * 0.5;
			box = alongX ? box.move(step, 0, 0) : box.move(0, 0, step);
		}
		return most;
	}

	@Override
	public int axis() {
		if (keys != Config.CropKeys.W_AD) return CropTask.NONE;
		double right = Math.toRadians(yaw + 90);
		return Math.abs(Math.sin(right)) >= Math.abs(Math.cos(right)) ? 0 : 1; // sideways from the view
	}

	@Override
	public boolean fast() {
		if (player().isInWater() && player().getAttributeValue(Attributes.WATER_MOVEMENT_EFFICIENCY) < 0.3) return false; // slow without Depth Strider
		return player().getAttributeValue(Attributes.MOVEMENT_SPEED) / (player().isSprinting() ? 1.3 : 1) > 0.13;
	}

	@Override
	public double endDistance() {
		double best = Double.MAX_VALUE;
		for (double[] end : ends()) {
			if (Math.abs(end[1] - y()) < 1.2) best = Math.min(best, Math.hypot(end[0] - x(), end[2] - z()));
		}
		return best;
	}

	@Override
	public int broken() {
		return broken;
	}

	@Override
	public void hold(int dir, boolean attack, boolean slow) {
		Options options = client().options;
		boolean side = dir == CropTask.LEFT || dir == CropTask.RIGHT;
		press(options.keyLeft, dir == CropTask.LEFT);
		press(options.keyRight, dir == CropTask.RIGHT);
		press(options.keyUp, dir == CropTask.FRONT || side && keys == Config.CropKeys.W_AD);
		press(options.keyDown, dir == CropTask.BACK);
		press(options.keyShift, slow || running && player() != null && (onEdge() || dir != CropTask.NONE && nothingBelow(dir))); // sneaking doesn't fall off
		press(options.keyAttack, attack);
		press(options.keyJump, false);
		press(options.keySprint, false);
		ignored = dir != CropTask.NONE && !options.keyLeft.isDown() && !options.keyRight.isDown() && !options.keyUp.isDown()
				&& !options.keyDown.isDown() ? ignored + 1 : 0;
	}

	/** True if a part of the player hangs over nothing. */
	private boolean onEdge() {
		AABB box = player().getBoundingBox();
		return !floor(box.minX, box.minY, box.minZ) || !floor(box.maxX, box.minY, box.minZ)
				|| !floor(box.minX, box.minY, box.maxZ) || !floor(box.maxX, box.minY, box.maxZ);
	}

	/** True if there is no floor a little further on, not even a deep one: the edge of an open platform. */
	private boolean nothingBelow(int dir) {
		return nothingBelow(dirX(dir), dirZ(dir)) || nothingBelow(dirX(dir), 0) || nothingBelow(0, dirZ(dir)); // it may slide along a wall
	}

	private boolean nothingBelow(double partX, double partZ) {
		if (Math.hypot(partX, partZ) < PART) return false;
		AABB body = player().getBoundingBox().deflate(0.001).move(0, STEP, 0);
		for (double far = 0.5; far <= 3; far += 0.5) {
			if (!empty(body.move(partX * far, 0, partZ * far))) return false; // a wall comes first
			if (!floor(x() + partX * far, y(), z() + partZ * far)) return true;
		}
		return false;
	}

	private static boolean floor(double x, double y, double z) {
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int top = Mth.floor(y + 0.5);
		for (int down = 0; down <= DEEP; down++) {
			pos.set(Mth.floor(x), top - down, Mth.floor(z));
			BlockState state = client().level.getBlockState(pos);
			if (!state.isAir() && !state.getCollisionShape(client().level, pos).isEmpty()) return true;
		}
		return false;
	}

	private static void press(KeyMapping key, boolean on) {
		// a key set to "toggle" comes back when a menu closes, unless it is told not to
		if (!on && key instanceof ToggleKeyMapping toggle) toggle.shouldRestoreStateOnScreenClosed();
		Commissions.hold(key, on);
	}

	@Override
	public void warp() {
		if (client().getConnection() != null) client().getConnection().sendCommand("warp garden");
	}
}
