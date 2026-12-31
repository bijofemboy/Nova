package nova.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** To move the mouse pointer in a menu. */
@Mixin(MouseHandler.class)
public interface MouseAccessor {
	@Accessor("xpos")
	void nova$setX(double x);

	@Accessor("ypos")
	void nova$setY(double y);
}
