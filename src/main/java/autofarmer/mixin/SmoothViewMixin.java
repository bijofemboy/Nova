package autofarmer.mixin;

import autofarmer.SmoothView;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Draws mining turns along their curve in every frame. The game itself draws a straight line between two ticks. */
@Mixin(Entity.class)
abstract class SmoothViewMixin {
	@Inject(method = "getYRot(F)F", at = @At("RETURN"), cancellable = true)
	private void autofarmer$yaw(float partialTick, CallbackInfoReturnable<Float> info) {
		if (SmoothView.applies((Entity) (Object) this)) {
			info.setReturnValue(info.getReturnValue() + SmoothView.yawOff(partialTick));
		}
	}

	@Inject(method = "getXRot(F)F", at = @At("RETURN"), cancellable = true)
	private void autofarmer$pitch(float partialTick, CallbackInfoReturnable<Float> info) {
		if (SmoothView.applies((Entity) (Object) this)) {
			info.setReturnValue(Math.clamp(info.getReturnValue() + SmoothView.pitchOff(partialTick), -90f, 90f));
		}
	}
}
