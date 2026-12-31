package nova;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

public class Nova implements ClientModInitializer {
	static Config config;
	static final Farmer farmer = new Farmer();
	static final Hunter hunter = new Hunter();
	static final Fisher fisher = new Fisher();
	static final Crops crops = new Crops();
	static final Bats bats = new Bats();
	static final CandyBag bag = new CandyBag();
	static final Commissions commissions = new Commissions();
	private static boolean openMenu;
	static KeyMapping menuKey;

	@Override
	public void onInitializeClient() {
		config = Config.load();
		crops.register();
		menuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.autofarmer.menu", // the old name, so a changed key stays
				InputConstants.KEY_K, KeyMapping.Category.MISC));

		LevelRenderEvents.BEFORE_GIZMOS.register(context -> WaypointRenderer.draw());
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> bats.pointer.frame());
		LevelRenderEvents.BEFORE_GIZMOS.register(context -> RouteRenderer.draw());
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("nova", "stats"), Hud::draw);
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("nova", "inventory"), InventoryHud::draw);

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			for (String name : new String[] {"nova", "autofarmer"}) // the old command keeps working
				dispatcher.register(ClientCommands.literal(name)
						.executes(context -> {
							openMenu = true; // opened next tick, after the chat box has closed
							return 1;
						})
						.then(ClientCommands.literal("skip").executes(context -> {
							farmer.skip(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("hunt").executes(context -> {
							hunter.start(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("fish").executes(context -> {
							fisher.start(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("farm").executes(context -> {
							crops.start(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("bats").executes(context -> {
							bats.start(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("commissions").executes(context -> {
							commissions.start(Minecraft.getInstance());
							return 1;
						}))
						.then(ClientCommands.literal("stop").executes(context -> {
							stopAll(Minecraft.getInstance());
							return 1;
						})));
		});

		LevelRenderEvents.BEFORE_GIZMOS.register(context -> Markers.draw(Minecraft.getInstance()));

		ClientReceiveMessageEvents.TITLE.register(ScreenText::seen);
		ClientReceiveMessageEvents.SUBTITLE.register(ScreenText::seen);
		ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
			if (overlay) ScreenText.seen(message);
			else {
				String text = message.getString().replaceAll("§.", "");
				commissions.chat(text);
				bats.chat(text);
				bag.chat(text);
			}
		});

		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			if (commissions.map().changed) Config.saveMap(commissions.map());
		});

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (menuKey.consumeClick()) openMenu = true;
			if (openMenu) {
				openMenu = false;
				client.gui.setScreen(new FarmerScreen());
			}
			commissions.tick(client); // first, because it steers the hunter
			farmer.tick(client);
			hunter.tick(client);
			fisher.tick(client);
			crops.tick(client);
			bats.tick(client);
			bag.tick(client);
			// the game lowers the frame rate after a minute without input, but a running mode is not being away
			if (running()) client.getFramerateLimitTracker().onInputReceived();
			Stats.tick(running());
			TestLog.tick(client);
		});
	}

	/** False for a click that would break something else than a crop while farming. */
	public static boolean mayClick() {
		return !crops.running || crops.mayBreak();
	}

	/** Whether the held mouse button may break blocks. caught: the game has caught the mouse, so normally it may. */
	public static boolean mayMine(boolean caught) {
		return crops.running ? crops.mayBreak() : caught || mining();
	}

	/** True while commission or farming mode works the mouse button by itself. */
	public static boolean mining() {
		return commissions.running() || crops.running;
	}

	static boolean running() {
		return commissions.running() || farmer.running || hunter.running || fisher.running || crops.running || bats.running;
	}

	static String status() {
		return commissions.running() ? "Commissions" : farmer.running ? "Waypoints" : hunter.running ? "Hunting" : fisher.running ? "Fishing" : crops.running ? "Farming" : bats.running ? "Bat fireworks" : "Stopped";
	}

	static void stopAll(Minecraft client) {
		commissions.stop("stopped");
		hunter.stop(client, "stopped");
		fisher.stop(client, "stopped");
		farmer.stop(client, "stopped");
		crops.stop(client, "stopped");
		bats.stop(client, "stopped");
	}
}
