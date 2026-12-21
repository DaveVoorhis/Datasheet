package org.reldb.datasheet.erd;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.util.HtmlXmlEscaper;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates strict XML vector SVG diagrams for an {@link ErdModel} and {@link ErdModel.ErdLayout},
 * matching the interactive frontend viewer and Java2D PNG renderer identically.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErdSvgRenderer {

    public static String renderSvg(
            ErdModel model,
            ErdModel.ErdLayout layout,
            ErdMode mode,
            boolean darkTheme) {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        ErdModel.ErdLayout effLayout = layout == null ? model.layoutFor(effMode) : layout;
        ErdVisualTheme t = ErdVisualTheme.of(darkTheme);
        double w = Math.max(480.0, effLayout.width());
        double h = Math.max(240.0, effLayout.height());

        StringBuilder sb = new StringBuilder(16_384);
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ")
                .append(fmt(w)).append(' ').append(fmt(h))
                .append("\" width=\"").append(fmt(w)).append("\" height=\"").append(fmt(h))
                .append("\" role=\"img\" aria-label=\"Entity-Relationship Diagram for ")
                .append(esc(model.datasourceId())).append("\">\n");

        sb.append("<defs>\n");
        sb.append("  <pattern id=\"erd-dots\" width=\"24\" height=\"24\" patternUnits=\"userSpaceOnUse\">")
                .append("<circle cx=\"2\" cy=\"2\" r=\"1\" fill=\"").append(t.gridDotHex).append("\" opacity=\"0.55\"/></pattern>\n");
        int clipIdx = 0;
        Map<String, String> clipIds = new HashMap<>();
        for (ErdModel.EntityBox box : effLayout.boxes()) {
            String cid = "erd-clip-" + (++clipIdx);
            clipIds.put(box.entityName(), cid);
            sb.append("  <clipPath id=\"").append(cid).append("\">")
                    .append("<rect x=\"").append(fmt(box.x())).append("\" y=\"").append(fmt(box.y()))
                    .append("\" width=\"").append(fmt(box.width())).append("\" height=\"").append(fmt(box.height()))
                    .append("\" rx=\"8\" ry=\"8\"/></clipPath>\n");
        }
        sb.append("</defs>\n");

        sb.append("<rect x=\"0\" y=\"0\" width=\"").append(fmt(w)).append("\" height=\"").append(fmt(h))
                .append("\" fill=\"").append(t.canvasBgHex).append("\"/>\n");
        sb.append("<rect x=\"0\" y=\"0\" width=\"").append(fmt(w)).append("\" height=\"").append(fmt(h))
                .append("\" fill=\"url(#erd-dots)\"/>\n");

        if (model.entities().isEmpty()) {
            sb.append("<text x=\"").append(fmt(w / 2.0)).append("\" y=\"").append(fmt(h / 2.0 - 8.0))
                    .append("\" text-anchor=\"middle\" font-family=\"-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif\" ")
                    .append("font-size=\"15\" font-weight=\"600\" fill=\"").append(t.textSecondaryHex).append("\">")
                    .append("No tables or views found in ").append(esc(model.datasourceId()))
                    .append("</text>\n");
            sb.append("<text x=\"").append(fmt(w / 2.0)).append("\" y=\"").append(fmt(h / 2.0 + 16.0))
                    .append("\" text-anchor=\"middle\" font-family=\"-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif\" ")
                    .append("font-size=\"12\" fill=\"").append(t.textMutedHex).append("\">")
                    .append("Create a table to generate an entity-relationship diagram.</text>\n");
            sb.append("</svg>\n");
            return sb.toString();
        }

        Map<String, ErdModel.ErdEntity> entityMap = new LinkedHashMap<>();
        for (ErdModel.ErdEntity e : model.entities()) {
            entityMap.put(e.name(), e);
        }
        Map<String, ErdModel.ErdRelationship> relMap = new LinkedHashMap<>();
        for (ErdModel.ErdRelationship r : model.relationships()) {
            relMap.put(r.id(), r);
        }

        // 1. Relationship polylines and Crow's Foot end markers
        sb.append("<g class=\"erd-edges\" fill=\"none\">\n");
        for (ErdModel.EdgeRoute edge : effLayout.edges()) {
            ErdModel.ErdRelationship rel = relMap.get(edge.relationshipId());
            if (rel == null || edge.points().size() < 2) {
                continue;
            }
            sb.append("  <g data-erd-rel=\"").append(esc(rel.id()))
                    .append("\" data-from=\"").append(esc(rel.fromTable()))
                    .append("\" data-to=\"").append(esc(rel.toTable())).append("\">\n");
            sb.append("    <title>").append(esc(buildRelTooltip(rel))).append("</title>\n");
            StringBuilder pts = new StringBuilder();
            for (ErdModel.Point p : edge.points()) {
                if (!pts.isEmpty()) pts.append(' ');
                pts.append(fmt(p.x())).append(',').append(fmt(p.y()));
            }
            sb.append("    <polyline points=\"").append(pts)
                    .append("\" stroke=\"").append(t.edgeHex)
                    .append("\" stroke-width=\"1.6\" stroke-linejoin=\"round\" stroke-linecap=\"round\"");
            if (!rel.identifying()) {
                sb.append(" stroke-dasharray=\"6 4\"");
            }
            sb.append("/>\n");

            ErdModel.Point fromPt = edge.points().getFirst();
            ErdModel.Point toPt = edge.points().getLast();
            // Child (referencing) side
            appendCrowsFootMarker(sb, fromPt.x(), fromPt.y(), edge.fromAngleDeg(), rel.oneToOne() ? "ZERO_ONE" : "ZERO_MANY", t);
            // Parent (referenced) side
            appendCrowsFootMarker(sb, toPt.x(), toPt.y(), edge.toAngleDeg(), rel.optionalParent() ? "ZERO_ONE" : "ONE_ONLY", t);
            sb.append("  </g>\n");
        }
        sb.append("</g>\n");

        // 2. Entity cards
        sb.append("<g class=\"erd-entities\">\n");
        for (ErdModel.EntityBox box : effLayout.boxes()) {
            ErdModel.ErdEntity entity = entityMap.get(box.entityName());
            if (entity == null) {
                continue;
            }
            boolean isView = entity.isView();
            String hdrBg = isView ? t.headerViewBgHex : t.headerTableBgHex;
            String hdrFg = isView ? t.headerViewTextHex : t.headerTableTextHex;
            String cid = clipIds.get(box.entityName());

            sb.append("  <g data-erd-entity=\"").append(esc(entity.name())).append("\">\n");
            sb.append("    <rect x=\"").append(fmt(box.x())).append("\" y=\"").append(fmt(box.y()))
                    .append("\" width=\"").append(fmt(box.width())).append("\" height=\"").append(fmt(box.height()))
                    .append("\" rx=\"8\" ry=\"8\" fill=\"").append(t.cardBgHex)
                    .append("\" stroke=\"").append(t.cardBorderHex).append("\" stroke-width=\"1.2\"/>\n");

            sb.append("    <g clip-path=\"url(#").append(cid).append(")\">\n");
            sb.append("      <rect x=\"").append(fmt(box.x())).append("\" y=\"").append(fmt(box.y()))
                    .append("\" width=\"").append(fmt(box.width())).append("\" height=\"").append(fmt(box.headerHeight()))
                    .append("\" fill=\"").append(hdrBg).append("\"/>\n");

            if (effMode == ErdMode.DETAILED) {
                sb.append("      <line x1=\"").append(fmt(box.x())).append("\" y1=\"").append(fmt(box.y() + box.headerHeight()))
                        .append("\" x2=\"").append(fmt(box.x() + box.width())).append("\" y2=\"").append(fmt(box.y() + box.headerHeight()))
                        .append("\" stroke=\"").append(isView ? t.headerViewBorderHex : t.cardBorderHex).append("\" stroke-width=\"1\"/>\n");
            }

            double titleY = box.y() + box.headerHeight() / 2.0 + 4.5;
            double maxTitleW = box.width() - (isView ? 68.0 : 28.0);
            String titleText = truncate(entity.name(), maxTitleW, 7.6);
            sb.append("      <text x=\"").append(fmt(box.x() + 14.0)).append("\" y=\"").append(fmt(titleY))
                    .append("\" font-family=\"-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif\" ")
                    .append("font-size=\"13\" font-weight=\"700\" fill=\"").append(hdrFg).append("\">")
                    .append(esc(titleText)).append("</text>\n");

            if (isView) {
                double bw = 38.0;
                double bx = box.x() + box.width() - bw - 10.0;
                double by = box.y() + (box.headerHeight() - 16.0) / 2.0;
                sb.append("      <rect x=\"").append(fmt(bx)).append("\" y=\"").append(fmt(by))
                        .append("\" width=\"").append(fmt(bw)).append("\" height=\"16\" rx=\"4\" fill=\"")
                        .append(t.viewBadgeBgHex).append("\"/>\n");
                sb.append("      <text x=\"").append(fmt(bx + bw / 2.0)).append("\" y=\"").append(fmt(by + 11.5))
                        .append("\" text-anchor=\"middle\" font-family=\"-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif\" ")
                        .append("font-size=\"9\" font-weight=\"700\" fill=\"").append(t.viewBadgeFgHex).append("\">VIEW</text>\n");
            }

            if (effMode == ErdMode.DETAILED) {
                double rowTop = box.y() + box.headerHeight() + 5.0;
                List<ErdModel.ErdColumn> cols = entity.columns();
                double badgeGutter = ErdLayoutEngine.entityBadgeGutter(entity);
                double nameX = box.x() + ErdLayoutEngine.ROW_LEFT_PAD + badgeGutter;
                for (int i = 0; i < cols.size(); i++) {
                    ErdModel.ErdColumn col = cols.get(i);
                    double ry = rowTop + i * box.rowHeight();
                    if (i % 2 == 1) {
                        sb.append("      <rect x=\"").append(fmt(box.x() + 1.0)).append("\" y=\"").append(fmt(ry))
                                .append("\" width=\"").append(fmt(box.width() - 2.0)).append("\" height=\"").append(fmt(box.rowHeight()))
                                .append("\" fill=\"").append(t.rowStripeHex).append("\"/>\n");
                    }
                    double textY = ry + box.rowHeight() / 2.0 + 4.0;
                    double cursorX = box.x() + ErdLayoutEngine.ROW_LEFT_PAD;
                    if (col.primaryKey() && col.foreignKey()) {
                        appendBadge(sb, cursorX, ry + 4.0, "PFK", t.pfkBgHex, t.pfkFgHex);
                    } else if (col.primaryKey()) {
                        appendBadge(sb, cursorX, ry + 4.0, "PK", t.pkBgHex, t.pkFgHex);
                    } else {
                        if (col.foreignKey()) {
                            cursorX += appendBadge(sb, cursorX, ry + 4.0, "FK", t.fkBgHex, t.fkFgHex) + ErdLayoutEngine.BADGE_GAP;
                        }
                        if (col.unique()) {
                            appendBadge(sb, cursorX, ry + 4.0, "UQ", t.uqBgHex, t.uqFgHex);
                        }
                    }

                    String typeLabel = col.dataType() == null ? "" : col.dataType();
                    double rightReserve = Math.min(box.width() * 0.42, typeLabel.length() * 6.2 + (!col.nullable() ? 22.0 : 10.0));
                    double maxNameW = Math.max(40.0, (box.x() + box.width() - rightReserve - 10.0) - nameX);
                    String colLabel = truncate(col.name(), maxNameW, 6.9);

                    sb.append("      <text data-erd-attr=\"").append(esc(col.name()))
                            .append("\" x=\"").append(fmt(nameX)).append("\" y=\"").append(fmt(textY))
                            .append("\" font-family=\"-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif\" ")
                            .append("font-size=\"11.5\" font-weight=\"").append(col.primaryKey() ? "700" : "400")
                            .append("\" fill=\"").append(col.primaryKey() ? t.textPrimaryHex : t.textSecondaryHex)
                            .append("\">").append(esc(colLabel)).append("</text>\n");

                    double typeEndX = box.x() + box.width() - (!col.nullable() ? 26.0 : 10.0);
                    String truncType = truncate(typeLabel, rightReserve, 6.0);
                    sb.append("      <text x=\"").append(fmt(typeEndX)).append("\" y=\"").append(fmt(textY))
                            .append("\" text-anchor=\"end\" font-family=\"ui-monospace,SFMono-Regular,Menlo,Courier New,monospace\" ")
                            .append("font-size=\"10\" fill=\"").append(t.textMutedHex).append("\">")
                            .append(esc(truncType)).append("</text>\n");

                    if (!col.nullable()) {
                        sb.append("      <text x=\"").append(fmt(box.x() + box.width() - 9.0)).append("\" y=\"").append(fmt(textY))
                                .append("\" text-anchor=\"end\" font-family=\"ui-monospace,SFMono-Regular,Menlo,Courier New,monospace\" ")
                                .append("font-size=\"8.5\" font-weight=\"700\" fill=\"").append(t.nnFgHex)
                                .append("\">NN</text>\n");
                    }
                }
            }
            sb.append("    </g>\n");

            // Crisp border overlay so clipPath never trims the stroke
            sb.append("    <rect x=\"").append(fmt(box.x())).append("\" y=\"").append(fmt(box.y()))
                    .append("\" width=\"").append(fmt(box.width())).append("\" height=\"").append(fmt(box.height()))
                    .append("\" rx=\"8\" ry=\"8\" fill=\"none\" stroke=\"").append(t.cardBorderHex)
                    .append("\" stroke-width=\"1.2\"/>\n");
            sb.append("  </g>\n");
        }
        sb.append("</g>\n");

        // 3. Relationship labels rendered on top of edges and boxes
        sb.append("<g class=\"erd-labels\">\n");
        for (ErdModel.EdgeRoute edge : effLayout.edges()) {
            if (edge.label() == null || edge.label().isBlank()) {
                continue;
            }
            double lw = ErdLayoutEngine.estimateLabelWidth(edge.label());
            double lh = 16.0;
            sb.append("  <g data-erd-label=\"").append(esc(edge.relationshipId())).append("\">\n");
            sb.append("    <rect x=\"").append(fmt(edge.labelX() - lw / 2.0)).append("\" y=\"").append(fmt(edge.labelY() - lh / 2.0))
                    .append("\" width=\"").append(fmt(lw)).append("\" height=\"").append(fmt(lh))
                    .append("\" rx=\"4\" fill=\"").append(t.labelBgHex)
                    .append("\" stroke=\"").append(t.labelBorderHex).append("\" stroke-width=\"0.9\"/>\n");
            sb.append("    <text x=\"").append(fmt(edge.labelX())).append("\" y=\"").append(fmt(edge.labelY() + 3.5))
                    .append("\" text-anchor=\"middle\" font-family=\"ui-monospace,SFMono-Regular,Menlo,Courier New,monospace\" ")
                    .append("font-size=\"9.5\" fill=\"").append(t.labelTextHex).append("\">")
                    .append(esc(edge.label())).append("</text>\n");
            sb.append("  </g>\n");
        }
        sb.append("</g>\n");

        sb.append("</svg>\n");
        return sb.toString();
    }

    private static double appendBadge(StringBuilder sb, double x, double y, String label, String bg, String fg) {
        double bw = ErdLayoutEngine.badgeWidth(label);
        sb.append("      <rect x=\"").append(fmt(x)).append("\" y=\"").append(fmt(y))
                .append("\" width=\"").append(fmt(bw)).append("\" height=\"15\" rx=\"3\" fill=\"").append(bg).append("\"/>\n");
        sb.append("      <text x=\"").append(fmt(x + bw / 2.0)).append("\" y=\"").append(fmt(y + 10.7))
                .append("\" text-anchor=\"middle\" font-family=\"-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif\" ")
                .append("font-size=\"8.5\" font-weight=\"700\" fill=\"").append(fg).append("\">")
                .append(esc(label)).append("</text>\n");
        return bw;
    }

    private static void appendCrowsFootMarker(
            StringBuilder sb,
            double x,
            double y,
            double angleDeg,
            String kind,
            ErdVisualTheme t) {
        sb.append("    <g transform=\"translate(").append(fmt(x)).append(',').append(fmt(y))
                .append(") rotate(").append(fmt(angleDeg)).append(")\">\n");
        switch (kind) {
            case "ONE_ONLY" -> {
                sb.append("      <line x1=\"6\" y1=\"-5.5\" x2=\"6\" y2=\"5.5\" stroke=\"").append(t.edgeHex).append("\" stroke-width=\"1.6\"/>\n");
                sb.append("      <line x1=\"11\" y1=\"-5.5\" x2=\"11\" y2=\"5.5\" stroke=\"").append(t.edgeHex).append("\" stroke-width=\"1.6\"/>\n");
            }
            case "ZERO_ONE" -> {
                sb.append("      <line x1=\"6\" y1=\"-5.5\" x2=\"6\" y2=\"5.5\" stroke=\"").append(t.edgeHex).append("\" stroke-width=\"1.6\"/>\n");
                sb.append("      <circle cx=\"13\" cy=\"0\" r=\"3.8\" fill=\"").append(t.canvasBgHex)
                        .append("\" stroke=\"").append(t.edgeHex).append("\" stroke-width=\"1.5\"/>\n");
            }
            default -> {
                // ZERO_MANY: crow's foot prongs fanning to edge + optional circle
                sb.append("      <line x1=\"10\" y1=\"0\" x2=\"0.5\" y2=\"-5.5\" stroke=\"").append(t.edgeHex).append("\" stroke-width=\"1.6\"/>\n");
                sb.append("      <line x1=\"10\" y1=\"0\" x2=\"0.5\" y2=\"5.5\" stroke=\"").append(t.edgeHex).append("\" stroke-width=\"1.6\"/>\n");
                sb.append("      <circle cx=\"14.5\" cy=\"0\" r=\"3.6\" fill=\"").append(t.canvasBgHex)
                        .append("\" stroke=\"").append(t.edgeHex).append("\" stroke-width=\"1.5\"/>\n");
            }
        }
        sb.append("    </g>\n");
    }

    static String buildRelTooltip(ErdModel.ErdRelationship rel) {
        return rel.fromTable() + "(" + String.join(", ", rel.fromColumns()) + ") -> "
                + rel.toTable() + "(" + String.join(", ", rel.toColumns()) + ") ["
                + rel.cardinalityLabel() + "] ON DELETE " + rel.onDelete()
                + ", ON UPDATE " + rel.onUpdate()
                + (rel.constraintName() != null ? " (" + rel.constraintName() + ")" : "");
    }

    private static String truncate(String s, double maxPx, double avgCharPx) {
        if (s == null) {
            return "";
        }
        int maxChars = Math.max(4, (int) Math.floor(maxPx / avgCharPx));
        if (s.length() <= maxChars) {
            return s;
        }
        return s.substring(0, maxChars - 1) + "…";
    }

    private static String esc(String s) {
        return HtmlXmlEscaper.escapeXml(s);
    }

    private static String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.05) {
            return String.format(Locale.ROOT, "%.0f", v);
        }
        return String.format(Locale.ROOT, "%.1f", v);
    }
}
