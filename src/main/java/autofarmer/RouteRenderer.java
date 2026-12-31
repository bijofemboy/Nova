package autofarmer;

import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Draws the planned route in the world, and a box around the mob it leads to. */
class RouteRenderer {
	static void draw() {
		Minecraft client = Minecraft.getInstance();
		if (!AutoFarmer.config.showRoute || client.player == null || client.level == null) return;
		boolean hunting = AutoFarmer.hunter.running;
		boolean commissions = AutoFarmer.commissions.running();
		if (!hunting && !commissions && !AutoFarmer.farmer.running) return;
		int accent = Theme.current().accent;

		List<Vec3> route = (hunting ? AutoFarmer.hunter.walker
				: commissions ? AutoFarmer.commissions.walker : AutoFarmer.farmer.walker).ahead();
		Vec3 from = client.player.position().add(0, 0.1, 0);
		for (Vec3 step : route) {
			Vec3 to = step.add(0, 0.1, 0);
			Gizmos.line(from, to, accent, 3.0f).setAlwaysOnTop();
			from = to;
		}

		LivingEntity mob = hunting ? AutoFarmer.hunter.target() : null;
		if (mob == null) return;
		AABB box = mob.getBoundingBox();
		Gizmos.cuboid(new AABB(box.minX - 0.1, box.minY, box.minZ - 0.1, box.maxX + 0.1, box.maxY + 0.1, box.maxZ + 0.1),
				GizmoStyle.strokeAndFill(accent, 2.5f, Theme.alpha(accent, 0x30))).setAlwaysOnTop();
		int metres = (int) Math.round(mob.position().distanceTo(client.player.position()));
		Gizmos.billboardText(Hunter.showName(mob) + "  " + metres + "m",
				mob.position().add(0, box.maxY - box.minY + 0.7, 0), TextGizmo.Style.whiteAndCentered()).setAlwaysOnTop();
	}
}
