/* Copyright (C) 2026 Chunkworks. SPDX-License-Identifier: AGPL-3.0-or-later */
package com.chunkworks.warehousemanager.domain;

import org.junit.jupiter.api.Test;
import java.util.*;
import static com.chunkworks.warehousemanager.domain.Taxonomy.*;
import static org.junit.jupiter.api.Assertions.*;

/** Partitions: overflow chests adjacent; sibling groups adjacent; spare chests adjacent; no chests; one chest (everything to Misc); fewer chests than top groups (fold the
 * smallest into Misc, keep the largest); exactly the top groups; spare chests split the largest
 * group first; a group larger than one chest takes several with ordinals; sticky previous labels;
 * the chest holding most of a group receives it; leftover chests go to the fullest group; every
 * leaf routes to a labelled chest; duplicate chest ids rejected; a group scattered by its previous
 * labels is gathered (D-0018); ordinals follow position; a compacted plan is stable; a double chest
 * never trades with a single. */
final class PlannerTest {
    private static final Taxonomy T = Taxonomy.STANDARD;
    private static int placed;
    /** effects: a chest standing three blocks east of the one made before it. */
    private static Planner.Chest chest(String id, int capacity, Object... held) {
        var map = new HashMap<String, Integer>();
        for (int i = 0; i < held.length; i += 2) map.put((String) held[i], (Integer) held[i + 1]);
        return new Planner.Chest(id, capacity, map, 3 * placed++, 0, 0);
    }
    private static List<Planner.Chest> chests(int n) {
        var out = new ArrayList<Planner.Chest>();
        for (int i = 0; i < n; i++) out.add(chest("c" + i, 27));
        return out;
    }
    private static Planner.Plan plan(List<Planner.Chest> chests, Map<String, Integer> demand) {
        return Planner.plan(T, chests, demand, Map.of());
    }
    private static void assertCoversEverything(Planner.Plan p, List<Planner.Chest> chests) {
        assertEquals(chests.size(), p.labels().size());
        for (var leaf : T.leaves()) {
            var route = p.routes().get(leaf);
            assertNotNull(route, leaf);
            assertFalse(route.isEmpty(), leaf);
            for (var c : route) {
                var node = p.labels().get(c).node();
                assertTrue(T.ancestorIn(leaf, Set.of(node)) != null || node.equals(MISC), leaf + " -> " + c);
            }
        }
        for (var e : p.labels().entrySet()) { assertTrue(e.getValue().ordinal() >= 1); assertTrue(e.getValue().ordinal() <= e.getValue().total()); }
    }
    @Test void noChestsGivesTheEmptyPlan() {
        assertEquals(Planner.Plan.empty(), plan(List.of(), Map.of(STONE, 5)));
    }
    @Test void oneChestHoldsEverythingUnderMisc() {
        var p = plan(chests(1), Map.of(STONE, 5, FOOD, 3));
        assertEquals(List.of(MISC), p.cut());
        assertEquals(new Planner.Label(MISC, 1, 1), p.labels().get("c0"));
        assertEquals(List.of("c0"), p.routes().get(STONE));
        assertCoversEverything(p, chests(1));
    }
    @Test void tooFewChestsKeepTheLargestGroupsAndFoldTheRestIntoMisc() {
        var p = plan(chests(2), Map.of(STONE, 20, WOOD, 4, FOOD, 3, TOOLS, 1));
        assertEquals(List.of("building", MISC), p.cut());
        assertEquals("building", p.labels().get(p.routes().get(WOOD).get(0)).node());
        assertEquals(MISC, p.labels().get(p.routes().get(FOOD).get(0)).node());
        assertEquals(MISC, p.labels().get(p.routes().get(TOOLS).get(0)).node());
        assertCoversEverything(p, chests(2));
        var three = plan(chests(3), Map.of(STONE, 20, WOOD, 4, FOOD, 3, TOOLS, 1));
        assertEquals(List.of("building", "farming", MISC), three.cut());
    }
    @Test void exactlyTheTopGroupsWhenChestsMatch() {
        var p = plan(chests(6), Map.of(STONE, 1, FOOD, 1));
        assertEquals(Set.copyOf(T.topGroups()), Set.copyOf(p.cut()));
        assertCoversEverything(p, chests(6));
    }
    @Test void spareChestsSplitTheLargestGroupIntoItsChildren() {
        var demand = Map.of(STONE, 10, WOOD, 10, FOOD, 2, TOOLS, 1, DROPS, 1);
        var p = plan(chests(12), demand);
        assertTrue(p.cut().contains(STONE) && p.cut().contains(WOOD) && p.cut().contains(OTHER_BLOCKS), p.cut().toString());
        assertTrue(p.cut().contains("materials") && p.cut().contains(FOOD) && p.cut().contains("gear"), p.cut().toString());
        assertNotEquals(p.routes().get(STONE), p.routes().get(WOOD));
        assertCoversEverything(p, chests(12));
        var all = plan(chests(19), demand);
        assertEquals(19, all.cut().size());
        assertCoversEverything(all, chests(19));
    }
    @Test void aGroupLargerThanAChestSpansSeveralWithOrdinals() {
        var p = plan(chests(8), Map.of(STONE, 60, FOOD, 1));
        var stone = p.routes().get(STONE);
        assertTrue(stone.size() >= 3, stone.toString());
        var node = p.labels().get(stone.get(0)).node();
        for (int i = 0; i < stone.size(); i++) assertEquals(new Planner.Label(node, i + 1, stone.size()), p.labels().get(stone.get(i)));
        assertCoversEverything(p, chests(8));
    }
    @Test void previousLabelsStickAndHeldContentsAttract() {
        var chests = List.of(chest("a", 27, STONE, 20), chest("b", 27), chest("c", 27, FOOD, 9), chest("d", 27), chest("e", 27), chest("f", 27));
        var demand = Map.of(STONE, 20, FOOD, 9);
        var fresh = plan(chests, demand);
        assertEquals("building", fresh.labels().get("a").node());
        assertEquals("farming", fresh.labels().get("c").node());
        var previous = Map.of("b", "building", "d", "farming");
        var sticky = Planner.plan(T, chests, demand, previous);
        assertEquals("building", sticky.labels().get("b").node());
        assertEquals("farming", sticky.labels().get("d").node());
        var stale = Planner.plan(T, chests(1), demand, Map.of("c0", "building"));
        assertEquals(MISC, stale.labels().get("c0").node());
    }
    @Test void leftoverChestsGoToTheFullestGroup() {
        var p = plan(chests(7), Map.of(STONE, 26, FOOD, 1));
        assertEquals(2, p.routes().get(STONE).size(), p.routes().get(STONE).toString());
        assertEquals(1, p.routes().get(FOOD).size());
        assertCoversEverything(p, chests(7));
    }
    @Test void overflowChestsStandNextToEachOther() {
        var chests = List.of(chest("c0", 27), chest("c1", 27), chest("c2", 27), chest("c3", 27, STONE, 20), chest("c4", 27), chest("c5", 27));
        var p = plan(chests, Map.of(STONE, 40, FOOD, 1));
        var stone = p.routes().get(STONE);
        assertTrue(stone.size() == 2 && stone.contains("c3") && (stone.contains("c2") || stone.contains("c4")), stone.toString());
    }
    @Test void siblingGroupsClusterTogether() {
        var chests = new ArrayList<Planner.Chest>();
        for (int i = 0; i < 19; i++) chests.add(i == 10 ? chest("c10", 27, STONE, 1) : chest("c" + i, 27));
        var p = plan(chests, Map.of(STONE, 1, WOOD, 1));
        assertEquals(List.of("c10"), p.routes().get(STONE));
        var wood = p.routes().get(WOOD).get(0);
        assertTrue(wood.equals("c9") || wood.equals("c11"), wood);
    }
    @Test void spareChestsJoinTheFullestGroupBesideIt() {
        var chests = List.of(chest("c0", 27), chest("c1", 27), chest("c2", 27), chest("c3", 27), chest("c4", 27, STONE, 26), chest("c5", 27), chest("c6", 27));
        var p = plan(chests, Map.of(STONE, 26, FOOD, 1));
        var stone = p.routes().get(STONE);
        assertEquals(2, stone.size(), stone.toString());
        assertTrue(stone.contains("c4") && (stone.contains("c3") || stone.contains("c5")), stone.toString());
    }
    @Test void rejectsDuplicateChestIds() {
        assertThrows(IllegalArgumentException.class, () -> plan(List.of(chest("a", 27), chest("a", 27)), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> chest("a", 0));
        assertThrows(UnsupportedOperationException.class, () -> plan(chests(1), Map.of()).routes().clear());
    }
    /** effects: the indices, in the order made, of the chests a leaf routes to. */
    private static List<Integer> at(Planner.Plan p, String leaf, List<Planner.Chest> chests) {
        var out = new ArrayList<Integer>();
        for (var id : p.routes().get(leaf)) for (int i = 0; i < chests.size(); i++) if (chests.get(i).id().equals(id)) out.add(i);
        return out;
    }
    @Test void aGroupScatteredByItsPreviousLabelsIsGathered() {
        placed = 0;
        var chests = chests(6);
        var demand = Map.of(STONE, 40, FOOD, 1);
        var first = plan(chests, demand);
        var node = first.labels().get(first.routes().get(STONE).get(0)).node();
        var previous = new HashMap<String, String>();
        for (var e : first.labels().entrySet()) previous.put(e.getKey(), e.getValue().node());
        // Stone's two chests at both ends of the row, the others' groups shifted into the middle.
        var middle = new ArrayList<String>();
        for (int i = 0; i < 6; i++) if (!node.equals(previous.get("c" + i))) middle.add(previous.get("c" + i));
        previous.clear();
        previous.put("c0", node); previous.put("c5", node);
        for (int i = 1; i < 5; i++) previous.put("c" + i, middle.get(i - 1));
        var p = Planner.plan(T, chests, demand, previous);
        var stone = at(p, STONE, chests);
        assertEquals(2, stone.size(), stone.toString());
        assertEquals(1, Math.abs(stone.get(0) - stone.get(1)), stone.toString());
        assertCoversEverything(p, chests);
    }
    @Test void ordinalsFollowPositionNotTheOrderChestsWereClaimed() {
        placed = 0;
        var chests = List.of(chest("c0", 27), chest("c1", 27), chest("c2", 27, STONE, 27), chest("c3", 27), chest("c4", 27));
        var p = plan(chests, Map.of(STONE, 70, FOOD, 1));
        var stone = p.routes().get(STONE);
        assertEquals(3, stone.size(), stone.toString());
        var xs = new ArrayList<Integer>();
        for (var id : stone) for (var c : chests) if (c.id().equals(id)) xs.add(c.x());
        var sorted = new ArrayList<>(xs); Collections.sort(sorted);
        assertEquals(sorted, xs);
        for (int i = 0; i < 3; i++) assertEquals(i + 1, p.labels().get(stone.get(i)).ordinal());
        // Stacked: the top one is 1, then the one beneath it.
        var column = List.of(new Planner.Chest("low", 27, Map.of(), 0, 0, 0), new Planner.Chest("high", 27, Map.of(), 0, 1, 0),
                new Planner.Chest("other", 27, Map.of(), 5, 0, 0));
        var q = Planner.plan(T, column, Map.of(STONE, 40), Map.of());
        assertEquals(List.of("high", "low"), q.routes().get(STONE));
    }
    @Test void aCompactedPlanIsStable() {
        placed = 0;
        var chests = chests(14);
        var demand = Map.of(STONE, 90, FOOD, 60, WOOD, 30, TOOLS, 2, DROPS, 1);
        var previous = new HashMap<String, String>();
        var p = plan(chests, demand);
        // Shuffle the groups among the chests, then let the planner compact them twice.
        var nodes = new ArrayList<String>();
        for (var c : chests) nodes.add(p.labels().get(c.id()).node());
        Collections.rotate(nodes, 5); Collections.swap(nodes, 0, 7); Collections.swap(nodes, 3, 11);
        for (int i = 0; i < chests.size(); i++) previous.put(chests.get(i).id(), nodes.get(i));
        var once = Planner.plan(T, chests, demand, previous);
        var again = new HashMap<String, String>();
        for (var e : once.labels().entrySet()) again.put(e.getKey(), e.getValue().node());
        var twice = Planner.plan(T, chests, demand, again);
        assertEquals(once.labels(), twice.labels());
        assertCoversEverything(twice, chests);
        for (var leaf : List.of(STONE, FOOD, WOOD)) {
            var idx = at(twice, leaf, chests);
            var sorted = new ArrayList<>(idx); Collections.sort(sorted);
            assertEquals(sorted.size() - 1, sorted.get(sorted.size() - 1) - sorted.get(0), leaf + " " + idx);
        }
    }
    @Test void aDoubleChestNeverTradesWithASingle() {
        placed = 0;
        var chests = List.of(chest("d0", 54), chest("s1", 27), chest("s2", 27), chest("s3", 27), chest("d4", 54));
        var demand = Map.of(STONE, 100, FOOD, 1, TOOLS, 1, DROPS, 1);
        var first = plan(chests, demand);
        var node = first.labels().get(first.routes().get(STONE).get(0)).node();
        // Stone held both doubles, at the two ends; a single between them may not trade for one.
        var p = Planner.plan(T, chests, demand, Map.of("d0", node, "d4", node));
        assertEquals(Set.of("d0", "d4"), Set.copyOf(p.routes().get(STONE)));
        assertEquals(node, p.labels().get("d0").node());
        assertCoversEverything(p, chests);
    }
}
