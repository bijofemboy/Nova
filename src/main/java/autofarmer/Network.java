package autofarmer;

import autofarmer.Commission.Pos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * A map of points in the mines and which of them you can walk between. It learns them from where you walk.
 * Only the nearby part of the world is loaded, so a long way can't be found by looking at blocks; this
 * tells which way to go, and the path finder does the short parts in between. Contains no Minecraft code.
 */
class Network {
	private static final double SPACING = 6; // between two points
	private static final double SAME = 3; // this close to a point counts as being at it
	private static final double MAX_END = 45; // how far from the last point the goal may be

	// saved to a file, so only plain lists here
	List<double[]> points = new ArrayList<>();
	List<int[]> links = new ArrayList<>(); // from, to

	transient boolean changed;
	private transient int last = -1; // the point you were at last
	private transient Pos before; // where you were a tick ago
	private transient double top; // the highest since you were on the ground
	private transient boolean fell; // dropped too far since the last point to walk back up

	private static Pos pos(double[] p) {
		return new Pos(p[0], p[1], p[2]);
	}

	/** Distance that counts height more, because another level is not close by. */
	private static double apart(Pos a, Pos b) {
		return Math.hypot(a.x() - b.x(), a.z() - b.z()) + 3 * Math.abs(a.y() - b.y());
	}

	private int nearest(Pos to, double most) {
		int best = -1;
		for (int i = 0; i < points.size(); i++) {
			double distance = apart(pos(points.get(i)), to);
			if (distance < most) {
				best = i;
				most = distance;
			}
		}
		return best;
	}

	/** Call every tick with where the player is. */
	void walked(Pos here, boolean ground) {
		boolean jumped = before == null || before.distance(here) > 3; // teleported, or another server
		before = here;
		if (jumped) {
			last = -1;
			fell = false;
			top = here.y();
		}
		top = Math.max(top, here.y());
		if (!ground) return;
		if (top - here.y() > 1.6) fell = true;
		top = here.y();

		int at = nearest(here, SAME);
		if (at < 0) {
			if (last >= 0 && pos(points.get(last)).distance(here) < SPACING) return;
			points.add(new double[] {round(here.x()), round(here.y()), round(here.z())});
			at = points.size() - 1;
			changed = true;
		}
		if (at == last) return;
		if (last >= 0) {
			link(last, at);
			if (!fell) link(at, last);
		}
		last = at;
		fell = false;
	}

	private static double round(double v) {
		return Math.round(v * 10) / 10.0;
	}

	private void link(int from, int to) {
		for (int[] link : links) {
			if (link[0] == from && link[1] == to) return;
		}
		links.add(new int[] {from, to});
		changed = true;
	}

	/** Adds everything from another map. */
	void merge(Network other) {
		if (other == null) return;
		int[] here = new int[other.points.size()]; // where its points are in this map
		for (int i = 0; i < here.length; i++) {
			double[] point = other.points.get(i);
			here[i] = nearest(pos(point), 0.5);
			if (here[i] >= 0) continue;
			points.add(point);
			here[i] = points.size() - 1;
		}
		for (int[] link : other.links) link(here[link[0]], here[link[1]]);
	}

	/** How far it is to walk there. A high guess if this map doesn't know the way, so that known ways win. */
	double distance(Pos from, Pos to) {
		List<Pos> way = way(from, to);
		if (way.isEmpty()) return from.distance(to) * 3;
		double length = 0;
		for (Pos point : way) {
			length += from.distance(point);
			from = point;
		}
		return length + from.distance(to);
	}

	/** The points to walk past on the way there, or an empty list if this map doesn't know a way. */
	List<Pos> way(Pos from, Pos to) {
		// far from every point it is still better to walk to the closest one first than straight to the goal
		int start = nearest(from, Double.MAX_VALUE), end = nearest(to, MAX_END);
		if (start < 0 || end < 0 || start == end) return List.of();
		List<List<Integer>> next = new ArrayList<>();
		for (int i = 0; i < points.size(); i++) next.add(new ArrayList<>());
		for (int[] link : links) next.get(link[0]).add(link[1]);

		double[] cost = new double[points.size()];
		int[] came = new int[points.size()];
		Arrays.fill(cost, Double.MAX_VALUE);
		cost[start] = 0;
		came[start] = -1;
		record Open(int point, double cost) {}
		PriorityQueue<Open> open = new PriorityQueue<>((a, b) -> Double.compare(a.cost, b.cost));
		open.add(new Open(start, 0));
		while (!open.isEmpty()) {
			Open now = open.poll();
			if (now.point == end) break;
			if (now.cost > cost[now.point]) continue;
			for (int other : next.get(now.point)) {
				double total = now.cost + pos(points.get(now.point)).distance(pos(points.get(other)));
				if (total >= cost[other]) continue;
				cost[other] = total;
				came[other] = now.point;
				open.add(new Open(other, total));
			}
		}
		if (cost[end] == Double.MAX_VALUE) return List.of();
		List<Pos> way = new ArrayList<>();
		for (int i = end; i >= 0; i = came[i]) way.add(pos(points.get(i)));
		Collections.reverse(way);
		// already past the first point: don't go back to it
		while (way.size() > 1 && apart(from, way.get(1)) < apart(way.get(0), way.get(1))) way.remove(0);
		return way;
	}
}
