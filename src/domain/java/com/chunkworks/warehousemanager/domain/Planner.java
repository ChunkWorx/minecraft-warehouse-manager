/* Copyright (C) 2026 Chunkworks. SPDX-License-Identifier: AGPL-3.0-or-later */
package com.chunkworks.warehousemanager.domain;

import java.util.*;

/** Chooses which group each container holds. Starts from the top groups, folds the smallest into
 * Misc while they do not fit the containers, gives a group over {@link #FULL} of its containers
 * another before any group is split, then splits the largest groups into their children while
 * spare containers remain, and finally hands leftover containers to the fullest groups.
 * Labels stick: a container keeps its group when that group still needs a container. Containers
 * cluster: a group's second container is the free one nearest its first, and a group's first is
 * near its siblings' containers, so "Food 1/2" and "Food 2/2" stand together and Stone stands by
 * Wood. Labels sticking lets a group that grew and shrank over time end up scattered, so the
 * finished assignment is compacted (D-0018): two containers of equal size trade groups while that
 * shortens the groups' spans, and each group's containers are numbered along a walk through them. */
public final class Planner {
    /** A managed container: its id, slot capacity, the slots each leaf currently occupies, and
     * where it stands. */
    public record Chest(String id, int capacity, Map<String, Integer> held, int x, int y, int z) {
        public Chest {
            if (capacity <= 0) throw new IllegalArgumentException("capacity");
            held = Map.copyOf(held);
        }
        /** effects: squared distance between the two containers. */
        long distance(Chest o) {
            long dx = x - o.x, dy = y - o.y, dz = z - o.z;
            return dx * dx + dy * dy + dz * dz;
        }
    }
    /** The group on a container's sign: {@code ordinal} of {@code total} containers for the node. */
    public record Label(String node, int ordinal, int total) {}
    /** AF: {@code labels} maps every container to its label; {@code routes} maps every leaf to the
     * containers that accept it, in the order of their ordinals; {@code cut} is the set of labelled nodes by demand.
     * RI: every route target is labelled with the route's node; ordinals are 1..total. */
    public record Plan(Map<String, Label> labels, Map<String, List<String>> routes, List<String> cut) {
        public Plan { labels = Map.copyOf(labels); routes = Map.copyOf(routes); cut = List.copyOf(cut); }
        /** effects: the plan for no containers at all. */
        public static Plan empty() { return new Plan(Map.of(), Map.of(), List.of()); }
    }
    /** A group this full of its containers earns another before any group is split. */
    static final double FULL = 0.9;
    /** At most this many trades per plan; a larger warehouse finishes compacting on later rescans. */
    static final int MAX_TRADES = 64;
    private Planner() {}
    private static int assigned(Map<String, List<Chest>> fit) {
        int n = 0;
        for (var l : fit.values()) n += l.size();
        return n;
    }

    /** requires: chest ids unique; demand keys and held keys are leaves; previous maps chest ids to
     * node ids (unknown ids ignored). effects: a plan covering every leaf and every chest, or the
     * empty plan when there are no chests. */
    public static Plan plan(Taxonomy t, List<Chest> chests, Map<String, Integer> demand, Map<String, String> previous) {
        if (chests.isEmpty()) return Plan.empty();
        var ids = new HashSet<String>();
        for (var c : chests) if (!ids.add(c.id())) throw new IllegalArgumentException("duplicate chest " + c.id());
        var state = new State(t, chests, demand, previous);
        var cut = new LinkedHashSet<>(t.topGroups());
        var folded = new HashSet<String>();
        var extra = new HashMap<String, Integer>();
        Map<String, List<Chest>> fit;
        while ((fit = state.fit(cut, folded, extra)) == null) {
            String smallest = null;
            for (var n : cut) if (!n.equals(Taxonomy.MISC) && (smallest == null || state.demand(n, folded) < state.demand(smallest, folded))) smallest = n;
            if (smallest == null) return Plan.empty();
            cut.remove(smallest); folded.add(smallest);
        }
        var unsplittable = new HashSet<String>();
        var full = new HashSet<String>();
        while (assigned(fit) < chests.size()) {
            String crowded = null; double worst = FULL;
            for (var n : cut) if (!full.contains(n)) { double r = state.fullness(fit, n, folded); if (r >= worst) { worst = r; crowded = n; } }
            if (crowded != null) {
                extra.merge(crowded, 1, Integer::sum);
                var more = state.fit(cut, folded, extra);
                if (more == null) { extra.merge(crowded, -1, Integer::sum); full.add(crowded); } else fit = more;
                continue;
            }
            String pick = null;
            for (var n : cut) if (!t.node(n).isLeaf() && !unsplittable.contains(n) && (pick == null || state.demand(n, folded) > state.demand(pick, folded))) pick = n;
            if (pick == null) break;
            var trial = new LinkedHashSet<String>();
            for (var n : cut) if (n.equals(pick)) trial.addAll(t.node(n).children()); else trial.add(n);
            var trialFit = state.fit(trial, folded, extra);
            if (trialFit == null) unsplittable.add(pick); else { cut = trial; fit = trialFit; }
        }
        state.spare(fit, cut, folded);
        compact(fit);
        for (var e : fit.entrySet()) e.setValue(walk(e.getValue()));
        var labels = new HashMap<String, Label>();
        var routes = new HashMap<String, List<String>>();
        for (var e : fit.entrySet()) {
            var list = e.getValue();
            for (int i = 0; i < list.size(); i++) labels.put(list.get(i).id(), new Label(e.getKey(), i + 1, list.size()));
        }
        for (var leaf : t.leaves()) {
            var node = state.owner(leaf, cut);
            var list = new ArrayList<String>();
            for (var c : fit.get(node)) list.add(c.id());
            routes.put(leaf, List.copyOf(list));
        }
        var order = new ArrayList<>(cut);
        order.sort(Comparator.comparingInt((String n) -> -state.demand(n, folded)).thenComparing(n -> n));
        return new Plan(labels, routes, order);
    }

