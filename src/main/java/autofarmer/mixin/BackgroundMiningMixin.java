package autofarmer.mixin;

import autofarmer.AutoFarmer;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps mining in the background. The game only breaks blocks while it has caught the mouse, and it doesn't catch it
 * again when a menu closes while another window is in front, so after handing in a commission it stopped mining.
 * Also keeps farming mode from breaking anything but crops.
 */
@Mixin(Minecraft.class)
abstract class BackgroundMiningMixin {
	/** Your own clicks go another way than a held button. */
	@Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
	private void autofarmer$click(CallbackInfoReturnable<Boolean> info) {
		if (!AutoFarmer.mayClick()) info.setReturnValue(false);
	}

	@ModifyExpressionValue(method = "handleKeybinds",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MouseHandler;isMouseGrabbed()Z"))
	private boolean autofarmer$mine(boolean caught) {
		return AutoFarmer.mayMine(caught);
	}
}
