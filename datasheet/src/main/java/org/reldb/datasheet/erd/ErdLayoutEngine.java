package org.reldb.datasheet.erd;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic Sugiyama-style layered auto-layout with dummy-node insertion,
 * multi-start barycenter/transpose/sifting crossing minimization, and VCG
 * orthogonal channel track routing shared between the interactive browser SVG
 * viewer and all server-side exporters.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErdLayoutEngine {

    static final double ROW_LEFT_PAD = 10.0;
    static final double BADGE_GAP = 5.0;
    private static final double PAD = 48.0;
    private static final double DET_HEADER_H = 38.0;
    private static final double DET_ROW_H = 24.0;
    private static final double DET_BODY_PAD = 10.0;
    private static final double DET_MIN_W = 230.0;
    private static final double DET_MAX_W = 380.0;
    private static final double DET_H_GAP = 88.0;
    private static final double DET_V_GAP = 92.0;
    private static final int DET_MAX_PER_LAYER = 5;

    private static final double OV_HEADER_H = 52.0;
    private static final double OV_MIN_W = 175.0;
    private static final double OV_MAX_W = 280.0;
    private static final double OV_H_GAP = 72.0;
    private static final double OV_V_GAP = 78.0;
    private static final int OV_MAX_PER_LAYER = 6;

    private static final double COMP_GAP = 96.0;
    private static final double OBS_MARGIN = 12.0;

    private static final double DUMMY_W = 28.0;
    private static final double DUMMY_GAP_FACTOR = 0.55;
    private static final double TRACK_STEP = 18.0;
    private static final double TRACK_MARGIN = 22.0;
    private static final double PORT_INSET_X = 24.0;
    private static final double PORT_INSET_Y = 18.0;
    private static final double ALIGN_SNAP = 6.0;
    private static final double SELF_LOOP_BASE = 42.0;
    private static final double SELF_LOOP_STEP = 24.0;
    private static final int MAX_SWEEP_ITERS = 12;

    public static ErdModel.ErdLayout computeLayout(
            List<ErdModel.ErdEntity> entities,
            List<ErdModel.ErdRelationship> relationships,
            ErdMode mode,
            Map<String, ErdModel.Point> customPositions) {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        if (entities == null || entities.isEmpty()) {
            return new ErdModel.ErdLayout(effMode, 640.0, 260.0, List.of(), List.of());
        }

        List<ErdModel.ErdRelationship> rels = relationships == null ? List.of() : relationships;
        Map<String, String> canonNameByLower = new HashMap<>();
        Map<String, double[]> sizeByName = new LinkedHashMap<>();
        for (ErdModel.ErdEntity entity : entities) {
            canonNameByLower.put(entity.name().toLowerCase(Locale.ROOT), entity.name());
            sizeByName.put(entity.name(), measureBox(entity, effMode));
        }

        boolean hasCustom = customPositions != null && !customPositions.isEmpty();
        double headerH = effMode == ErdMode.DETAILED ? DET_HEADER_H : OV_HEADER_H;
        double rowH = effMode == ErdMode.DETAILED ? DET_ROW_H : 0.0;

        Map<String, ErdModel.Point> positions;
        List<ErdModel.EdgeRoute> edges;
        List<ErdModel.EntityBox> boxes = new ArrayList<>(entities.size());
        Map<String, ErdModel.EntityBox> boxMap = new LinkedHashMap<>();

        if (!hasCustom) {
            AutoLayoutResult auto = computeAutoLayoutAndRoutes(entities, rels, effMode, sizeByName, canonNameByLower, headerH, rowH);
            double dx = auto.shiftX;
            double dy = auto.shiftY;
            for (ErdModel.ErdEntity entity : entities) {
                ErdModel.Point p = auto.rawPositions.get(entity.name());
                ErdModel.EntityBox box = new ErdModel.EntityBox(
                        entity.name(),
                        round1(p.x() + dx),
                        round1(p.y() + dy),
                        round1(sizeByName.get(entity.name())[0]),
                        round1(sizeByName.get(entity.name())[1]),
                        headerH,
                        rowH);
                boxMap.put(entity.name(), box);
                boxes.add(box);
            }
            edges = shiftAndNudgeEdges(auto.routes, dx, dy, boxes);
        } else {
            AutoLayoutResult auto = computeAutoLayoutAndRoutes(entities, rels, effMode, sizeByName, canonNameByLower, headerH, rowH);
            positions = new LinkedHashMap<>(auto.rawPositions);
            Map<String, ErdModel.Point> customLower = new HashMap<>();
            for (Map.Entry<String, ErdModel.Point> entry : customPositions.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null
                        && Double.isFinite(entry.getValue().x()) && Double.isFinite(entry.getValue().y())) {
                    customLower.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
                }
            }
            for (ErdModel.ErdEntity entity : entities) {
                ErdModel.Point cp = customLower.get(entity.name().toLowerCase(Locale.ROOT));
                if (cp != null) {
                    positions.put(entity.name(), cp);
                }
            }
            normalizeMinPosition(positions);
            for (ErdModel.ErdEntity entity : entities) {
                ErdModel.Point p = positions.get(entity.name());
                double[] sz = sizeByName.get(entity.name());
                ErdModel.EntityBox box = new ErdModel.EntityBox(
                        entity.name(), round1(p.x()), round1(p.y()), round1(sz[0]), round1(sz[1]), headerH, rowH);
                boxMap.put(entity.name(), box);
                boxes.add(box);
            }
            edges = routeCustomEdges(rels, boxMap, canonNameByLower, effMode);
        }

        // Compute tight bounding box covering all boxes, edge waypoints, and label pills
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (ErdModel.EntityBox b : boxes) {
            minX = Math.min(minX, b.x());
            minY = Math.min(minY, b.y());
            maxX = Math.max(maxX, b.x() + b.width());
            maxY = Math.max(maxY, b.y() + b.height());
        }
        for (ErdModel.EdgeRoute e : edges) {
            for (ErdModel.Point pt : e.points()) {
                minX = Math.min(minX, pt.x() - 18.0);
                minY = Math.min(minY, pt.y() - 18.0);
                maxX = Math.max(maxX, pt.x() + 18.0);
                maxY = Math.max(maxY, pt.y() + 18.0);
            }
            if (e.label() != null && !e.label().isBlank()) {
                double halfW = estimateLabelWidth(e.label()) / 2.0 + 4.0;
                minX = Math.min(minX, e.labelX() - halfW);
                maxX = Math.max(maxX, e.labelX() + halfW);
                minY = Math.min(minY, e.labelY() - 12.0);
                maxY = Math.max(maxY, e.labelY() + 12.0);
            }
        }

        double shiftX = minX < PAD ? round1(PAD - minX) : 0.0;
        double shiftY = minY < PAD ? round1(PAD - minY) : 0.0;
        if (shiftX != 0.0 || shiftY != 0.0) {
            boxes = boxes.stream()
                    .map(b -> new ErdModel.EntityBox(
                            b.entityName(),
                            round1(b.x() + shiftX),
                            round1(b.y() + shiftY),
                            b.width(),
                            b.height(),
                            b.headerHeight(),
                            b.rowHeight()))
                    .toList();
            edges = edges.stream()
                    .map(e -> new ErdModel.EdgeRoute(
                            e.relationshipId(),
                            e.points().stream()
                                    .map(pt -> new ErdModel.Point(round1(pt.x() + shiftX), round1(pt.y() + shiftY)))
                                    .toList(),
                            e.fromSide(),
                            e.toSide(),
                            e.fromAngleDeg(),
                            e.toAngleDeg(),
                            round1(e.labelX() + shiftX),
                            round1(e.labelY() + shiftY),
                            e.label()))
                    .toList();
            maxX += shiftX;
            maxY += shiftY;
        }

        double canvasW = Math.max(480.0, round1(maxX + PAD));
        double canvasH = Math.max(240.0, round1(maxY + PAD));
        return new ErdModel.ErdLayout(effMode, canvasW, canvasH, boxes, edges);
    }

    private static List<ErdModel.EdgeRoute> shiftAndNudgeEdges(
            List<ErdModel.EdgeRoute> rawRoutes,
            double dx,
            double dy,
            List<ErdModel.EntityBox> allBoxes) {
        List<ErdModel.EdgeRoute> out = new ArrayList<>(rawRoutes.size());
        List<double[]> placedLabels = new ArrayList<>();
        for (ErdModel.EdgeRoute r : rawRoutes) {
            List<ErdModel.Point> pts = r.points().stream()
                    .map(pt -> new ErdModel.Point(round1(pt.x() + dx), round1(pt.y() + dy)))
                    .toList();
            double[] nudged = nudgeLabel(r.labelX() + dx, r.labelY() + dy, r.label(), placedLabels, allBoxes);
            placedLabels.add(nudged);
            out.add(new ErdModel.EdgeRoute(
                    r.relationshipId(),
                    pts,
                    r.fromSide(),
                    r.toSide(),
                    r.fromAngleDeg(),
                    r.toAngleDeg(),
                    round1(nudged[0]),
                    round1(nudged[1]),
                    r.label()));
        }
        return out;
    }

    static double badgeWidth(String label) {
        return label.length() * 6.0 + 8.0;
    }

    static double columnBadgeGutter(ErdModel.ErdColumn col) {
        double gutter = 0.0;
        if (col.primaryKey() && col.foreignKey()) {
            gutter += badgeWidth("PFK") + BADGE_GAP;
        } else if (col.primaryKey()) {
            gutter += badgeWidth("PK") + BADGE_GAP;
        } else if (col.foreignKey()) {
            gutter += badgeWidth("FK") + BADGE_GAP;
        }
        if (col.unique() && !col.primaryKey()) {
            gutter += badgeWidth("UQ") + BADGE_GAP;
        }
        return gutter;
    }

    static double entityBadgeGutter(ErdModel.ErdEntity entity) {
        double maxGutter = 0.0;
        for (ErdModel.ErdColumn col : entity.columns()) {
            maxGutter = Math.max(maxGutter, columnBadgeGutter(col));
        }
        return maxGutter;
    }

    private static double[] measureBox(ErdModel.ErdEntity entity, ErdMode mode) {
        if (mode == ErdMode.OVERVIEW) {
            double titleW = entity.name().length() * 8.4 + 38.0 + (entity.isView() ? 46.0 : 0.0);
            return new double[]{clamp(titleW, OV_MIN_W, OV_MAX_W), OV_HEADER_H};
        }
        double maxW = entity.name().length() * 8.6 + 44.0 + (entity.isView() ? 46.0 : 0.0);
        double badgeGutter = entityBadgeGutter(entity);
        for (ErdModel.ErdColumn col : entity.columns()) {
            double namePx = col.name().length() * (col.primaryKey() ? 7.6 : 7.3);
            String typeLabel = col.dataType() == null ? "" : col.dataType();
            double typePx = typeLabel.length() * 6.4 + (!col.nullable() ? 22.0 : 0.0);
            maxW = Math.max(maxW, ROW_LEFT_PAD + badgeGutter + namePx + 24.0 + typePx + 14.0);
        }
        int rowCount = Math.max(1, entity.columns().size());
        double height = DET_HEADER_H + DET_BODY_PAD + rowCount * DET_ROW_H;
        return new double[]{clamp(maxW, DET_MIN_W, DET_MAX_W), height};
    }

    // ==================== Auto-layout & Crossing-Free Routing ====================

    private record AutoLayoutResult(
            Map<String, ErdModel.Point> rawPositions,
            List<ErdModel.EdgeRoute> routes,
            double shiftX,
            double shiftY) {
    }

    private record ResolvedRel(ErdModel.ErdRelationship rel, String fromName, String toName) {
    }

    private record LayoutNode(String id, String entityName, boolean dummy, String relId) {
    }

    private record AdjEdge(String u, String v, String relId) {
    }

    private record ComponentPlacement(
            Map<String, ErdModel.Point> positions,
            List<ErdModel.EdgeRoute> routes,
            double width,
            double height) {
    }

    private static AutoLayoutResult computeAutoLayoutAndRoutes(
            List<ErdModel.ErdEntity> entities,
            List<ErdModel.ErdRelationship> rels,
            ErdMode mode,
            Map<String, double[]> sizeByName,
            Map<String, String> canonNameByLower,
            double headerH,
            double rowH) {
        double hGap = mode == ErdMode.DETAILED ? DET_H_GAP : OV_H_GAP;
        double vGap = mode == ErdMode.DETAILED ? DET_V_GAP : OV_V_GAP;
        int maxPerLayer = mode == ErdMode.DETAILED ? DET_MAX_PER_LAYER : OV_MAX_PER_LAYER;

        Map<String, Set<String>> undirected = new LinkedHashMap<>();
        Set<String> hasSelfEdge = new HashSet<>();
        List<ResolvedRel> resolvedRels = new ArrayList<>();
        for (ErdModel.ErdEntity e : entities) {
            undirected.put(e.name(), new LinkedHashSet<>());
        }
        for (ErdModel.ErdRelationship r : rels) {
            String from = canonNameByLower.get(r.fromTable().toLowerCase(Locale.ROOT));
            String to = canonNameByLower.get(r.toTable().toLowerCase(Locale.ROOT));
            if (from == null || to == null) {
                continue;
            }
            resolvedRels.add(new ResolvedRel(r, from, to));
            if (from.equals(to)) {
                hasSelfEdge.add(from);
            } else {
                undirected.get(from).add(to);
                undirected.get(to).add(from);
            }
        }

        Set<String> visited = new HashSet<>();
        List<List<String>> connectedComponents = new ArrayList<>();
        List<String> isolated = new ArrayList<>();
        for (ErdModel.ErdEntity e : entities) {
            String start = e.name();
            if (visited.contains(start)) {
                continue;
            }
            if (undirected.get(start).isEmpty() && !hasSelfEdge.contains(start)) {
                visited.add(start);
                isolated.add(start);
                continue;
            }
            List<String> comp = new ArrayList<>();
            Deque<String> queue = new ArrayDeque<>();
            queue.add(start);
            visited.add(start);
            while (!queue.isEmpty()) {
                String cur = queue.poll();
                comp.add(cur);
                for (String nxt : undirected.get(cur)) {
                    if (visited.add(nxt)) {
                        queue.add(nxt);
                    }
                }
            }
            comp.sort(String::compareToIgnoreCase);
            connectedComponents.add(comp);
        }

        connectedComponents.sort(Comparator
                .<List<String>>comparingInt(List::size).reversed()
                .thenComparing(c -> c.getFirst().toLowerCase(Locale.ROOT)));

        List<ComponentPlacement> placedComps = new ArrayList<>();
        for (List<String> comp : connectedComponents) {
            Set<String> compSet = new HashSet<>(comp);
            List<ResolvedRel> compRels = new ArrayList<>();
            for (ResolvedRel rr : resolvedRels) {
                if (compSet.contains(rr.fromName) && compSet.contains(rr.toName)) {
                    compRels.add(rr);
                }
            }
            placedComps.add(layoutComponent(comp, compRels, sizeByName, mode, headerH, rowH, hGap, vGap, maxPerLayer));
        }

        Map<String, ErdModel.Point> rawOut = new LinkedHashMap<>();
        List<ErdModel.EdgeRoute> allRoutes = new ArrayList<>();

        double totalCompAreaW = 0.0;
        double maxCompH = 0.0;
        for (ComponentPlacement cp : placedComps) {
            totalCompAreaW += cp.width;
            maxCompH = Math.max(maxCompH, cp.height);
        }
        double targetRowW = Math.clamp(
                Math.sqrt(Math.max(1.0, totalCompAreaW * Math.max(260.0, maxCompH))) * 1.45,
                1180.0,
                2000.0);

        double cursorX = PAD;
        double cursorY = PAD;
        double rowMaxH = 0.0;
        double overallMaxX = PAD;
        for (ComponentPlacement cp : placedComps) {
            if (cursorX > PAD && (cursorX + cp.width) > (PAD + targetRowW)) {
                cursorX = PAD;
                cursorY += rowMaxH + COMP_GAP;
                rowMaxH = 0.0;
            }
            final double ox = cursorX;
            final double oy = cursorY;
            for (Map.Entry<String, ErdModel.Point> e : cp.positions.entrySet()) {
                rawOut.put(e.getKey(), new ErdModel.Point(ox + e.getValue().x(), oy + e.getValue().y()));
            }
            for (ErdModel.EdgeRoute er : cp.routes) {
                List<ErdModel.Point> shifted = er.points().stream()
                        .map(pt -> new ErdModel.Point(ox + pt.x(), oy + pt.y()))
                        .toList();
                allRoutes.add(new ErdModel.EdgeRoute(
                        er.relationshipId(),
                        shifted,
                        er.fromSide(),
                        er.toSide(),
                        er.fromAngleDeg(),
                        er.toAngleDeg(),
                        er.labelX() + ox,
                        er.labelY() + oy,
                        er.label()));
            }
            cursorX += cp.width + COMP_GAP;
            rowMaxH = Math.max(rowMaxH, cp.height);
            overallMaxX = Math.max(overallMaxX, cursorX - COMP_GAP);
        }

        if (!isolated.isEmpty()) {
            isolated.sort(String::compareToIgnoreCase);
            double isoStartY = placedComps.isEmpty() ? PAD : (cursorY + rowMaxH + COMP_GAP);
            double isoRowMaxW = Math.max(
                    overallMaxX - PAD,
                    maxPerLayer * ((mode == ErdMode.DETAILED ? 290.0 : 210.0) + hGap));
            double ix = PAD;
            double iy = isoStartY;
            double isoRowH = 0.0;
            int inRow = 0;
            for (String name : isolated) {
                double[] sz = sizeByName.get(name);
                if (inRow > 0 && (inRow >= maxPerLayer || (ix + sz[0]) > (PAD + isoRowMaxW))) {
                    ix = PAD;
                    iy += isoRowH + vGap * 0.72;
                    isoRowH = 0.0;
                    inRow = 0;
                }
                rawOut.put(name, new ErdModel.Point(ix, iy));
                ix += sz[0] + hGap;
                isoRowH = Math.max(isoRowH, sz[1]);
                inRow++;
            }
        }

        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        for (ErdModel.Point p : rawOut.values()) {
            minX = Math.min(minX, p.x());
            minY = Math.min(minY, p.y());
        }
        double shiftX = rawOut.isEmpty() ? 0.0 : (PAD - minX);
        double shiftY = rawOut.isEmpty() ? 0.0 : (PAD - minY);
        if (Math.abs(shiftX) < 0.01) shiftX = 0.0;
        if (Math.abs(shiftY) < 0.01) shiftY = 0.0;

        return new AutoLayoutResult(rawOut, allRoutes, shiftX, shiftY);
    }

    private static ComponentPlacement layoutComponent(
            List<String> nodes,
            List<ResolvedRel> compRels,
            Map<String, double[]> sizeByName,
            ErdMode mode,
            double headerH,
            double rowH,
            double hGap,
            double vGap,
            int maxPerLayer) {
        List<ResolvedRel> selfRels = new ArrayList<>();
        List<ResolvedRel> crossRels = new ArrayList<>();
        Map<String, Integer> selfLoopCount = new HashMap<>();
        for (ResolvedRel rr : compRels) {
            if (rr.fromName.equals(rr.toName)) {
                selfRels.add(rr);
                selfLoopCount.merge(rr.fromName, 1, Integer::sum);
            } else {
                crossRels.add(rr);
            }
        }
        selfRels.sort(Comparator.comparing(rr -> rr.rel.id()));
        crossRels.sort(Comparator.comparing(rr -> rr.rel.id()));

        // Phase 1a: Orient parent -> child and break cycles via DFS back-edge detection
        Map<String, Set<String>> uniqueAdj = new LinkedHashMap<>();
        for (String n : nodes) {
            uniqueAdj.put(n, new LinkedHashSet<>());
        }
        for (ResolvedRel rr : crossRels) {
            // Parent (referenced toName) above child (referencing fromName)
            uniqueAdj.get(rr.toName).add(rr.fromName);
        }
        Map<String, List<String>> sortedAdj = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> e : uniqueAdj.entrySet()) {
            List<String> list = new ArrayList<>(e.getValue());
            list.sort(String::compareToIgnoreCase);
            sortedAdj.put(e.getKey(), list);
        }

        Map<String, Integer> color = new HashMap<>();
        List<String[]> dagEdges = new ArrayList<>();
        for (String n : nodes) {
            if (color.getOrDefault(n, 0) == 0) {
                dfsBreakCycles(n, sortedAdj, color, dagEdges);
            }
        }

        // Phase 1b: Longest-path layering + bottom-up tightening for parent-only roots
        Map<String, List<String>> dagAdj = new LinkedHashMap<>();
        Map<String, Integer> inDeg = new HashMap<>();
        Map<String, Integer> origInDeg = new HashMap<>();
        for (String n : nodes) {
            dagAdj.put(n, new ArrayList<>());
            inDeg.put(n, 0);
            origInDeg.put(n, 0);
        }
        for (String[] e : dagEdges) {
            dagAdj.get(e[0]).add(e[1]);
            inDeg.merge(e[1], 1, Integer::sum);
            origInDeg.merge(e[1], 1, Integer::sum);
        }

        Map<String, Integer> layerOf = new HashMap<>();
        Deque<String> q = new ArrayDeque<>();
        for (String n : nodes) {
            if (inDeg.get(n) == 0) {
                layerOf.put(n, 0);
                q.add(n);
            }
        }
        while (!q.isEmpty()) {
            String u = q.poll();
            int lu = layerOf.getOrDefault(u, 0);
            for (String v : dagAdj.get(u)) {
                layerOf.merge(v, lu + 1, Math::max);
                int nextDeg = inDeg.merge(v, -1, Integer::sum);
                if (nextDeg == 0) {
                    q.add(v);
                }
            }
        }
        for (String n : nodes) {
            layerOf.putIfAbsent(n, 0);
        }

        // Tighten parent-only roots down to min(childLayer) - 1
        boolean tightened = true;
        while (tightened) {
            tightened = false;
            for (String n : nodes) {
                if (origInDeg.get(n) != 0 || dagAdj.get(n).isEmpty()) {
                    continue;
                }
                int minChild = Integer.MAX_VALUE;
                for (String child : dagAdj.get(n)) {
                    minChild = Math.min(minChild, layerOf.get(child));
                }
                int target = Math.max(0, minChild - 1);
                if (target > layerOf.get(n)) {
                    layerOf.put(n, target);
                    tightened = true;
                }
            }
        }

        int maxLayer = layerOf.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        List<List<String>> rawLayers = new ArrayList<>();
        for (int i = 0; i <= maxLayer; i++) {
            rawLayers.add(new ArrayList<>());
        }
        for (String n : nodes) {
            rawLayers.get(layerOf.get(n)).add(n);
        }

        // Wrap overly wide layers into sub-layers preserving strict downward DAG direction
        List<List<LayoutNode>> layers = new ArrayList<>();
        Map<String, Integer> finalLayerOf = new HashMap<>();
        for (List<String> l : rawLayers) {
            if (l.isEmpty()) {
                continue;
            }
            l.sort(String::compareToIgnoreCase);
            for (int i = 0; i < l.size(); i += maxPerLayer) {
                List<LayoutNode> sub = new ArrayList<>();
                int layerIdx = layers.size();
                for (String name : l.subList(i, Math.min(l.size(), i + maxPerLayer))) {
                    sub.add(new LayoutNode(name, name, false, null));
                    finalLayerOf.put(name, layerIdx);
                }
                layers.add(sub);
            }
        }

        // Phase 1c: Insert dummy nodes for every skip-layer edge (|lA - lB| > 1)
        List<AdjEdge> adjEdges = new ArrayList<>();
        Map<String, List<LayoutNode>> chainByRelId = new LinkedHashMap<>();
        Map<String, Boolean> topIsParentByRelId = new HashMap<>();
        List<ResolvedRel> sameLayerRels = new ArrayList<>();
        Map<String, LayoutNode> realNodeByName = new HashMap<>();
        for (List<LayoutNode> layer : layers) {
            for (LayoutNode ln : layer) {
                realNodeByName.put(ln.entityName, ln);
            }
        }

        int dummyCounter = 0;
        for (ResolvedRel rr : crossRels) {
            int lParent = finalLayerOf.get(rr.toName);
            int lChild = finalLayerOf.get(rr.fromName);
            if (lParent == lChild) {
                sameLayerRels.add(rr);
                continue;
            }
            boolean topIsParent = lParent < lChild;
            int lo = Math.min(lParent, lChild);
            int hi = Math.max(lParent, lChild);
            LayoutNode startNode = realNodeByName.get(topIsParent ? rr.toName : rr.fromName);
            LayoutNode endNode = realNodeByName.get(topIsParent ? rr.fromName : rr.toName);

            List<LayoutNode> chain = new ArrayList<>();
            chain.add(startNode);
            LayoutNode prev = startNode;
            for (int l = lo + 1; l < hi; l++) {
                String dummyId = "\u0000d_" + (++dummyCounter) + "_" + rr.rel.id();
                LayoutNode dummy = new LayoutNode(dummyId, null, true, rr.rel.id());
                layers.get(l).add(dummy);
                chain.add(dummy);
                adjEdges.add(new AdjEdge(prev.id, dummy.id, rr.rel.id()));
                prev = dummy;
            }
            chain.add(endNode);
            adjEdges.add(new AdjEdge(prev.id, endNode.id, rr.rel.id()));
            chainByRelId.put(rr.rel.id(), chain);
            topIsParentByRelId.put(rr.rel.id(), topIsParent);
        }

        // Phase 2: Multi-start exact crossing minimization (barycenter + transpose + sifting)
        layers = minimizeCrossings(layers, adjEdges);

        // Rebuild node -> (layerIdx, slotIdx) index maps after minimization
        Map<String, Integer> nodeLayerIdx = new HashMap<>();
        Map<String, Integer> nodeSlotIdx = new HashMap<>();
        for (int li = 0; li < layers.size(); li++) {
            List<LayoutNode> l = layers.get(li);
            for (int si = 0; si < l.size(); si++) {
                nodeLayerIdx.put(l.get(si).id, li);
                nodeSlotIdx.put(l.get(si).id, si);
            }
        }

        // Phase 3: Horizontal coordinate assignment with reserved dummy corridors and self-loop space
        Map<String, List<String>> upNb = new HashMap<>();
        Map<String, List<String>> downNb = new HashMap<>();
        for (List<LayoutNode> l : layers) {
            for (LayoutNode ln : l) {
                upNb.put(ln.id, new ArrayList<>());
                downNb.put(ln.id, new ArrayList<>());
            }
        }
        for (AdjEdge ae : adjEdges) {
            downNb.get(ae.u).add(ae.v);
            upNb.get(ae.v).add(ae.u);
        }

        double[] rowWidths = new double[layers.size()];
        double[] rowHeights = new double[layers.size()];
        double maxRowW = 0.0;
        for (int i = 0; i < layers.size(); i++) {
            List<LayoutNode> l = layers.get(i);
            double w = 0.0;
            double h = 0.0;
            for (int j = 0; j < l.size(); j++) {
                LayoutNode ln = l.get(j);
                double nw = nodeWidth(ln, sizeByName);
                double nh = ln.dummy ? 0.0 : sizeByName.get(ln.entityName)[1];
                if (j > 0) {
                    w += nodePairGap(l.get(j - 1), ln, hGap, selfLoopCount);
                }
                w += nw;
                h = Math.max(h, nh);
            }
            rowWidths[i] = w;
            rowHeights[i] = h;
            maxRowW = Math.max(maxRowW, w);
        }

        Map<String, Double> nodeX = new HashMap<>();
        for (int i = 0; i < layers.size(); i++) {
            List<LayoutNode> l = layers.get(i);
            double x = (maxRowW - rowWidths[i]) / 2.0;
            for (int j = 0; j < l.size(); j++) {
                LayoutNode ln = l.get(j);
                if (j > 0) {
                    x += nodePairGap(l.get(j - 1), ln, hGap, selfLoopCount);
                }
                nodeX.put(ln.id, x);
                x += nodeWidth(ln, sizeByName);
            }
        }

        // 4 alternating top-down / bottom-up X-alignment passes keeping order and clearance
        for (int pass = 0; pass < 4; pass++) {
            if (pass % 2 == 0) {
                for (int i = 1; i < layers.size(); i++) {
                    alignLayerX(layers.get(i), upNb, nodeX, sizeByName, hGap, selfLoopCount);
                }
            } else {
                for (int i = layers.size() - 2; i >= 0; i--) {
                    alignLayerX(layers.get(i), downNb, nodeX, sizeByName, hGap, selfLoopCount);
                }
            }
        }

        // Also gently center parent nodes over children once more so single-parent chains align straight
        for (int pass = 0; pass < 2; pass++) {
            for (int i = layers.size() - 2; i >= 0; i--) {
                alignLayerX(layers.get(i), downNb, nodeX, sizeByName, hGap, selfLoopCount);
            }
        }

        double minNodeX = Double.POSITIVE_INFINITY;
        for (double x : nodeX.values()) {
            minNodeX = Math.min(minNodeX, x);
        }
        if (Double.isFinite(minNodeX) && Math.abs(minNodeX) > 0.01) {
            for (Map.Entry<String, Double> e : nodeX.entrySet()) {
                e.setValue(e.getValue() - minNodeX);
            }
        }

        Map<String, Double> dummyX = new HashMap<>();
        for (List<LayoutNode> l : layers) {
            for (LayoutNode ln : l) {
                if (ln.dummy) {
                    dummyX.put(ln.id, nodeX.get(ln.id) + DUMMY_W / 2.0);
                }
            }
        }

        // Phase 4a: Build per-gap hops and allocate ordered ports on real boxes
        int numGaps = Math.max(0, layers.size() - 1);
        List<List<GapHop>> hopsByGap = new ArrayList<>();
        for (int g = 0; g < numGaps; g++) {
            hopsByGap.add(new ArrayList<>());
        }
        Map<String, List<GapHop>> hopsByRelId = new LinkedHashMap<>();
        Map<String, List<GapHop>> bottomHopsByEntity = new HashMap<>();
        Map<String, List<GapHop>> topHopsByEntity = new HashMap<>();

        for (Map.Entry<String, List<LayoutNode>> entry : chainByRelId.entrySet()) {
            String relId = entry.getKey();
            List<LayoutNode> chain = entry.getValue();
            List<GapHop> relHops = new ArrayList<>(chain.size() - 1);
            for (int j = 0; j < chain.size() - 1; j++) {
                LayoutNode up = chain.get(j);
                LayoutNode down = chain.get(j + 1);
                int g = nodeLayerIdx.get(up.id);
                GapHop hop = new GapHop(relId, j, up, down);
                double upCx = nodeCenterX(up, nodeX, sizeByName);
                double downCx = nodeCenterX(down, nodeX, sizeByName);
                hop.topX = up.dummy ? dummyX.get(up.id) : upCx;
                hop.botX = down.dummy ? dummyX.get(down.id) : downCx;
                hopsByGap.get(g).add(hop);
                relHops.add(hop);
                if (!up.dummy) {
                    bottomHopsByEntity.computeIfAbsent(up.entityName, _ -> new ArrayList<>()).add(hop);
                }
                if (!down.dummy) {
                    topHopsByEntity.computeIfAbsent(down.entityName, _ -> new ArrayList<>()).add(hop);
                }
            }
            hopsByRelId.put(relId, relHops);
        }

        // Sort and distribute bottom ports for every real box
        for (Map.Entry<String, List<GapHop>> e : bottomHopsByEntity.entrySet()) {
            String entity = e.getKey();
            double bx = nodeX.get(entity);
            double bw = sizeByName.get(entity)[0];
            List<GapHop> list = e.getValue();
            list.sort(Comparator
                    .<GapHop>comparingDouble(h -> h.botX)
                    .thenComparingInt(h -> nodeSlotIdx.get(h.down.id))
                    .thenComparing(h -> h.relId));
            double[] ports = distributePorts(bx + PORT_INSET_X, bx + bw - PORT_INSET_X, list.size());
            for (int i = 0; i < list.size(); i++) {
                list.get(i).topX = ports[i];
            }
        }

        // Sort and distribute top ports for every real box
        for (Map.Entry<String, List<GapHop>> e : topHopsByEntity.entrySet()) {
            String entity = e.getKey();
            double bx = nodeX.get(entity);
            double bw = sizeByName.get(entity)[0];
            List<GapHop> list = e.getValue();
            list.sort(Comparator
                    .<GapHop>comparingDouble(h -> h.topX)
                    .thenComparingInt(h -> nodeSlotIdx.get(h.up.id))
                    .thenComparing(h -> h.relId));
            double[] ports = distributePorts(bx + PORT_INSET_X, bx + bw - PORT_INSET_X, list.size());
            for (int i = 0; i < list.size(); i++) {
                list.get(i).botX = ports[i];
            }
        }

        // Second pass re-sort on boxes with multiple ports using updated opposite port coordinates
        for (Map.Entry<String, List<GapHop>> e : bottomHopsByEntity.entrySet()) {
            List<GapHop> list = e.getValue();
            if (list.size() <= 1) continue;
            String entity = e.getKey();
            double bx = nodeX.get(entity);
            double bw = sizeByName.get(entity)[0];
            list.sort(Comparator
                    .<GapHop>comparingDouble(h -> h.botX)
                    .thenComparingInt(h -> nodeSlotIdx.get(h.down.id))
                    .thenComparing(h -> h.relId));
            double[] ports = distributePorts(bx + PORT_INSET_X, bx + bw - PORT_INSET_X, list.size());
            for (int i = 0; i < list.size(); i++) {
                list.get(i).topX = ports[i];
            }
        }

        // Slide dummy corridors within neighbor clearance bounds to eliminate unnecessary skip-layer jogs
        straightenDummyCorridors(layers, hopsByRelId, hopsByGap, nodeLayerIdx, nodeSlotIdx, nodeX, dummyX, sizeByName, selfLoopCount);

        // Gentle straight-through snapping for single-port endpoints without disturbing X order
        for (int g = 0; g < numGaps; g++) {
            List<GapHop> hops = hopsByGap.get(g);
            for (GapHop h : hops) {
                double diff = Math.abs(h.topX - h.botX);
                if (diff < 0.01 || diff > ALIGN_SNAP) {
                    continue;
                }
                boolean upSingle = !h.up.dummy && bottomHopsByEntity.getOrDefault(h.up.entityName, List.of()).size() == 1;
                boolean downSingle = !h.down.dummy && topHopsByEntity.getOrDefault(h.down.entityName, List.of()).size() == 1;
                if (h.up.dummy && downSingle) {
                    double bx = nodeX.get(h.down.entityName);
                    double bw = sizeByName.get(h.down.entityName)[0];
                    if (h.topX >= bx + PORT_INSET_X && h.topX <= bx + bw - PORT_INSET_X) {
                        h.botX = h.topX;
                    }
                } else if (h.down.dummy && upSingle) {
                    double bx = nodeX.get(h.up.entityName);
                    double bw = sizeByName.get(h.up.entityName)[0];
                    if (h.botX >= bx + PORT_INSET_X && h.botX <= bx + bw - PORT_INSET_X) {
                        h.topX = h.botX;
                    }
                } else if (upSingle && downSingle) {
                    double mid = (h.topX + h.botX) / 2.0;
                    double ux = nodeX.get(h.up.entityName);
                    double uw = sizeByName.get(h.up.entityName)[0];
                    double dx = nodeX.get(h.down.entityName);
                    double dw = sizeByName.get(h.down.entityName)[0];
                    if (mid >= ux + PORT_INSET_X && mid <= ux + uw - PORT_INSET_X
                            && mid >= dx + PORT_INSET_X && mid <= dx + dw - PORT_INSET_X) {
                        h.topX = mid;
                        h.botX = mid;
                    }
                }
            }
        }

        // Phase 4b: VCG channel track assignment per layer gap
        int[] gapTrackCount = new int[numGaps];
        double[] gapHeights = new double[numGaps];
        for (int g = 0; g < numGaps; g++) {
            List<GapHop> jogs = new ArrayList<>();
            for (GapHop h : hopsByGap.get(g)) {
                if (Math.abs(h.topX - h.botX) >= 1.5) {
                    jogs.add(h);
                }
            }
            int numTracks = assignVcgTracks(jogs);
            gapTrackCount[g] = numTracks;
            gapHeights[g] = numTracks == 0 ? vGap : Math.max(vGap, 44.0 + numTracks * TRACK_STEP);
        }

        // Assign final Y coordinates per layer incorporating expanded channel gap heights
        double[] layerTopY = new double[layers.size()];
        double[] layerBottomY = new double[layers.size()];
        double curY = 0.0;
        for (int i = 0; i < layers.size(); i++) {
            layerTopY[i] = curY;
            layerBottomY[i] = curY + rowHeights[i];
            if (i < numGaps) {
                curY = layerBottomY[i] + gapHeights[i];
            } else {
                curY = layerBottomY[i];
            }
        }

        // Convert track indices into Y coordinates centered inside each gap
        for (int g = 0; g < numGaps; g++) {
            int tCount = gapTrackCount[g];
            if (tCount <= 0) {
                continue;
            }
            double span = (tCount - 1) * TRACK_STEP;
            double firstY = (layerBottomY[g] + layerTopY[g + 1] - span) / 2.0;
            double minAllowed = layerBottomY[g] + TRACK_MARGIN;
            double maxAllowed = layerTopY[g + 1] - TRACK_MARGIN;
            if (firstY < minAllowed) {
                firstY = minAllowed;
            }
            for (GapHop h : hopsByGap.get(g)) {
                if (h.track >= 0) {
                    h.trackY = clamp(firstY + h.track * TRACK_STEP, minAllowed, maxAllowed);
                }
            }
        }

        // Place real boxes
        Map<String, ErdModel.Point> pos = new LinkedHashMap<>();
        Map<String, ErdModel.EntityBox> boxMap = new LinkedHashMap<>();
        for (int i = 0; i < layers.size(); i++) {
            for (LayoutNode ln : layers.get(i)) {
                if (ln.dummy) {
                    continue;
                }
                double[] sz = sizeByName.get(ln.entityName);
                double x = nodeX.get(ln.entityName);
                double y = layerTopY[i] + (rowHeights[i] - sz[1]) * 0.2;
                pos.put(ln.entityName, new ErdModel.Point(x, y));
                boxMap.put(ln.entityName, new ErdModel.EntityBox(ln.entityName, x, y, sz[0], sz[1], headerH, rowH));
            }
        }

        // Phase 4c: Assemble polylines for cross-layer edges
        List<ErdModel.EdgeRoute> routes = new ArrayList<>(compRels.size());
        Map<String, ResolvedRel> relById = new HashMap<>();
        for (ResolvedRel rr : compRels) {
            relById.put(rr.rel.id(), rr);
        }

        for (Map.Entry<String, List<GapHop>> entry : hopsByRelId.entrySet()) {
            String relId = entry.getKey();
            ResolvedRel rr = relById.get(relId);
            List<GapHop> hops = entry.getValue();
            GapHop first = hops.getFirst();
            GapHop last = hops.getLast();
            ErdModel.EntityBox topBox = boxMap.get(first.up.entityName);
            ErdModel.EntityBox botBox = boxMap.get(last.down.entityName);

            List<ErdModel.Point> pts = new ArrayList<>();
            pts.add(new ErdModel.Point(first.topX, topBox.y() + topBox.height()));
            for (GapHop h : hops) {
                if (Math.abs(h.topX - h.botX) >= 1.5) {
                    pts.add(new ErdModel.Point(h.topX, h.trackY));
                    pts.add(new ErdModel.Point(h.botX, h.trackY));
                }
            }
            pts.add(new ErdModel.Point(last.botX, botBox.y()));
            pts = simplifyOrthogonalPolyline(pts);

            boolean topIsParent = Boolean.TRUE.equals(topIsParentByRelId.get(relId));
            String fromSide;
            String toSide;
            double fromAngle;
            double toAngle;
            if (topIsParent) {
                // Reverse so points[0] is on child (fromTable) and points[last] is on parent (toTable)
                List<ErdModel.Point> rev = new ArrayList<>(pts);
                Collections.reverse(rev);
                pts = rev;
                fromSide = "top";
                toSide = "bottom";
                fromAngle = -90.0;
                toAngle = 90.0;
            } else {
                fromSide = "bottom";
                toSide = "top";
                fromAngle = 90.0;
                toAngle = -90.0;
            }

            String label = formatEdgeLabel(rr.rel, mode);
            double[] lp = pickEdgeLabelPoint(pts);
            routes.add(new ErdModel.EdgeRoute(relId, pts, fromSide, toSide, fromAngle, toAngle, lp[0], lp[1], label));
        }

        // Same-layer edges (defensive fallback if any exist)
        if (!sameLayerRels.isEmpty()) {
            List<ErdModel.EntityBox> allBoxes = new ArrayList<>(boxMap.values());
            routes.addAll(routeSameLayerFallback(sameLayerRels, boxMap, allBoxes, mode));
        }

        // Self-referential edges grouped per entity on right side
        Map<String, List<ResolvedRel>> selfGroups = new LinkedHashMap<>();
        for (ResolvedRel rr : selfRels) {
            selfGroups.computeIfAbsent(rr.fromName, _ -> new ArrayList<>()).add(rr);
        }
        for (Map.Entry<String, List<ResolvedRel>> entry : selfGroups.entrySet()) {
            ErdModel.EntityBox box = boxMap.get(entry.getKey());
            List<ResolvedRel> group = entry.getValue();
            group.sort(Comparator.comparing(rr -> rr.rel.id()));
            for (int slot = 0; slot < group.size(); slot++) {
                ResolvedRel rr = group.get(slot);
                routes.add(routeSelfEdge(rr.rel, box, slot, formatEdgeLabel(rr.rel, mode)));
            }
        }

        // Shift component right if a straightened dummy corridor moved left of x=0,
        // and compute tight component width/height including self-loops so adjacent components don't overlap
        double minPointX = 0.0;
        for (ErdModel.EntityBox b : boxMap.values()) {
            minPointX = Math.min(minPointX, b.x());
        }
        for (ErdModel.EdgeRoute er : routes) {
            for (ErdModel.Point pt : er.points()) {
                minPointX = Math.min(minPointX, pt.x() - 18.0);
            }
        }
        double compShiftX = minPointX < 0.0 ? -minPointX : 0.0;
        if (compShiftX > 0.0) {
            for (Map.Entry<String, ErdModel.Point> e : pos.entrySet()) {
                e.setValue(new ErdModel.Point(e.getValue().x() + compShiftX, e.getValue().y()));
            }
            for (Map.Entry<String, ErdModel.EntityBox> e : boxMap.entrySet()) {
                ErdModel.EntityBox b = e.getValue();
                e.setValue(new ErdModel.EntityBox(
                        b.entityName(), b.x() + compShiftX, b.y(), b.width(), b.height(), b.headerHeight(), b.rowHeight()));
            }
            List<ErdModel.EdgeRoute> shiftedRoutes = new ArrayList<>(routes.size());
            for (ErdModel.EdgeRoute er : routes) {
                List<ErdModel.Point> sPts = er.points().stream()
                        .map(pt -> new ErdModel.Point(pt.x() + compShiftX, pt.y()))
                        .toList();
                shiftedRoutes.add(new ErdModel.EdgeRoute(
                        er.relationshipId(),
                        sPts,
                        er.fromSide(),
                        er.toSide(),
                        er.fromAngleDeg(),
                        er.toAngleDeg(),
                        er.labelX() + compShiftX,
                        er.labelY(),
                        er.label()));
            }
            routes = shiftedRoutes;
        }
        double maxX = 0.0;
        double maxY = curY;
        for (ErdModel.EntityBox b : boxMap.values()) {
            maxX = Math.max(maxX, b.x() + b.width());
            maxY = Math.max(maxY, b.y() + b.height());
        }
        for (ErdModel.EdgeRoute er : routes) {
            for (ErdModel.Point pt : er.points()) {
                maxX = Math.max(maxX, pt.x() + 18.0);
                maxY = Math.max(maxY, pt.y() + 18.0);
            }
        }
        return new ComponentPlacement(pos, routes, maxX, maxY);
    }

    private static void straightenDummyCorridors(
            List<List<LayoutNode>> layers,
            Map<String, List<GapHop>> hopsByRelId,
            List<List<GapHop>> hopsByGap,
            Map<String, Integer> nodeLayerIdx,
            Map<String, Integer> nodeSlotIdx,
            Map<String, Double> nodeX,
            Map<String, Double> dummyX,
            Map<String, double[]> sizeByName,
            Map<String, Integer> selfLoopCount) {
        for (int pass = 0; pass < 2; pass++) {
            for (List<GapHop> hops : hopsByRelId.values()) {
                if (hops.size() < 2) {
                    continue;
                }
                double startX = hops.getFirst().topX;
                double endX = hops.getLast().botX;
                int numDummies = hops.size() - 1;

                double chainMin = Double.NEGATIVE_INFINITY;
                double chainMax = Double.POSITIVE_INFINITY;
                double[] dMin = new double[numDummies];
                double[] dMax = new double[numDummies];
                for (int j = 0; j < numDummies; j++) {
                    LayoutNode dummy = hops.get(j).down;
                    double[] bounds = dummyCorridorBounds(dummy, layers, nodeLayerIdx, nodeSlotIdx, nodeX, dummyX, sizeByName, selfLoopCount);
                    dMin[j] = bounds[0];
                    dMax[j] = bounds[1];
                    chainMin = Math.max(chainMin, bounds[0]);
                    chainMax = Math.min(chainMax, bounds[1]);
                }

                if (chainMin <= chainMax) {
                    boolean startOk = startX >= chainMin && startX <= chainMax;
                    boolean endOk = endX >= chainMin && endX <= chainMax;
                    double targetX;
                    if (startOk && endOk) {
                        int firstGap = nodeLayerIdx.get(hops.getFirst().up.id);
                        int lastGap = nodeLayerIdx.get(hops.getLast().up.id);
                        int startConflicts = countHorizontalConflicts(hops.getLast(), startX, endX, hopsByGap.get(lastGap));
                        int endConflicts = countHorizontalConflicts(hops.getFirst(), startX, endX, hopsByGap.get(firstGap));
                        targetX = endConflicts < startConflicts ? endX : startX;
                    } else if (startOk) {
                        targetX = startX;
                    } else if (endOk) {
                        targetX = endX;
                    } else {
                        targetX = clamp((startX + endX) / 2.0, chainMin, chainMax);
                    }
                    for (int j = 0; j < numDummies; j++) {
                        LayoutNode dummy = hops.get(j).down;
                        dummyX.put(dummy.id, targetX);
                        hops.get(j).botX = targetX;
                        hops.get(j + 1).topX = targetX;
                    }
                } else {
                    for (int j = 0; j < numDummies; j++) {
                        if (dMin[j] > dMax[j]) {
                            continue;
                        }
                        double desired;
                        if (j == 0) {
                            desired = startX;
                        } else if (j == numDummies - 1) {
                            desired = endX;
                        } else {
                            desired = dummyX.get(hops.get(j - 1).down.id);
                        }
                        double targetX = clamp(desired, dMin[j], dMax[j]);
                        LayoutNode dummy = hops.get(j).down;
                        dummyX.put(dummy.id, targetX);
                        hops.get(j).botX = targetX;
                        hops.get(j + 1).topX = targetX;
                    }
                }
            }
        }
    }

    private static double[] dummyCorridorBounds(
            LayoutNode dummy,
            List<List<LayoutNode>> layers,
            Map<String, Integer> nodeLayerIdx,
            Map<String, Integer> nodeSlotIdx,
            Map<String, Double> nodeX,
            Map<String, Double> dummyX,
            Map<String, double[]> sizeByName,
            Map<String, Integer> selfLoopCount) {
        int li = nodeLayerIdx.get(dummy.id);
        int si = nodeSlotIdx.get(dummy.id);
        List<LayoutNode> layer = layers.get(li);
        double leftBound = Double.NEGATIVE_INFINITY;
        if (si > 0) {
            LayoutNode prev = layer.get(si - 1);
            if (prev.dummy) {
                leftBound = dummyX.get(prev.id) + 22.0;
            } else {
                double prevRight = nodeX.get(prev.entityName) + sizeByName.get(prev.entityName)[0];
                int loops = selfLoopCount.getOrDefault(prev.entityName, 0);
                double pad = Math.max(26.0, loops > 0 ? (SELF_LOOP_BASE + (loops - 1) * SELF_LOOP_STEP + 24.0) : 0.0);
                leftBound = prevRight + pad;
            }
        }
        double rightBound = Double.POSITIVE_INFINITY;
        if (si < layer.size() - 1) {
            LayoutNode next = layer.get(si + 1);
            if (next.dummy) {
                rightBound = dummyX.get(next.id) - 22.0;
            } else {
                rightBound = nodeX.get(next.entityName) - 26.0;
            }
        }
        return new double[]{leftBound, rightBound};
    }

    private static int countHorizontalConflicts(GapHop self, double x1, double x2, List<GapHop> gapHops) {
        double lo = Math.min(x1, x2) - 3.0;
        double hi = Math.max(x1, x2) + 3.0;
        int conflicts = 0;
        for (GapHop other : gapHops) {
            if (other == self) {
                continue;
            }
            if ((other.topX >= lo && other.topX <= hi) || (other.botX >= lo && other.botX <= hi)) {
                conflicts++;
            }
        }
        return conflicts;
    }

    private static final class GapHop {
        final String relId;
        final int hopIndex;
        final LayoutNode up;
        final LayoutNode down;
        double topX;
        double botX;
        int track = -1;
        double trackY;

        GapHop(String relId, int hopIndex, LayoutNode up, LayoutNode down) {
            this.relId = relId;
            this.hopIndex = hopIndex;
            this.up = up;
            this.down = down;
        }
    }

    private static int assignVcgTracks(List<GapHop> jogs) {
        int k = jogs.size();
        if (k == 0) {
            return 0;
        }
        double[] minX = new double[k];
        double[] maxX = new double[k];
        for (int i = 0; i < k; i++) {
            GapHop h = jogs.get(i);
            minX[i] = Math.min(h.topX, h.botX);
            maxX[i] = Math.max(h.topX, h.botX);
        }

        List<Set<Integer>> out = new ArrayList<>(k);
        List<Set<Integer>> in = new ArrayList<>(k);
        for (int i = 0; i < k; i++) {
            out.add(new HashSet<>());
            in.add(new HashSet<>());
        }
        for (int a = 0; a < k; a++) {
            for (int b = 0; b < k; b++) {
                if (a == b) continue;
                // b's top vertical lies inside a's horizontal -> b must turn BEFORE a (b -> a)
                if (jogs.get(b).topX >= minX[a] - 3.0 && jogs.get(b).topX <= maxX[a] + 3.0) {
                    if (out.get(b).add(a)) {
                        in.get(a).add(b);
                    }
                }
                // b's bottom vertical lies inside a's horizontal -> a must turn BEFORE b (a -> b)
                if (jogs.get(b).botX >= minX[a] - 3.0 && jogs.get(b).botX <= maxX[a] + 3.0) {
                    if (out.get(a).add(b)) {
                        in.get(b).add(a);
                    }
                }
            }
        }

        boolean[] assigned = new boolean[k];
        int[] trackOf = new int[k];
        Map<Integer, List<double[]>> intervalsByTrack = new HashMap<>();
        int remaining = k;
        int maxTrack = -1;

        while (remaining > 0) {
            int pick = -1;
            int bestInDeg = Integer.MAX_VALUE;
            double bestSpan = Double.POSITIVE_INFINITY;
            String bestId = null;

            for (int i = 0; i < k; i++) {
                if (assigned[i]) continue;
                int curIn = 0;
                for (int p : in.get(i)) {
                    if (!assigned[p]) curIn++;
                }
                double span = maxX[i] - minX[i];
                String id = jogs.get(i).relId + "#" + jogs.get(i).hopIndex;
                if (curIn < bestInDeg
                        || (curIn == bestInDeg && span < bestSpan - 0.01)
                        || (curIn == bestInDeg && Math.abs(span - bestSpan) <= 0.01 && (bestId == null || id.compareTo(bestId) < 0))) {
                    bestInDeg = curIn;
                    bestSpan = span;
                    bestId = id;
                    pick = i;
                }
            }

            int minTrack = 0;
            for (int p : in.get(pick)) {
                if (assigned[p]) {
                    minTrack = Math.max(minTrack, trackOf[p] + 1);
                }
            }

            int t = minTrack;
            while (intervalOverlapsTrack(minX[pick], maxX[pick], intervalsByTrack.get(t))) {
                t++;
            }
            assigned[pick] = true;
            trackOf[pick] = t;
            jogs.get(pick).track = t;
            intervalsByTrack.computeIfAbsent(t, _ -> new ArrayList<>()).add(new double[]{minX[pick], maxX[pick]});
            maxTrack = Math.max(maxTrack, t);
            remaining--;
        }

        return maxTrack + 1;
    }

    private static boolean intervalOverlapsTrack(double minX, double maxX, List<double[]> intervals) {
        if (intervals == null) {
            return false;
        }
        for (double[] iv : intervals) {
            if (maxX + 6.0 >= iv[0] && minX - 6.0 <= iv[1]) {
                return true;
            }
        }
        return false;
    }

    private static List<List<LayoutNode>> minimizeCrossings(List<List<LayoutNode>> initialLayers, List<AdjEdge> adjEdges) {
        int numLayers = initialLayers.size();
        if (numLayers <= 1 || adjEdges.isEmpty()) {
            return initialLayers;
        }

        Map<String, LayoutNode> nodeById = new HashMap<>();
        List<LayoutNode> allNodes = new ArrayList<>();
        for (List<LayoutNode> l : initialLayers) {
            for (LayoutNode ln : l) {
                nodeById.put(ln.id, ln);
                allNodes.add(ln);
            }
        }

        Map<String, List<String>> upNb = new HashMap<>();
        Map<String, List<String>> downNb = new HashMap<>();
        Map<String, Integer> degree = new HashMap<>();
        for (LayoutNode ln : allNodes) {
            upNb.put(ln.id, new ArrayList<>());
            downNb.put(ln.id, new ArrayList<>());
            degree.put(ln.id, 0);
        }
        for (AdjEdge ae : adjEdges) {
            downNb.get(ae.u).add(ae.v);
            upNb.get(ae.v).add(ae.u);
            degree.merge(ae.u, 1, Integer::sum);
            degree.merge(ae.v, 1, Integer::sum);
        }

        List<List<AdjEdge>> edgesByGap = new ArrayList<>(numLayers - 1);
        for (int g = 0; g < numLayers - 1; g++) {
            edgesByGap.add(new ArrayList<>());
        }
        Map<String, Integer> layerIdxById = new HashMap<>();
        for (int i = 0; i < numLayers; i++) {
            for (LayoutNode ln : initialLayers.get(i)) {
                layerIdxById.put(ln.id, i);
            }
        }
        for (AdjEdge ae : adjEdges) {
            edgesByGap.get(layerIdxById.get(ae.u)).add(ae);
        }

        List<List<List<LayoutNode>>> seeds = buildCandidateSeeds(initialLayers, downNb, degree, layerIdxById, nodeById);
        List<List<LayoutNode>> bestLayers = copyLayers(initialLayers);
        long[] bestScore = scoreLayout(bestLayers, edgesByGap);

        for (List<List<LayoutNode>> seed : seeds) {
            List<List<LayoutNode>> cur = copyLayers(seed);
            long[] curScore = scoreLayout(cur, edgesByGap);
            if (isBetterScore(curScore, bestScore)) {
                bestScore = curScore;
                bestLayers = copyLayers(cur);
            }

            for (int iter = 0; iter < MAX_SWEEP_ITERS; iter++) {
                boolean downward = (iter % 2 == 0);
                if (downward) {
                    for (int i = 1; i < numLayers; i++) {
                        sortLayerByBarycenter(cur.get(i), cur.get(i - 1), upNb);
                        transposeLayer(cur, i, edgesByGap);
                        siftLayer(cur, i, edgesByGap);
                    }
                } else {
                    for (int i = numLayers - 2; i >= 0; i--) {
                        sortLayerByBarycenter(cur.get(i), cur.get(i + 1), downNb);
                        transposeLayer(cur, i, edgesByGap);
                        siftLayer(cur, i, edgesByGap);
                    }
                }
                long[] afterScore = scoreLayout(cur, edgesByGap);
                if (isBetterScore(afterScore, bestScore)) {
                    bestScore = afterScore;
                    bestLayers = copyLayers(cur);
                }
                if (afterScore[0] == curScore[0] && afterScore[1] == curScore[1] && iter >= 2) {
                    break;
                }
                curScore = afterScore;
            }
            if (bestScore[0] == 0 && bestScore[1] == 0) {
                break;
            }
        }
        return bestLayers;
    }

    private static List<List<List<LayoutNode>>> buildCandidateSeeds(
            List<List<LayoutNode>> base,
            Map<String, List<String>> downNb,
            Map<String, Integer> degree,
            Map<String, Integer> layerIdxById,
            Map<String, LayoutNode> nodeById) {
        List<List<List<LayoutNode>>> seeds = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        // 1. Alphabetical
        List<List<LayoutNode>> s1 = copyLayers(base);
        for (List<LayoutNode> l : s1) l.sort(Comparator.comparing(LayoutNode::id));
        addSeedIfNew(seeds, seenKeys, s1);

        // 2. Reverse alphabetical
        List<List<LayoutNode>> s2 = copyLayers(base);
        for (List<LayoutNode> l : s2) l.sort(Comparator.comparing(LayoutNode::id).reversed());
        addSeedIfNew(seeds, seenKeys, s2);

        // 3. Degree descending
        List<List<LayoutNode>> s3 = copyLayers(base);
        for (List<LayoutNode> l : s3) {
            l.sort(Comparator.<LayoutNode>comparingInt(n -> degree.getOrDefault(n.id, 0)).reversed()
                    .thenComparing(LayoutNode::id));
        }
        addSeedIfNew(seeds, seenKeys, s3);

        // 4. Degree ascending
        List<List<LayoutNode>> s4 = copyLayers(base);
        for (List<LayoutNode> l : s4) {
            l.sort(Comparator.<LayoutNode>comparingInt(n -> degree.getOrDefault(n.id, 0))
                    .thenComparing(LayoutNode::id));
        }
        addSeedIfNew(seeds, seenKeys, s4);

        // 5. DFS pre-order from layer-0 roots sorted alphabetically
        List<List<LayoutNode>> s5 = buildDfsSeed(base, downNb, layerIdxById, nodeById,
                Comparator.comparing(LayoutNode::id));
        addSeedIfNew(seeds, seenKeys, s5);

        // 6. DFS pre-order from layer-0 roots sorted reverse-alphabetically
        List<List<LayoutNode>> s6 = buildDfsSeed(base, downNb, layerIdxById, nodeById,
                Comparator.comparing(LayoutNode::id).reversed());
        addSeedIfNew(seeds, seenKeys, s6);

        // 7. DFS pre-order from highest-degree layer-0 roots
        List<List<LayoutNode>> s7 = buildDfsSeed(base, downNb, layerIdxById, nodeById,
                Comparator.<LayoutNode>comparingInt(n -> degree.getOrDefault(n.id, 0)).reversed()
                        .thenComparing(LayoutNode::id));
        addSeedIfNew(seeds, seenKeys, s7);

        // 8. Reverse of seed 5
        List<List<LayoutNode>> s8 = copyLayers(s5);
        for (List<LayoutNode> l : s8) Collections.reverse(l);
        addSeedIfNew(seeds, seenKeys, s8);

        return seeds;
    }

    private static List<List<LayoutNode>> buildDfsSeed(
            List<List<LayoutNode>> base,
            Map<String, List<String>> downNb,
            Map<String, Integer> layerIdxById,
            Map<String, LayoutNode> nodeById,
            Comparator<LayoutNode> cmp) {
        List<List<LayoutNode>> out = new ArrayList<>(base.size());
        for (int i = 0; i < base.size(); i++) {
            out.add(new ArrayList<>());
        }
        Set<String> visited = new HashSet<>();
        List<LayoutNode> roots = new ArrayList<>(base.getFirst());
        roots.sort(cmp);
        for (LayoutNode root : roots) {
            dfsCollect(root, downNb, layerIdxById, nodeById, cmp, visited, out);
        }
        for (List<LayoutNode> l : base) {
            List<LayoutNode> rem = new ArrayList<>(l);
            rem.sort(cmp);
            for (LayoutNode ln : rem) {
                if (!visited.contains(ln.id)) {
                    dfsCollect(ln, downNb, layerIdxById, nodeById, cmp, visited, out);
                }
            }
        }
        return out;
    }

    private static void dfsCollect(
            LayoutNode u,
            Map<String, List<String>> downNb,
            Map<String, Integer> layerIdxById,
            Map<String, LayoutNode> nodeById,
            Comparator<LayoutNode> cmp,
            Set<String> visited,
            List<List<LayoutNode>> out) {
        if (!visited.add(u.id)) {
            return;
        }
        out.get(layerIdxById.get(u.id)).add(u);
        List<LayoutNode> children = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String vid : downNb.getOrDefault(u.id, List.of())) {
            if (seen.add(vid)) {
                children.add(nodeById.get(vid));
            }
        }
        children.sort(cmp);
        for (LayoutNode v : children) {
            dfsCollect(v, downNb, layerIdxById, nodeById, cmp, visited, out);
        }
    }

    private static void addSeedIfNew(
            List<List<List<LayoutNode>>> seeds,
            Set<String> seenKeys,
            List<List<LayoutNode>> seed) {
        StringBuilder sb = new StringBuilder();
        for (List<LayoutNode> l : seed) {
            for (LayoutNode n : l) {
                sb.append(n.id).append(',');
            }
            sb.append('|');
        }
        if (seenKeys.add(sb.toString())) {
            seeds.add(seed);
        }
    }

    private static List<List<LayoutNode>> copyLayers(List<List<LayoutNode>> src) {
        List<List<LayoutNode>> dst = new ArrayList<>(src.size());
        for (List<LayoutNode> l : src) {
            dst.add(new ArrayList<>(l));
        }
        return dst;
    }

    private static void sortLayerByBarycenter(
            List<LayoutNode> layer,
            List<LayoutNode> refLayer,
            Map<String, List<String>> neighbors) {
        if (layer.size() <= 1) {
            return;
        }
        Map<String, Integer> refIndex = new HashMap<>();
        for (int i = 0; i < refLayer.size(); i++) {
            refIndex.put(refLayer.get(i).id, i);
        }
        Map<String, Double> score = new HashMap<>();
        Map<String, Integer> curIdx = new HashMap<>();
        for (int i = 0; i < layer.size(); i++) {
            LayoutNode n = layer.get(i);
            curIdx.put(n.id, i);
            double sum = 0.0;
            int cnt = 0;
            for (String nb : neighbors.getOrDefault(n.id, List.of())) {
                Integer idx = refIndex.get(nb);
                if (idx != null) {
                    sum += idx;
                    cnt++;
                }
            }
            score.put(n.id, cnt > 0 ? (sum / cnt) : (double) i);
        }
        layer.sort(Comparator.<LayoutNode>comparingDouble(n -> score.get(n.id))
                .thenComparingInt(n -> curIdx.get(n.id))
                .thenComparing(LayoutNode::id));
    }

    private static void transposeLayer(List<List<LayoutNode>> layers, int layerIdx, List<List<AdjEdge>> edgesByGap) {
        List<LayoutNode> layer = layers.get(layerIdx);
        if (layer.size() <= 1) {
            return;
        }
        boolean improved = true;
        int guard = 0;
        while (improved && guard < layer.size() * 4) {
            improved = false;
            guard++;
            for (int j = 0; j < layer.size() - 1; j++) {
                long[] before = localScore(layers, layerIdx, edgesByGap);
                Collections.swap(layer, j, j + 1);
                long[] after = localScore(layers, layerIdx, edgesByGap);
                if (isBetterScore(after, before)) {
                    improved = true;
                } else {
                    Collections.swap(layer, j, j + 1);
                }
            }
        }
    }

    private static void siftLayer(List<List<LayoutNode>> layers, int layerIdx, List<List<AdjEdge>> edgesByGap) {
        List<LayoutNode> layer = layers.get(layerIdx);
        if (layer.size() <= 1) {
            return;
        }
        List<LayoutNode> snapshot = new ArrayList<>(layer);
        for (LayoutNode node : snapshot) {
            int curPos = layer.indexOf(node);
            long[] bestScore = localScore(layers, layerIdx, edgesByGap);
            int bestPos = curPos;
            layer.remove(curPos);
            layer.addFirst(node);
            long[] firstScore = localScore(layers, layerIdx, edgesByGap);
            if (isBetterScore(firstScore, bestScore)) {
                bestScore = firstScore;
                bestPos = 0;
            }
            for (int candidate = 1; candidate < layer.size(); candidate++) {
                Collections.swap(layer, candidate - 1, candidate);
                long[] sc = localScore(layers, layerIdx, edgesByGap);
                if (isBetterScore(sc, bestScore)) {
                    bestScore = sc;
                    bestPos = candidate;
                }
            }
            layer.removeLast();
            layer.add(bestPos, node);
        }
    }

    private static long[] scoreLayout(List<List<LayoutNode>> layers, List<List<AdjEdge>> edgesByGap) {
        long crossings = 0;
        long span = 0;
        for (int g = 0; g < edgesByGap.size(); g++) {
            long[] gs = scoreGap(layers.get(g), layers.get(g + 1), edgesByGap.get(g));
            crossings += gs[0];
            span += gs[1];
        }
        return new long[]{crossings, span};
    }

    private static long[] localScore(List<List<LayoutNode>> layers, int layerIdx, List<List<AdjEdge>> edgesByGap) {
        long crossings = 0;
        long span = 0;
        if (layerIdx > 0) {
            long[] gs = scoreGap(layers.get(layerIdx - 1), layers.get(layerIdx), edgesByGap.get(layerIdx - 1));
            crossings += gs[0];
            span += gs[1];
        }
        if (layerIdx < layers.size() - 1) {
            long[] gs = scoreGap(layers.get(layerIdx), layers.get(layerIdx + 1), edgesByGap.get(layerIdx));
            crossings += gs[0];
            span += gs[1];
        }
        return new long[]{crossings, span};
    }

    private static long[] scoreGap(List<LayoutNode> top, List<LayoutNode> bot, List<AdjEdge> edges) {
        int m = edges.size();
        if (m == 0) {
            return new long[]{0, 0};
        }
        Map<String, Integer> topIdx = new HashMap<>(top.size() * 2);
        for (int i = 0; i < top.size(); i++) topIdx.put(top.get(i).id, i);
        Map<String, Integer> botIdx = new HashMap<>(bot.size() * 2);
        for (int i = 0; i < bot.size(); i++) botIdx.put(bot.get(i).id, i);

        int[] uPos = new int[m];
        int[] vPos = new int[m];
        long span = 0;
        for (int i = 0; i < m; i++) {
            AdjEdge e = edges.get(i);
            uPos[i] = topIdx.get(e.u);
            vPos[i] = botIdx.get(e.v);
            span += Math.abs(uPos[i] - vPos[i]);
        }
        long crossings = 0;
        for (int i = 0; i < m; i++) {
            for (int j = i + 1; j < m; j++) {
                int du = uPos[i] - uPos[j];
                int dv = vPos[i] - vPos[j];
                if ((du < 0 && dv > 0) || (du > 0 && dv < 0)) {
                    crossings++;
                }
            }
        }
        return new long[]{crossings, span};
    }

    private static boolean isBetterScore(long[] a, long[] b) {
        return a[0] < b[0] || (a[0] == b[0] && a[1] < b[1]);
    }

    private static void alignLayerX(
            List<LayoutNode> layer,
            Map<String, List<String>> refNeighbors,
            Map<String, Double> nodeX,
            Map<String, double[]> sizeByName,
            double hGap,
            Map<String, Integer> selfLoopCount) {
        int m = layer.size();
        if (m == 0) {
            return;
        }
        double[] widths = new double[m];
        double[] targetX = new double[m];
        for (int i = 0; i < m; i++) {
            LayoutNode ln = layer.get(i);
            widths[i] = nodeWidth(ln, sizeByName);
            double curX = nodeX.get(ln.id);
            List<String> nbs = refNeighbors.getOrDefault(ln.id, List.of());
            if (nbs.isEmpty()) {
                targetX[i] = curX;
            } else {
                double sum = 0.0;
                for (String nbId : nbs) {
                    double nbW = nbId.startsWith("\u0000d_") ? DUMMY_W : sizeByName.get(nbId)[0];
                    sum += nodeX.get(nbId) + nbW / 2.0;
                }
                double avgCx = sum / nbs.size();
                double desiredLeft = avgCx - widths[i] / 2.0;
                double weight = ln.dummy ? 1.0 : 0.85;
                targetX[i] = curX + (desiredLeft - curX) * weight;
            }
        }

        // Forward pass: enforce min separation left-to-right
        double[] fwd = new double[m];
        fwd[0] = targetX[0];
        for (int i = 1; i < m; i++) {
            double gap = nodePairGap(layer.get(i - 1), layer.get(i), hGap, selfLoopCount);
            fwd[i] = Math.max(targetX[i], fwd[i - 1] + widths[i - 1] + gap);
        }
        // Backward pass: enforce min separation right-to-left
        double[] bwd = new double[m];
        bwd[m - 1] = targetX[m - 1];
        for (int i = m - 2; i >= 0; i--) {
            double gap = nodePairGap(layer.get(i), layer.get(i + 1), hGap, selfLoopCount);
            bwd[i] = Math.min(targetX[i], bwd[i + 1] - widths[i] - gap);
        }
        // Average forward & backward passes while strictly re-checking spacing
        double[] out = new double[m];
        out[0] = (fwd[0] + bwd[0]) / 2.0;
        for (int i = 1; i < m; i++) {
            double gap = nodePairGap(layer.get(i - 1), layer.get(i), hGap, selfLoopCount);
            out[i] = Math.max((fwd[i] + bwd[i]) / 2.0, out[i - 1] + widths[i - 1] + gap);
        }
        for (int i = 0; i < m; i++) {
            nodeX.put(layer.get(i).id, out[i]);
        }
    }

    private static double nodeWidth(LayoutNode ln, Map<String, double[]> sizeByName) {
        return ln.dummy ? DUMMY_W : sizeByName.get(ln.entityName)[0];
    }

    private static double nodeCenterX(LayoutNode ln, Map<String, Double> nodeX, Map<String, double[]> sizeByName) {
        return nodeX.get(ln.id) + nodeWidth(ln, sizeByName) / 2.0;
    }

    private static double nodePairGap(
            LayoutNode left,
            LayoutNode right,
            double hGap,
            Map<String, Integer> selfLoopCount) {
        double baseGap = (left.dummy || right.dummy) ? (hGap * DUMMY_GAP_FACTOR) : hGap;
        if (!left.dummy) {
            int loops = selfLoopCount.getOrDefault(left.entityName, 0);
            if (loops > 0) {
                double selfReserve = SELF_LOOP_BASE + (loops - 1) * SELF_LOOP_STEP + 44.0;
                baseGap = Math.max(baseGap, selfReserve);
            }
        }
        return baseGap;
    }

    private static double[] distributePorts(double minX, double maxX, int count) {
        double[] ports = new double[count];
        if (count == 1) {
            ports[0] = (minX + maxX) / 2.0;
            return ports;
        }
        double usable = Math.max(0.0, maxX - minX);
        double step = Math.min(26.0, usable / (count - 1));
        double totalSpan = step * (count - 1);
        double start = (minX + maxX - totalSpan) / 2.0;
        for (int i = 0; i < count; i++) {
            ports[i] = start + i * step;
        }
        return ports;
    }

    private static List<ErdModel.Point> simplifyOrthogonalPolyline(List<ErdModel.Point> raw) {
        if (raw.size() <= 2) {
            return raw;
        }
        List<ErdModel.Point> dedup = new ArrayList<>();
        for (ErdModel.Point p : raw) {
            if (dedup.isEmpty()) {
                dedup.add(p);
            } else {
                ErdModel.Point last = dedup.getLast();
                if (Math.abs(last.x() - p.x()) > 0.2 || Math.abs(last.y() - p.y()) > 0.2) {
                    dedup.add(p);
                }
            }
        }
        if (dedup.size() <= 2) {
            return dedup;
        }
        List<ErdModel.Point> out = new ArrayList<>();
        out.add(dedup.getFirst());
        for (int i = 1; i < dedup.size() - 1; i++) {
            ErdModel.Point prev = out.getLast();
            ErdModel.Point cur = dedup.get(i);
            ErdModel.Point next = dedup.get(i + 1);
            boolean sameX = Math.abs(prev.x() - cur.x()) < 0.5 && Math.abs(cur.x() - next.x()) < 0.5;
            boolean sameY = Math.abs(prev.y() - cur.y()) < 0.5 && Math.abs(cur.y() - next.y()) < 0.5;
            if (!sameX && !sameY) {
                out.add(cur);
            }
        }
        out.add(dedup.getLast());
        return out;
    }

    private static double[] pickEdgeLabelPoint(List<ErdModel.Point> pts) {
        if (pts.isEmpty()) {
            return new double[]{0.0, 0.0};
        }
        if (pts.size() == 1) {
            return new double[]{pts.getFirst().x(), pts.getFirst().y()};
        }
        double bestLen = -1.0;
        double bestX = pts.getFirst().x();
        double bestY = pts.getFirst().y();
        for (int i = 0; i < pts.size() - 1; i++) {
            ErdModel.Point a = pts.get(i);
            ErdModel.Point b = pts.get(i + 1);
            double len = Math.hypot(b.x() - a.x(), b.y() - a.y());
            // Prefer middle segments slightly when ties occur
            boolean isMiddle = (i > 0 && i < pts.size() - 2);
            double score = len + (isMiddle ? 10.0 : 0.0);
            if (score > bestLen) {
                bestLen = score;
                bestX = (a.x() + b.x()) / 2.0;
                bestY = (a.y() + b.y()) / 2.0;
            }
        }
        return new double[]{bestX, bestY};
    }

    private static List<ErdModel.EdgeRoute> routeSameLayerFallback(
            List<ResolvedRel> sameLayerRels,
            Map<String, ErdModel.EntityBox> boxMap,
            List<ErdModel.EntityBox> allBoxes,
            ErdMode mode) {
        List<ErdModel.EdgeRoute> routes = new ArrayList<>();
        Map<String, List<ResolvedRel>> pairGroups = new LinkedHashMap<>();
        for (ResolvedRel rr : sameLayerRels) {
            String key = rr.fromName.compareToIgnoreCase(rr.toName) <= 0
                    ? (rr.fromName + "||" + rr.toName)
                    : (rr.toName + "||" + rr.fromName);
            pairGroups.computeIfAbsent(key, _ -> new ArrayList<>()).add(rr);
        }
        for (List<ResolvedRel> group : pairGroups.values()) {
            group.sort(Comparator.comparing(rr -> rr.rel.id()));
            for (int slot = 0; slot < group.size(); slot++) {
                ResolvedRel rr = group.get(slot);
                ErdModel.EntityBox fromBox = boxMap.get(rr.fromName);
                ErdModel.EntityBox toBox = boxMap.get(rr.toName);
                routes.add(routeBetweenCustomBoxes(rr.rel, fromBox, toBox, slot, group.size(), allBoxes,
                        formatEdgeLabel(rr.rel, mode)));
            }
        }
        return routes;
    }

    private static void dfsBreakCycles(
            String u,
            Map<String, List<String>> adj,
            Map<String, Integer> color,
            List<String[]> dagEdges) {
        color.put(u, 1);
        for (String v : adj.get(u)) {
            int c = color.getOrDefault(v, 0);
            if (c == 1) {
                continue;
            }
            dagEdges.add(new String[]{u, v});
            if (c == 0) {
                dfsBreakCycles(v, adj, color, dagEdges);
            }
        }
        color.put(u, 2);
    }

    private static void normalizeMinPosition(Map<String, ErdModel.Point> positions) {
        if (positions.isEmpty()) {
            return;
        }
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        for (ErdModel.Point p : positions.values()) {
            minX = Math.min(minX, p.x());
            minY = Math.min(minY, p.y());
        }
        double dx = PAD - minX;
        double dy = PAD - minY;
        if (Math.abs(dx) < 0.01 && Math.abs(dy) < 0.01) {
            return;
        }
        for (Map.Entry<String, ErdModel.Point> e : positions.entrySet()) {
            e.setValue(new ErdModel.Point(e.getValue().x() + dx, e.getValue().y() + dy));
        }
    }

    // ==================== Custom-position routing (ordered ports + VCG separation) ====================

    private static final class CustomEdgeSlot {
        final ErdModel.ErdRelationship rel;
        final ErdModel.EntityBox fromBox;
        final ErdModel.EntityBox toBox;
        final boolean fromIsBelow;
        final String label;
        final int slot;
        final int total;
        double fx;
        double fy;
        double tx;
        double ty;
        double midY;
        double topX;
        double botX;

        CustomEdgeSlot(
                ErdModel.ErdRelationship rel,
                ErdModel.EntityBox fromBox,
                ErdModel.EntityBox toBox,
                boolean fromIsBelow,
                String label,
                int slot,
                int total) {
            this.rel = rel;
            this.fromBox = fromBox;
            this.toBox = toBox;
            this.fromIsBelow = fromIsBelow;
            this.label = label;
            this.slot = slot;
            this.total = total;
        }
    }

    private static List<ErdModel.EdgeRoute> routeCustomEdges(
            List<ErdModel.ErdRelationship> rels,
            Map<String, ErdModel.EntityBox> boxMap,
            Map<String, String> canonNameByLower,
            ErdMode mode) {
        List<ErdModel.EntityBox> allBoxes = new ArrayList<>(boxMap.values());
        Map<String, List<ErdModel.ErdRelationship>> pairGroups = new LinkedHashMap<>();
        for (ErdModel.ErdRelationship r : rels) {
            String a = canonNameByLower.get(r.fromTable().toLowerCase(Locale.ROOT));
            String b = canonNameByLower.get(r.toTable().toLowerCase(Locale.ROOT));
            if (a == null || b == null) {
                continue;
            }
            String key = a.compareToIgnoreCase(b) <= 0 ? (a + "||" + b) : (b + "||" + a);
            pairGroups.computeIfAbsent(key, _ -> new ArrayList<>()).add(r);
        }

        List<ErdModel.EdgeRoute> rawRoutes = new ArrayList<>(rels.size());
        List<CustomEdgeSlot> directVerticals = new ArrayList<>();
        Map<String, List<CustomEdgeSlot>> portsBySide = new HashMap<>();

        for (List<ErdModel.ErdRelationship> group : pairGroups.values()) {
            group.sort(Comparator.comparing(ErdModel.ErdRelationship::id));
            int total = group.size();
            for (int slot = 0; slot < total; slot++) {
                ErdModel.ErdRelationship r = group.get(slot);
                String fromName = canonNameByLower.get(r.fromTable().toLowerCase(Locale.ROOT));
                String toName = canonNameByLower.get(r.toTable().toLowerCase(Locale.ROOT));
                ErdModel.EntityBox fromBox = boxMap.get(fromName);
                ErdModel.EntityBox toBox = boxMap.get(toName);
                String label = formatEdgeLabel(r, mode);

                if (fromBox.entityName().equals(toBox.entityName())) {
                    rawRoutes.add(routeSelfEdge(r, fromBox, slot, label));
                    continue;
                }
                boolean verticalGap = (fromBox.y() >= toBox.y() + toBox.height() - 4.0)
                        || (toBox.y() >= fromBox.y() + fromBox.height() - 4.0);
                if (verticalGap) {
                    double fromCy = fromBox.y() + fromBox.height() / 2.0;
                    double toCy = toBox.y() + toBox.height() / 2.0;
                    boolean fromIsBelow = fromCy >= toCy;
                    CustomEdgeSlot cs = new CustomEdgeSlot(r, fromBox, toBox, fromIsBelow, label, slot, total);
                    cs.fy = fromIsBelow ? fromBox.y() : (fromBox.y() + fromBox.height());
                    cs.ty = fromIsBelow ? (toBox.y() + toBox.height()) : toBox.y();
                    cs.fx = fromBox.x() + fromBox.width() / 2.0;
                    cs.tx = toBox.x() + toBox.width() / 2.0;
                    cs.topX = fromIsBelow ? cs.tx : cs.fx;
                    cs.botX = fromIsBelow ? cs.fx : cs.tx;
                    directVerticals.add(cs);
                    portsBySide.computeIfAbsent(fromBox.entityName() + (fromIsBelow ? ":top" : ":bottom"),
                            _ -> new ArrayList<>()).add(cs);
                    portsBySide.computeIfAbsent(toBox.entityName() + (fromIsBelow ? ":bottom" : ":top"),
                            _ -> new ArrayList<>()).add(cs);
                } else {
                    rawRoutes.add(routeBetweenCustomBoxes(r, fromBox, toBox, slot, total, allBoxes, label));
                }
            }
        }

        // Distribute ordered ports for vertical-gap custom edges
        for (Map.Entry<String, List<CustomEdgeSlot>> entry : portsBySide.entrySet()) {
            String[] parts = entry.getKey().split(":", 2);
            ErdModel.EntityBox box = boxMap.get(parts[0]);
            String side = parts[1];
            List<CustomEdgeSlot> list = entry.getValue();
            list.sort(Comparator.<CustomEdgeSlot>comparingDouble(cs -> {
                ErdModel.EntityBox other = cs.fromBox.entityName().equals(box.entityName()) ? cs.toBox : cs.fromBox;
                return other.x() + other.width() / 2.0;
            }).thenComparing(cs -> cs.rel.id()));
            double[] ports = distributePorts(box.x() + PORT_INSET_X, box.x() + box.width() - PORT_INSET_X, list.size());
            for (int i = 0; i < list.size(); i++) {
                CustomEdgeSlot cs = list.get(i);
                if (cs.fromBox.entityName().equals(box.entityName())
                        && ((cs.fromIsBelow && "top".equals(side)) || (!cs.fromIsBelow && "bottom".equals(side)))) {
                    cs.fx = ports[i];
                } else {
                    cs.tx = ports[i];
                }
            }
        }

        // Group overlapping vertical gaps and separate horizontal segments via VCG ordering
        List<CustomEdgeSlot> nonObstructed = new ArrayList<>();
        for (CustomEdgeSlot cs : directVerticals) {
            cs.topX = cs.fromIsBelow ? cs.tx : cs.fx;
            cs.botX = cs.fromIsBelow ? cs.fx : cs.tx;
            double minY = Math.min(cs.fy, cs.ty);
            double maxY = Math.max(cs.fy, cs.ty);
            double midY = clamp((cs.fy + cs.ty) / 2.0, minY + 18.0, maxY - 18.0);
            cs.midY = midY;
            List<ErdModel.EntityBox> obstacles = collectObstacles(cs.fromBox, cs.toBox, allBoxes);
            List<ErdModel.Point> direct = List.of(
                    new ErdModel.Point(cs.fx, cs.fy),
                    new ErdModel.Point(cs.fx, midY),
                    new ErdModel.Point(cs.tx, midY),
                    new ErdModel.Point(cs.tx, cs.ty));
            if (polylineIsClear(direct, obstacles)) {
                nonObstructed.add(cs);
            } else {
                rawRoutes.add(routeObstructedVertical(cs, obstacles, allBoxes));
            }
        }

        // Cluster non-obstructed custom verticals whose [minY+18, maxY-18] bands overlap
        nonObstructed.sort(Comparator.comparingDouble(cs -> Math.min(cs.fy, cs.ty)));
        List<List<CustomEdgeSlot>> clusters = new ArrayList<>();
        for (CustomEdgeSlot cs : nonObstructed) {
            double csMin = Math.min(cs.fy, cs.ty) + 18.0;
            double csMax = Math.max(cs.fy, cs.ty) - 18.0;
            List<CustomEdgeSlot> target = null;
            for (List<CustomEdgeSlot> cluster : clusters) {
                double cMin = Double.POSITIVE_INFINITY;
                double cMax = Double.NEGATIVE_INFINITY;
                for (CustomEdgeSlot other : cluster) {
                    cMin = Math.min(cMin, Math.min(other.fy, other.ty) + 18.0);
                    cMax = Math.max(cMax, Math.max(other.fy, other.ty) - 18.0);
                }
                if (csMin <= cMax && csMax >= cMin) {
                    target = cluster;
                    break;
                }
            }
            if (target == null) {
                target = new ArrayList<>();
                clusters.add(target);
            }
            target.add(cs);
        }

        for (List<CustomEdgeSlot> cluster : clusters) {
            List<GapHop> fakeHops = new ArrayList<>(cluster.size());
            List<CustomEdgeSlot> jogSlots = new ArrayList<>();
            for (CustomEdgeSlot cs : cluster) {
                if (Math.abs(cs.topX - cs.botX) >= 1.5) {
                    GapHop h = new GapHop(cs.rel.id(), 0, null, null);
                    h.topX = cs.topX;
                    h.botX = cs.botX;
                    fakeHops.add(h);
                    jogSlots.add(cs);
                }
            }
            int numTracks = assignVcgTracks(fakeHops);
            if (numTracks > 1) {
                double bandMin = Double.NEGATIVE_INFINITY;
                double bandMax = Double.POSITIVE_INFINITY;
                for (CustomEdgeSlot cs : jogSlots) {
                    bandMin = Math.max(bandMin, Math.min(cs.fy, cs.ty) + 16.0);
                    bandMax = Math.min(bandMax, Math.max(cs.fy, cs.ty) - 16.0);
                }
                if (bandMax > bandMin) {
                    double step = Math.min(TRACK_STEP, (bandMax - bandMin) / Math.max(1, numTracks - 1));
                    double startY = (bandMin + bandMax - step * (numTracks - 1)) / 2.0;
                    for (int i = 0; i < jogSlots.size(); i++) {
                        CustomEdgeSlot cs = jogSlots.get(i);
                        cs.midY = clamp(startY + fakeHops.get(i).track * step,
                                Math.min(cs.fy, cs.ty) + 14.0,
                                Math.max(cs.fy, cs.ty) - 14.0);
                    }
                }
            }
            for (CustomEdgeSlot cs : cluster) {
                List<ErdModel.EntityBox> obstacles = collectObstacles(cs.fromBox, cs.toBox, allBoxes);
                List<ErdModel.Point> pts = simplifyOrthogonalPolyline(List.of(
                        new ErdModel.Point(round1(cs.fx), round1(cs.fy)),
                        new ErdModel.Point(round1(cs.fx), round1(cs.midY)),
                        new ErdModel.Point(round1(cs.tx), round1(cs.midY)),
                        new ErdModel.Point(round1(cs.tx), round1(cs.ty))));
                if (polylineIsClear(pts, obstacles)) {
                    double[] lp = pickEdgeLabelPoint(pts);
                    rawRoutes.add(new ErdModel.EdgeRoute(
                            cs.rel.id(),
                            pts,
                            cs.fromIsBelow ? "top" : "bottom",
                            cs.fromIsBelow ? "bottom" : "top",
                            cs.fromIsBelow ? -90.0 : 90.0,
                            cs.fromIsBelow ? 90.0 : -90.0,
                            lp[0], lp[1], cs.label));
                } else {
                    rawRoutes.add(routeObstructedVertical(cs, obstacles, allBoxes));
                }
            }
        }

        // Preserve deterministic order & nudge labels
        rawRoutes.sort(Comparator.comparing(ErdModel.EdgeRoute::relationshipId));
        List<ErdModel.EdgeRoute> finalRoutes = new ArrayList<>(rawRoutes.size());
        List<double[]> placedLabels = new ArrayList<>();
        for (ErdModel.EdgeRoute r : rawRoutes) {
            double[] nudged = nudgeLabel(r.labelX(), r.labelY(), r.label(), placedLabels, allBoxes);
            placedLabels.add(nudged);
            finalRoutes.add(new ErdModel.EdgeRoute(
                    r.relationshipId(),
                    r.points(),
                    r.fromSide(),
                    r.toSide(),
                    r.fromAngleDeg(),
                    r.toAngleDeg(),
                    round1(nudged[0]),
                    round1(nudged[1]),
                    r.label()));
        }
        return finalRoutes;
    }

    private static ErdModel.EdgeRoute routeObstructedVertical(
            CustomEdgeSlot cs,
            List<ErdModel.EntityBox> obstacles,
            List<ErdModel.EntityBox> allBoxes) {
        double yExit = cs.fromIsBelow ? (cs.fy - 22.0 - cs.slot * 8.0) : (cs.fy + 22.0 + cs.slot * 8.0);
        double yEnter = cs.fromIsBelow ? (cs.ty + 22.0 + cs.slot * 8.0) : (cs.ty - 22.0 - cs.slot * 8.0);
        double corridorX = pickBestXCorridor(cs.fx, cs.tx, Math.min(yExit, yEnter), Math.max(yExit, yEnter),
                obstacles, allBoxes, cs.slot);
        List<ErdModel.Point> routed = List.of(
                new ErdModel.Point(round1(cs.fx), round1(cs.fy)),
                new ErdModel.Point(round1(cs.fx), round1(yExit)),
                new ErdModel.Point(round1(corridorX), round1(yExit)),
                new ErdModel.Point(round1(corridorX), round1(yEnter)),
                new ErdModel.Point(round1(cs.tx), round1(yEnter)),
                new ErdModel.Point(round1(cs.tx), round1(cs.ty)));
        return new ErdModel.EdgeRoute(
                cs.rel.id(),
                routed,
                cs.fromIsBelow ? "top" : "bottom",
                cs.fromIsBelow ? "bottom" : "top",
                cs.fromIsBelow ? -90.0 : 90.0,
                cs.fromIsBelow ? 90.0 : -90.0,
                round1(corridorX),
                round1((yExit + yEnter) / 2.0),
                cs.label);
    }

    private static ErdModel.EdgeRoute routeSelfEdge(
            ErdModel.ErdRelationship r,
            ErdModel.EntityBox box,
            int slot,
            String label) {
        double y1 = clamp(box.y() + box.headerHeight() * 0.45 + slot * 16.0, box.y() + 14.0, box.y() + box.height() - 18.0);
        double y2 = clamp(y1 + Math.clamp(box.height() * 0.35, 16.0, 26.0), y1 + 14.0, box.y() + box.height() - 10.0);
        if (Math.abs(y2 - y1) < 12.0) {
            y1 = box.y() + 12.0;
            y2 = box.y() + box.height() - 12.0;
        }
        double loopX = box.x() + box.width() + SELF_LOOP_BASE + slot * SELF_LOOP_STEP;
        double startX = box.x() + box.width();
        List<ErdModel.Point> pts = List.of(
                new ErdModel.Point(round1(startX), round1(y1)),
                new ErdModel.Point(round1(loopX), round1(y1)),
                new ErdModel.Point(round1(loopX), round1(y2)),
                new ErdModel.Point(round1(startX), round1(y2)));
        return new ErdModel.EdgeRoute(
                r.id(), pts, "right", "right", 0.0, 0.0,
                round1(loopX + 10.0 + estimateLabelWidth(label) * 0.35),
                round1((y1 + y2) / 2.0),
                label);
    }

    private static ErdModel.EdgeRoute routeBetweenCustomBoxes(
            ErdModel.ErdRelationship r,
            ErdModel.EntityBox from,
            ErdModel.EntityBox to,
            int slot,
            int total,
            List<ErdModel.EntityBox> allBoxes,
            String label) {
        double spread = (slot - (total - 1) / 2.0) * 20.0;
        double fromCx = from.x() + from.width() / 2.0;
        double toCx = to.x() + to.width() / 2.0;

        boolean fromIsRight = fromCx >= toCx;
        double fx = fromIsRight ? from.x() : (from.x() + from.width());
        double tx = fromIsRight ? (to.x() + to.width()) : to.x();
        double fy = clamp(from.y() + Math.min(from.headerHeight() * 0.65, from.height() * 0.5) + spread,
                from.y() + PORT_INSET_Y, from.y() + from.height() - PORT_INSET_Y);
        double ty = clamp(to.y() + Math.min(to.headerHeight() * 0.65, to.height() * 0.5) + spread,
                to.y() + PORT_INSET_Y, to.y() + to.height() - PORT_INSET_Y);
        String fromSide = fromIsRight ? "left" : "right";
        String toSide = fromIsRight ? "right" : "left";
        double fromAngle = fromIsRight ? 180.0 : 0.0;
        double toAngle = fromIsRight ? 0.0 : 180.0;

        double midX = (fx + tx) / 2.0 + (slot - (total - 1) / 2.0) * 14.0;
        List<ErdModel.Point> direct = List.of(
                new ErdModel.Point(round1(fx), round1(fy)),
                new ErdModel.Point(round1(midX), round1(fy)),
                new ErdModel.Point(round1(midX), round1(ty)),
                new ErdModel.Point(round1(tx), round1(ty)));
        List<ErdModel.EntityBox> obstacles = collectObstacles(from, to, allBoxes);
        if (polylineIsClear(direct, obstacles)) {
            return new ErdModel.EdgeRoute(
                    r.id(), direct, fromSide, toSide, fromAngle, toAngle,
                    round1(midX), round1((fy + ty) / 2.0), label);
        }

        double fxTop = clamp(fromCx + spread, from.x() + PORT_INSET_X, from.x() + from.width() - PORT_INSET_X);
        double txTop = clamp(toCx + spread, to.x() + PORT_INSET_X, to.x() + to.width() - PORT_INSET_X);
        double minBoxY = Math.min(from.y(), to.y());
        for (ErdModel.EntityBox ob : obstacles) {
            double obRight = ob.x() + ob.width();
            if (obRight >= Math.min(fxTop, txTop) && ob.x() <= Math.max(fxTop, txTop)) {
                minBoxY = Math.min(minBoxY, ob.y());
            }
        }
        double laneY = minBoxY - 30.0 - slot * TRACK_STEP;
        List<ErdModel.Point> topRoute = List.of(
                new ErdModel.Point(round1(fxTop), round1(from.y())),
                new ErdModel.Point(round1(fxTop), round1(laneY)),
                new ErdModel.Point(round1(txTop), round1(laneY)),
                new ErdModel.Point(round1(txTop), round1(to.y())));
        return new ErdModel.EdgeRoute(
                r.id(), topRoute, "top", "top", -90.0, -90.0,
                round1((fxTop + txTop) / 2.0), round1(laneY), label);
    }

    private static double pickBestXCorridor(
            double fx,
            double tx,
            double yMin,
            double yMax,
            List<ErdModel.EntityBox> obstacles,
            List<ErdModel.EntityBox> allBoxes,
            int slot) {
        Set<Double> candidates = new LinkedHashSet<>();
        double globalMinX = Double.POSITIVE_INFINITY;
        double globalMaxX = Double.NEGATIVE_INFINITY;
        for (ErdModel.EntityBox b : allBoxes) {
            globalMinX = Math.min(globalMinX, b.x());
            globalMaxX = Math.max(globalMaxX, b.x() + b.width());
        }
        candidates.add(globalMinX - 30.0 - slot * 14.0);
        candidates.add(globalMaxX + 30.0 + slot * 14.0);
        for (ErdModel.EntityBox ob : obstacles) {
            candidates.add(ob.x() - 24.0 - slot * 10.0);
            candidates.add(ob.x() + ob.width() + 24.0 + slot * 10.0);
        }

        double bestX = globalMaxX + 30.0 + slot * 14.0;
        double bestCost = Double.POSITIVE_INFINITY;
        for (double cx : candidates) {
            if (verticalSegHitsAny(cx, yMin, yMax, obstacles)) {
                continue;
            }
            double cost = Math.abs(cx - fx) + Math.abs(cx - tx);
            if (cost < bestCost) {
                bestCost = cost;
                bestX = cx;
            }
        }
        return bestX;
    }

    private static List<ErdModel.EntityBox> collectObstacles(
            ErdModel.EntityBox from,
            ErdModel.EntityBox to,
            List<ErdModel.EntityBox> allBoxes) {
        List<ErdModel.EntityBox> out = new ArrayList<>();
        for (ErdModel.EntityBox b : allBoxes) {
            if (!b.entityName().equals(from.entityName()) && !b.entityName().equals(to.entityName())) {
                out.add(b);
            }
        }
        return out;
    }

    private static boolean polylineIsClear(List<ErdModel.Point> pts, List<ErdModel.EntityBox> obstacles) {
        for (int i = 0; i < pts.size() - 1; i++) {
            ErdModel.Point a = pts.get(i);
            ErdModel.Point b = pts.get(i + 1);
            if (Math.abs(a.x() - b.x()) < 0.5) {
                if (verticalSegHitsAny(a.x(), Math.min(a.y(), b.y()), Math.max(a.y(), b.y()), obstacles)) {
                    return false;
                }
            } else if (Math.abs(a.y() - b.y()) < 0.5) {
                if (horizontalSegHitsAny(a.y(), Math.min(a.x(), b.x()), Math.max(a.x(), b.x()), obstacles)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean verticalSegHitsAny(double x, double yMin, double yMax, List<ErdModel.EntityBox> obstacles) {
        for (ErdModel.EntityBox ob : obstacles) {
            if (x > ob.x() - OBS_MARGIN && x < ob.x() + ob.width() + OBS_MARGIN
                    && yMax > ob.y() - OBS_MARGIN && yMin < ob.y() + ob.height() + OBS_MARGIN) {
                return true;
            }
        }
        return false;
    }

    private static boolean horizontalSegHitsAny(double y, double xMin, double xMax, List<ErdModel.EntityBox> obstacles) {
        for (ErdModel.EntityBox ob : obstacles) {
            if (y > ob.y() - OBS_MARGIN && y < ob.y() + ob.height() + OBS_MARGIN
                    && xMax > ob.x() - OBS_MARGIN && xMin < ob.x() + ob.width() + OBS_MARGIN) {
                return true;
            }
        }
        return false;
    }

    private static double[] nudgeLabel(
            double x,
            double y,
            String label,
            List<double[]> placed,
            List<ErdModel.EntityBox> boxes) {
        double w = estimateLabelWidth(label);
        double h = 18.0;
        double curY = y;
        for (int attempt = 0; attempt < 8; attempt++) {
            int step = (attempt + 1) / 2;
            double candidateY = attempt == 0 ? y : (y + ((attempt % 2 == 1 ? -1.0 : 1.0) * step * 18.0));
            if (!overlapsLabelOrBox(x, candidateY, w, h, placed, boxes)) {
                return new double[]{x, candidateY, w, h};
            }
            curY = candidateY;
        }
        return new double[]{x, curY, w, h};
    }

    private static boolean overlapsLabelOrBox(
            double cx,
            double cy,
            double w,
            double h,
            List<double[]> placed,
            List<ErdModel.EntityBox> boxes) {
        double left = cx - w / 2.0 - 2.0;
        double right = cx + w / 2.0 + 2.0;
        double top = cy - h / 2.0 - 1.0;
        double bottom = cy + h / 2.0 + 1.0;
        for (double[] p : placed) {
            double pl = p[0] - p[2] / 2.0;
            double pr = p[0] + p[2] / 2.0;
            double pt = p[1] - p[3] / 2.0;
            double pb = p[1] + p[3] / 2.0;
            if (right > pl && left < pr && bottom > pt && top < pb) {
                return true;
            }
        }
        for (ErdModel.EntityBox b : boxes) {
            if (right > b.x() && left < b.x() + b.width() && bottom > b.y() && top < b.y() + b.height()) {
                return true;
            }
        }
        return false;
    }

    private static String formatEdgeLabel(ErdModel.ErdRelationship r, ErdMode mode) {
        if (mode == ErdMode.OVERVIEW) {
            return r.cardinalityLabel();
        }
        String fromPart = r.fromColumns().size() == 1
                ? r.fromColumns().getFirst()
                : "(" + String.join(", ", r.fromColumns()) + ")";
        String toPart = r.toColumns().size() == 1
                ? r.toColumns().getFirst()
                : "(" + String.join(", ", r.toColumns()) + ")";
        return fromPart + " → " + toPart;
    }

    static double estimateLabelWidth(String label) {
        if (label == null || label.isEmpty()) {
            return 28.0;
        }
        return Math.max(36.0, label.length() * 6.3 + 16.0);
    }

    private static double clamp(double v, double min, double max) {
        if (min >= max) {
            return min;
        }
        return Math.clamp(v, min, max);
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
