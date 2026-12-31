package autofarmer;

import autofarmer.mixin.ContainerScreenAccessor;
import autofarmer.mixin.MouseAccessor;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.world.inventory.Slot;

import java.util.Random;

/** Moves the game's idea of the mouse pointer over a menu to a slot, rests on it and presses the left button. */
class Pointer {
	private static final double BASE_MS = 180, PER_STEP_MS = 75; // further away and smaller takes longer
	private static final double SLOT = 16; // pixels

	boolean fast;
	private final Random random = new Random();
	private AbstractContainerScreen<?> screen; // the menu it is working in, or null
	private int slot = -1;
	private double toX, toY; // where on the slot, from its corner
	private double fromX, fromY; // in pixels of the menus, like the target
	private double bend1, bend2;
	private long started; // nanoseconds
	private double time; // milliseconds
	private double rest;
	private long pressed; // or 0

	void reset() {
		if (pressed != 0) release();
		screen = null;
		slot = -1;
	}

	/** True while it is on its way to this slot, or on it. */
	boolean at(int slot) {
		return screen != null && this.slot == slot;
	}

	/** Starts moving from where the pointer is now. */
	void moveTo(AbstractContainerScreen<?> screen, Slot target) {
		Minecraft client = Minecraft.getInstance();
		Window window = client.getWindow();
		this.screen = screen;
		slot = target.index;
		fromX = client.mouseHandler.getScaledXPos(window);
		fromY = client.mouseHandler.getScaledYPos(window);
		toX = 3 + random.nextDouble() * (SLOT - 6);
		toY = 3 + random.nextDouble() * (SLOT - 6);
		double far = Math.hypot(x(target) - fromX, y(target) - fromY);
		time = BASE_MS + PER_STEP_MS * Math.log(1 + far / SLOT) / Math.log(2) + random.nextDouble() * 140;
		rest = 110 + random.nextDouble() * 200;
		if (fast) {
			time *= 0.5;
			rest *= 0.35;
		}
		double side = (random.nextBoolean() ? 1 : -1) * far;
		bend1 = side * (0.03 + random.nextDouble() * 0.1);
		bend2 = side * (0.03 + random.nextDouble() * 0.1);
		started = System.nanoTime();
	}

	private double x(Slot target) {
		return ((ContainerScreenAccessor) screen).autofarmer$left() + target.x + toX;
	}

	private double y(Slot target) {
		return ((ContainerScreenAccessor) screen).autofarmer$top() + target.y + toY;
	}

	/** Call every frame: puts the pointer where it is on its way by now. */
	void frame() {
		Minecraft client = Minecraft.getInstance();
		if (pressed != 0 && System.nanoTime() > pressed) release();
		if (screen == null) return;
		if (client.gui.screen() != screen) {
			screen = null;
			return;
		}
		Slot target = screen.getMenu().getSlot(slot);
		double t = Math.min(1, elapsed() / time);
		t = t * t * t * (10 - 15 * t + 6 * t * t); // speeds up and slows down like an arm
		double dx = x(target) - fromX, dy = y(target) - fromY, far = Math.max(1e-6, Math.hypot(dx, dy));
		double aside = 3 * t * (1 - t) * (bend1 * (1 - t) + bend2 * t);
		put(client, fromX + dx * t - dy / far * aside, fromY + dy * t + dx / far * aside);
	}

	private double elapsed() {
		return (System.nanoTime() - started) / 1e6;
	}

	/** True once it has been on the slot long enough to press. */
	boolean ready() {
		return screen != null && elapsed() > time + rest;
	}

	/** Tells the game that the pointer is here. Your own mouse is never moved. */
	private static void put(Minecraft client, double x, double y) {
		Window window = client.getWindow();
		double px = x * window.getScreenWidth() / window.getGuiScaledWidth();
		double py = y * window.getScreenHeight() / window.getGuiScaledHeight();
		MouseAccessor mouse = (MouseAccessor) client.mouseHandler;
		mouse.autofarmer$setX(px);
		mouse.autofarmer$setY(py);
	}

	/** Presses the left button where the pointer is. It is let go of a moment later. */
	void click() {
		frame();
		button(1);
		pressed = System.nanoTime() + (long) ((50 + random.nextDouble() * 60) * 1e6);
	}

	private void release() {
		pressed = 0;
		button(0);
	}

	private static void button(int action) {
		Minecraft client = Minecraft.getInstance();
		client.mouseHandler.onButton(client.getWindow().handle(), new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0), action);
	}
}