    /** requires: the lists are mutable and disjoint. effects: trades the groups of two containers of
     * equal capacity, the trade that shortens the total span most first, while some trade shortens
     * it, at most {@link #MAX_TRADES} times. Capacity per group is unchanged, so every group still
     * covers its demand; every trade strictly shortens the total, so a compact layout is left as it
     * is and rescans never shuffle it back and forth. */
    static void compact(Map<String, List<Chest>> fit) {
        var groups = new ArrayList<List<Chest>>(fit.values());
        var spans = new double[groups.size()];
        for (int g = 0; g < groups.size(); g++) spans[g] = span(groups.get(g), -1, null);
        for (int trade = 0; trade < MAX_TRADES; trade++) {
            double best = 1e-9; int bg = -1, bi = -1, bh = -1, bj = -1;
            for (int g = 0; g < groups.size(); g++) {
                var a = groups.get(g);
                for (int h = g + 1; h < groups.size(); h++) {
                    var b = groups.get(h);
                    if (a.size() == 1 && b.size() == 1) continue;
                    for (int i = 0; i < a.size(); i++) for (int j = 0; j < b.size(); j++) {
                        if (a.get(i).capacity() != b.get(j).capacity()) continue;
                        double gain = spans[g] + spans[h] - span(a, i, b.get(j)) - span(b, j, a.get(i));
                        if (gain > best) { best = gain; bg = g; bi = i; bh = h; bj = j; }
                    }
                }
            }
            if (bg < 0) return;
            var a = groups.get(bg); var b = groups.get(bh);
            var c = a.get(bi); a.set(bi, b.get(bj)); b.set(bj, c);
            spans[bg] = span(a, -1, null); spans[bh] = span(b, -1, null);
        }
    }
    /** effects: the length of the shortest tree joining the containers (straight-line distances),
     * with the one at {@code swap}, when not -1, replaced by {@code with}; 0 for one container. */
    static double span(List<Chest> list, int swap, Chest with) {
        int n = list.size();
        if (n < 2) return 0;
        var in = new boolean[n]; var reach = new double[n];
        Arrays.fill(reach, Double.MAX_VALUE); reach[0] = 0;
        double total = 0;
        for (int k = 0; k < n; k++) {
            int u = -1;
            for (int i = 0; i < n; i++) if (!in[i] && (u < 0 || reach[i] < reach[u])) u = i;
            in[u] = true; total += reach[u];
            var cu = u == swap ? with : list.get(u);
            for (int i = 0; i < n; i++) if (!in[i]) {
                var ci = i == swap ? with : list.get(i);
                double d = Math.sqrt(cu.distance(ci));
                if (d < reach[i]) reach[i] = d;
            }
        }
        return total;
    }
    /** effects: the containers in walking order, the order their ordinals follow: the highest
     * first (then lowest x, then lowest z), then each time the nearest not yet visited, ties
     * broken the same way. */
    static List<Chest> walk(List<Chest> list) {
        Comparator<Chest> reading = Comparator.comparingInt((Chest c) -> -c.y()).thenComparingInt(Chest::x).thenComparingInt(Chest::z);
        var left = new ArrayList<>(list);
        var out = new ArrayList<Chest>();
        var at = Collections.min(left, reading);
        while (true) {
            left.remove(at); out.add(at);
            if (left.isEmpty()) return out;
            var from = at;
            at = Collections.min(left, Comparator.comparingLong((Chest c) -> c.distance(from)).thenComparing(reading));
        }
    }

