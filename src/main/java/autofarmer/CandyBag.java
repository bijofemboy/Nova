package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pings when the Trick or Treat Bag is full. The game says nothing about that, but from then on candy ends up in the
 * inventory instead of in the bag. After you looked into the bag, it also counts along, and knows it by itself.
 */
class CandyBag {
	static final int SLOTS = 27, STACK = 64;
	private static final String BAG = "Trick or Treat Bag";
	private static final Pattern PURPLE = Pattern.compile("^You received ([\\d,]+) Purple Cand");
	private static final Pattern FULL = Pattern.compile("(?i)^your (trick or treat|candy) bag is full");
	private static final int REST = 20; // ticks after a menu was open: candy may come from there

	private int tick;
	private int menuAt = -REST;
	private int before = -1; // candy in the inventory, or -1: not known yet
	private int purple = -1, green; // in the bag, since you last opened it, or -1
	private boolean full;
	private int dings;

	/** A line of chat from the server, without colors. */
	void chat(String text) {
		Matcher match = PURPLE.matcher(text.strip());
		if (match.find() && purple >= 0) {
			purple += Integer.parseInt(match.group(1).replace(",", ""));
			if (slots(purple) + slots(green) > SLOTS || slots(purple) + slots(green) == SLOTS && purple % STACK == 0) ping();
		}
		if (FULL.matcher(text.strip()).find()) ping();
	}

	private static int slots(int candy) {
		return (candy + STACK - 1) / STACK;
	}

	void tick(Minecraft client) {
		tick++;
		if (dings > 0 && tick % 8 == 0) {
			dings--;
			client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING, dings % 2 == 0 ? 2f : 1.5f));
		}
		if (client.player == null || client.level == null) return;
		if (client.gui.screen() instanceof AbstractContainerScreen<?> screen) {
			menuAt = tick;
			if (screen.getTitle().getString().contains(BAG)) look(screen);
		}
		int now = 0;
		boolean bag = false;
		for (ItemStack stack : client.player.getInventory().getNonEquipmentItems()) {
			if (stack.isEmpty()) continue;
			String name = name(stack);
			if (name.contains(BAG)) bag = true;
			if (name.equals("Purple Candy") || name.equals("Green Candy")) now += stack.getCount();
		}
		if (!bag) return; // also right after going to another server, before the items are there
		if (tick - menuAt >= REST && before >= 0 && now > before) ping();
		else if (now < before && tick - menuAt < REST) full = false; // you took some away: tell it again next time
		before = now;
	}

	private static String name(ItemStack stack) {
		return stack.getHoverName().getString().replaceAll("§.", "").strip();
	}

	/** Counts what is in the bag while you have it open. */
	private void look(AbstractContainerScreen<?> screen) {
		int p = 0, g = 0, other = 0;
		for (Slot slot : screen.getMenu().slots) {
			if (slot.container instanceof Inventory || !slot.hasItem()) continue;
			String name = name(slot.getItem());
			if (name.equals("Purple Candy")) p += slot.getItem().getCount();
			else if (name.equals("Green Candy")) g += slot.getItem().getCount();
			else other++;
		}
		if (p + g + other == 0) return; // the items come a little after the menu
		purple = p;
		green = g;
		if (slots(p) + slots(g) < SLOTS) full = false;
	}

	/** Once, until there is room again. */
	private void ping() {
		if (full) return;
		full = true;
		if (!AutoFarmer.config.bagPing) return;
		dings = 6;
		Farmer.say(Minecraft.getInstance(), "§6§lyour Trick or Treat Bag is full!§r Candy goes to your inventory now");
	}
}
