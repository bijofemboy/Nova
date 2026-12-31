package autofarmer.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** To move the mouse pointer in a menu. */
@Mixin(MouseHandler.class)
public interface MouseAccessor {
	@Accessor("xpos")
	void autofarmer$setX(double x);

	@Accessor("ypos")
	void autofarmer$setY(double y);
}