    /** Scratch state for one planning run. */
    private static final class State {
        final Taxonomy t; final List<Chest> chests; final Map<String, Integer> demand; final Map<String, String> previous;
        State(Taxonomy t, List<Chest> chests, Map<String, Integer> demand, Map<String, String> previous) {
            this.t = t; this.chests = chests; this.demand = demand; this.previous = previous;
        }
        /** effects: the cut node that owns a leaf, Misc when its group was folded. */
        String owner(String leaf, Set<String> cut) {
            var in = t.ancestorIn(leaf, cut);
            return in != null ? in : Taxonomy.MISC;
        }
        /** effects: slots demanded by everything the node owns, counting folded groups into Misc. */
        int demand(String node, Set<String> folded) {
            int sum = 0;
            for (var leaf : t.leavesUnder(node)) sum += demand.getOrDefault(leaf, 0);
            if (node.equals(Taxonomy.MISC)) for (var f : folded) for (var leaf : t.leavesUnder(f)) sum += demand.getOrDefault(leaf, 0);
            return sum;
        }
        int held(Chest c, String node, Set<String> folded) {
            int sum = 0;
            for (var leaf : t.leavesUnder(node)) sum += c.held().getOrDefault(leaf, 0);
            if (node.equals(Taxonomy.MISC)) for (var f : folded) for (var leaf : t.leavesUnder(f)) sum += c.held().getOrDefault(leaf, 0);
            return sum;
        }
        /** effects: greedy assignment, largest demand first, each node taking chests one at a time
         * until capacity covers demand and it holds one more than its {@code extra}; null when
         * some node gets fewer than it wants. */
        Map<String, List<Chest>> fit(Set<String> cut, Set<String> folded, Map<String, Integer> extra) {
            var nodes = new ArrayList<>(cut);
            nodes.sort(Comparator.comparingInt((String n) -> -demand(n, folded)).thenComparing(n -> n));
            var free = new ArrayList<>(chests);
            var out = new LinkedHashMap<String, List<Chest>>();
            for (var n : nodes) {
                int need = demand(n, folded), want = 1 + extra.getOrDefault(n, 0);
                var taken = new ArrayList<Chest>();
                int cap = 0;
                while (!free.isEmpty() && (taken.size() < want || cap < need)) {
                    var c = choose(free, n, taken, out, folded);
                    free.remove(c); taken.add(c); cap += c.capacity();
                }
                if (taken.size() < want) return null;
                out.put(n, taken);
            }
            return out;
        }
        /** effects: the free chest the node takes next. Its first: one labelled with it before, then
         * the one holding most of its items, then the one nearest its siblings' chests, then the
         * nearest to the manager. Its next: one labelled with it before, then the one nearest the
         * chests it already has, then the one holding most, then the nearest to the manager. */
        Chest choose(List<Chest> free, String n, List<Chest> taken, Map<String, List<Chest>> out, Set<String> folded) {
            var anchors = taken.isEmpty() ? siblings(n, out) : taken;
            Comparator<Chest> order = Comparator.comparingInt((Chest c) -> n.equals(previous.get(c.id())) ? 0 : 1);
            if (taken.isEmpty()) order = order.thenComparingInt(c -> -held(c, n, folded)).thenComparingLong(c -> nearest(anchors, c));
            else order = order.thenComparingLong(c -> nearest(anchors, c)).thenComparingInt(c -> -held(c, n, folded));
            order = order.thenComparingInt(chests::indexOf);
            return Collections.min(free, order);
        }
        /** effects: the chests already given to nodes sharing the node's parent. */
        List<Chest> siblings(String n, Map<String, List<Chest>> out) {
            var parent = t.node(n).parent();
            var list = new ArrayList<Chest>();
            for (var e : out.entrySet()) if (parent != null && parent.equals(t.node(e.getKey()).parent())) list.addAll(e.getValue());
            return list;
        }
        /** effects: the squared distance from a chest to the nearest anchor; 0 without anchors. */
        static long nearest(List<Chest> anchors, Chest c) {
            long best = 0;
            for (int i = 0; i < anchors.size(); i++) { long d = anchors.get(i).distance(c); if (i == 0 || d < best) best = d; }
            return best;
        }
        /** effects: the node's demand per slot of the containers it was given. */
        double fullness(Map<String, List<Chest>> fit, String node, Set<String> folded) {
            int cap = 0;
            for (var c : fit.get(node)) cap += c.capacity();
            return (double) demand(node, folded) / cap;
        }
        /** effects: gives every unassigned chest to the fullest node (ties to the one with fewer),
         * each time the free chest nearest that node's chests. */
        void spare(Map<String, List<Chest>> fit, Set<String> cut, Set<String> folded) {
            var free = new ArrayList<>(chests);
            for (var list : fit.values()) free.removeAll(list);
            while (!free.isEmpty()) {
                String best = null; double bestRatio = -1;
                for (var n : cut) {
                    double ratio = fullness(fit, n, folded);
                    if (ratio > bestRatio || (ratio == bestRatio && fit.get(n).size() < fit.get(best).size())) { bestRatio = ratio; best = n; }
                }
                var anchors = fit.get(best);
                var c = Collections.min(free, Comparator.comparingLong((Chest x) -> nearest(anchors, x)).thenComparingInt(chests::indexOf));
                free.remove(c);
                anchors.add(c);
            }
        }
    }
}
