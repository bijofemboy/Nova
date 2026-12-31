package autofarmer;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/** Shows what is in the inventory while playing, without opening it. */
class InventoryHud {
	static final String[] PLACES = {"Top left", "Middle left", "Bottom left", "Top right", "Middle right", "Bottom right"};
	private static final int SLOT = 18, EDGE = 4, GAP = 3; // GAP: between the inventory and the hotbar

	static void draw(GuiGraphicsExtractor graphics, DeltaTracker delta) {
		Config config = AutoFarmer.config;
		Minecraft client = Minecraft.getInstance();
		if (!config.showInventory || client.player == null || client.gui.screen() != null) return;
		int w = 9 * SLOT + 2 * EDGE, h = 4 * SLOT + GAP + 2 * EDGE;
		int place = Math.floorMod(config.inventoryPlace, PLACES.length);
		boolean right = place >= 3;
		int x = right ? graphics.guiWidth() - w - 6 : 6;
		int y = switch (place % 3) {
			case 0 -> 6 + Hud.taken(right, false);
			case 1 -> (graphics.guiHeight() - h) / 2;
			default -> graphics.guiHeight() - h - 6 - Hud.taken(right, true);
		};

		Theme theme = Theme.current();
		Draw.overlay(graphics, x, y, w, h, theme);
		Inventory inventory = client.player.getInventory();
		for (int row = 0; row < 4; row++) {
			for (int column = 0; column < 9; column++) {
				boolean hotbar = row == 3;
				int slot = hotbar ? column : 9 + row * 9 + column; // the hotbar comes first in the game's own order
				int sx = x + EDGE + column * SLOT, sy = y + EDGE + row * SLOT + (hotbar ? GAP : 0);
				if (hotbar && slot == inventory.getSelectedSlot()) Draw.round(graphics, sx, sy, SLOT, SLOT, 4, theme.accent);
				Draw.round(graphics, sx + 1, sy + 1, SLOT - 2, SLOT - 2, 3, Theme.alpha(theme.field(), 0xD0));
				ItemStack stack = inventory.getItem(slot);
				if (stack.isEmpty()) continue;
				graphics.item(stack, sx + 1, sy + 1);
				graphics.itemDecorations(client.font, stack, sx + 1, sy + 1);
			}
		}
	}
}
