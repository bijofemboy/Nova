package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

/**
 * Between two ticks the game moves the view in a straight line at a constant speed. This is how far a mining turn is
 * off that line at each moment, so that every frame shows the real curve and easing. It is 0 at every tick, so the
 * real angles, and where a turn ends, stay the same, and your own mouse is not affected.
 */
public class SmoothView {
	public static boolean applies(Entity entity) {
		return entity == Minecraft.getInstance().player && walker().turningToBlock();
	}

	private static Walker walker() {
		return AutoFarmer.bats.running ? AutoFarmer.bats.walker : AutoFarmer.commissions.walker;
	}

	public static float yawOff(float partialTick) {
		return walker().human.yawOff(partialTick);
	}

	public static float pitchOff(float partialTick) {
		return walker().human.pitchOff(partialTick);
	}
}
