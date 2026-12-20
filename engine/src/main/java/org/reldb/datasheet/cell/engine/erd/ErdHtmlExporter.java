package org.reldb.datasheet.cell.engine.erd;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.cell.engine.util.HtmlXmlEscaper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * Generates standalone interactive HTML5 ERDs (with inline vector SVG and zero-dependency
 * zoom/pan controls), strict XHTML print layouts for OpenHTMLToPDF, and Word-compatible HTML for MHTML DOC exports.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErdHtmlExporter {

    private static final String LIGHT_DOC_BG = "#ffffff";
    private static final String DARK_DOC_BG = "#0f172a";

    public static byte[] renderHtmlBytes(
            ErdModel model,
            ErdModel.ErdLayout layout,
            ErdMode mode,
            boolean darkTheme) {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        ErdModel.ErdLayout effLayout = layout == null ? model.layoutFor(effMode) : layout;
        String svg = ErdSvgRenderer.renderSvg(model, effLayout, effMode, darkTheme);
        String modeLabel = effMode == ErdMode.DETAILED
                ? "Detailed (Attributes Shown)"
                : "Overview (Entities &amp; Relationships)";

        String pageBg = darkTheme ? DARK_DOC_BG : "#f8fafc";
        String surfaceBg = darkTheme ? "#1e293b" : "#ffffff";
        String borderCol = darkTheme ? "#334155" : "#cbd5e1";
        String textCol = darkTheme ? "#e2e8f0" : "#0f172a";
        String mutedCol = darkTheme ? "#94a3b8" : "#475569";
        String thBg = darkTheme ? "#162033" : "#f1f5f9";
        String accent = darkTheme ? "#38bdf8" : "#0284c7";
        String canvasBg = darkTheme ? "#0b1220" : "#f8fafc";

        StringBuilder sb = new StringBuilder(32_768);
        sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n");
        sb.append("<meta charset=\"UTF-8\"/>\n");
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"/>\n");
        sb.append("<title>").append(esc(model.datasourceId())).append(" — ERD (").append(esc(effMode.key())).append(")</title>\n");
        sb.append("<style>\n");
        sb.append("*{box-sizing:border-box;}\n");
        sb.append("body{margin:0;padding:24px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;background:")
                .append(pageBg).append(";color:").append(textCol).append(";line-height:1.45;}\n");
        sb.append(".erd-doc{max-width:1600px;margin:0 auto;display:flex;flex-direction:column;gap:16px;}\n");
        sb.append(".erd-banner{background:").append(darkTheme ? "#162033" : "#0f172a").append(";color:#f8fafc;padding:18px 22px;border-radius:10px;border:1px solid ").append(borderCol).append(";display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:12px;}\n");
        sb.append(".erd-banner h1{margin:0;font-size:20px;font-weight:700;}\n");
        sb.append(".erd-banner-meta{font-size:12.5px;color:#cbd5e1;margin-top:4px;}\n");
        sb.append(".erd-badge{display:inline-block;padding:4px 10px;border-radius:999px;font-size:11.5px;font-weight:600;background:rgba(56,189,248,0.18);color:#bae6fd;border:1px solid rgba(56,189,248,0.35);}\n");
        sb.append(".erd-stats{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:10px;}\n");
        sb.append(".erd-stat{background:").append(surfaceBg).append(";border:1px solid ").append(borderCol).append(";border-radius:8px;padding:10px 14px;border-left:3px solid ").append(accent).append(";}\n");
        sb.append(".erd-stat-lbl{font-size:11px;text-transform:uppercase;letter-spacing:0.04em;color:").append(mutedCol).append(";font-weight:600;}\n");
        sb.append(".erd-stat-val{font-size:18px;font-weight:700;margin-top:2px;}\n");
        sb.append(".erd-toolbar{display:flex;align-items:center;gap:8px;flex-wrap:wrap;background:").append(surfaceBg).append(";border:1px solid ").append(borderCol).append(";border-radius:8px;padding:8px 12px;}\n");
        sb.append(".erd-btn{background:").append(thBg).append(";color:").append(textCol).append(";border:1px solid ").append(borderCol).append(";border-radius:6px;padding:5px 10px;font-size:12px;cursor:pointer;font-weight:600;}\n");
        sb.append(".erd-btn:hover{border-color:").append(accent).append(";color:").append(accent).append(";}\n");
        sb.append(".erd-zoom-readout{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:12px;min-width:52px;text-align:center;}\n");
        sb.append(".erd-viewport{position:relative;height:min(72vh,760px);overflow:hidden;background:").append(canvasBg).append(";border:1px solid ").append(borderCol).append(";border-radius:10px;cursor:grab;user-select:none;}\n");
        sb.append(".erd-viewport.is-panning{cursor:grabbing;}\n");
        sb.append(".erd-stage{transform-origin:0 0;display:inline-block;}\n");
        sb.append(".erd-stage svg{display:block;}\n");
        sb.append(".erd-legend{display:flex;flex-wrap:wrap;gap:14px;align-items:center;font-size:12px;color:").append(mutedCol).append(";background:").append(surfaceBg).append(";border:1px solid ").append(borderCol).append(";border-radius:8px;padding:8px 14px;}\n");
        sb.append(".erd-pill{display:inline-block;padding:1px 6px;border-radius:4px;font-size:10px;font-weight:700;margin-right:4px;}\n");
        sb.append(".pill-pk{background:#fef3c7;color:#92400e;}.pill-pfk{background:#ede9fe;color:#5b21b6;}.pill-fk{background:#e0f2fe;color:#075985;}.pill-uq{background:#dcfce7;color:#166534;}.pill-nn{color:#dc2626;font-family:monospace;font-weight:700;}\n");
        sb.append(".erd-section{background:").append(surfaceBg).append(";border:1px solid ").append(borderCol).append(";border-radius:10px;padding:14px 16px;}\n");
        sb.append(".erd-section h2{margin:0 0 10px 0;font-size:14px;font-weight:700;border-bottom:2px solid ").append(accent).append(";padding-bottom:6px;}\n");
        sb.append("table.erd-table{width:100%;border-collapse:collapse;font-size:12px;}\n");
        sb.append("table.erd-table th,table.erd-table td{padding:7px 9px;border:1px solid ").append(borderCol).append(";text-align:left;vertical-align:top;}\n");
        sb.append("table.erd-table th{background:").append(thBg).append(";font-weight:700;font-size:11px;text-transform:uppercase;letter-spacing:0.03em;}\n");
        sb.append("table.erd-table code{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:11.5px;}\n");
        sb.append(".erd-empty-note{color:").append(mutedCol).append(";font-style:italic;font-size:12.5px;}\n");
        sb.append("@media print{body{padding:0;background:#fff;color:#0f172a;}.erd-toolbar{display:none;}.erd-viewport{height:auto;overflow:visible;border:1px solid #cbd5e1;}.erd-stage{transform:none !important;width:100% !important;}.erd-stage svg{width:100% !important;height:auto !important;}.erd-section{break-inside:avoid;}}\n");
        sb.append("</style>\n</head>\n<body>\n<div class=\"erd-doc\">\n");

        sb.append("<header class=\"erd-banner\"><div><h1>").append(esc(model.datasourceId()))
                .append(" — Entity-Relationship Diagram</h1><div class=\"erd-banner-meta\">")
                .append(esc(model.databaseProduct())).append(" · Generated ").append(esc(model.generatedAt()))
                .append("</div></div><span class=\"erd-badge\">").append(modeLabel).append("</span></header>\n");

        appendStatsHtml(sb, model.stats());

        sb.append("<div class=\"erd-toolbar\" role=\"toolbar\" aria-label=\"Diagram Zoom Controls\">")
                .append("<button type=\"button\" class=\"erd-btn\" id=\"erd-zin\" title=\"Zoom In (+)\">+</button>")
                .append("<button type=\"button\" class=\"erd-btn\" id=\"erd-zout\" title=\"Zoom Out (-)\">−</button>")
                .append("<button type=\"button\" class=\"erd-btn erd-zoom-readout\" id=\"erd-zreset\" title=\"Reset Zoom (100%)\">100%</button>")
                .append("<button type=\"button\" class=\"erd-btn\" id=\"erd-zfit\" title=\"Fit Diagram to View\">Fit</button>")
                .append("<button type=\"button\" class=\"erd-btn\" id=\"erd-print\" title=\"Print Diagram\">Print</button>")
                .append("<span style=\"font-size:11.5px;color:").append(mutedCol).append(";margin-left:auto;\">Scroll to zoom · Drag canvas to pan</span>")
                .append("</div>\n");

        sb.append("<div class=\"erd-viewport\" id=\"erd-vp\"><div class=\"erd-stage\" id=\"erd-stage\">")
                .append(svg)
                .append("</div></div>\n");

        appendLegendHtml(sb);
        appendReferenceTablesHtml(sb, model, effMode);

        sb.append("</div>\n<script>\n");
        sb.append("(function(){\n")
                .append("  var vp=document.getElementById('erd-vp'),stage=document.getElementById('erd-stage');\n")
                .append("  var lbl=document.getElementById('erd-zreset'),svg=stage?stage.querySelector('svg'):null;\n")
                .append("  if(!vp||!stage||!svg)return;\n")
                .append("  var natW=").append(String.format(Locale.ROOT, "%.1f", Math.max(480.0, effLayout.width()))).append(",natH=")
                .append(String.format(Locale.ROOT, "%.1f", Math.max(240.0, effLayout.height()))).append(";\n")
                .append("  var z=1,tx=0,ty=0,drag=false,sx=0,sy=0,stx=0,sty=0;\n")
                .append("  function apply(){z=Math.max(0.2,Math.min(3,z));stage.style.transform='translate('+tx+'px,'+ty+'px) scale('+z+')';if(lbl)lbl.textContent=Math.round(z*100)+'%';}\n")
                .append("  function fit(){var vw=Math.max(100,vp.clientWidth-24),vh=Math.max(100,vp.clientHeight-24);z=Math.max(0.2,Math.min(1.5,Math.min(vw/natW,vh/natH)));tx=(vp.clientWidth-natW*z)/2;ty=(vp.clientHeight-natH*z)/2;apply();}\n")
                .append("  document.getElementById('erd-zin').onclick=function(){z*=1.2;apply();};\n")
                .append("  document.getElementById('erd-zout').onclick=function(){z/=1.2;apply();};\n")
                .append("  lbl.onclick=function(){z=1;tx=16;ty=16;apply();};\n")
                .append("  document.getElementById('erd-zfit').onclick=fit;\n")
                .append("  document.getElementById('erd-print').onclick=function(){window.print();};\n")
                .append("  vp.addEventListener('wheel',function(e){e.preventDefault();var r=vp.getBoundingClientRect();var px=e.clientX-r.left,py=e.clientY-r.top;var oz=z;z=Math.max(0.2,Math.min(3,z*(e.deltaY<0?1.12:1/1.12)));var k=z/oz;tx=px-(px-tx)*k;ty=py-(py-ty)*k;apply();},{passive:false});\n")
                .append("  vp.addEventListener('pointerdown',function(e){if(e.button!==0)return;drag=true;sx=e.clientX;sy=e.clientY;stx=tx;sty=ty;vp.classList.add('is-panning');vp.setPointerCapture(e.pointerId);});\n")
                .append("  vp.addEventListener('pointermove',function(e){if(!drag)return;tx=stx+(e.clientX-sx);ty=sty+(e.clientY-sy);apply();});\n")
                .append("  function end(){drag=false;vp.classList.remove('is-panning');}\n")
                .append("  vp.addEventListener('pointerup',end);vp.addEventListener('pointercancel',end);\n")
                .append("  window.addEventListener('resize',fit);fit();\n")
                .append("})();\n");
        sb.append("</script>\n</body>\n</html>\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Strict XHTML + CSS 2.1 print document tailored for OpenHTMLToPDF.
     */
    public static String renderPrintXhtml(
            ErdModel model,
            ErdMode mode,
            ErdCanvasRenderer.RenderedImage img) {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        boolean landscape = img.logicalWidth() >= img.logicalHeight();
        // A4 in pt: portrait 595.28 x 841.89, landscape 841.89 x 595.28
        double pageW = landscape ? 841.89 : 595.28;
        double pageH = landscape ? 595.28 : 841.89;
        double marginLR = 34.0; // ~12mm
        double marginTB = 48.0; // ~17mm
        double maxImgW = pageW - marginLR * 2.0 - 16.0;
        double maxImgH = landscape ? (pageH - marginTB * 2.0 - 120.0) : (pageH - marginTB * 2.0 - 160.0);
        double[] fit = fitSize(img.logicalWidth(), img.logicalHeight(), maxImgW, maxImgH);

        String dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(img.pngBytes());
        String modeLabel = effMode == ErdMode.DETAILED ? "Detailed (Attributes Shown)" : "Overview (Entities &amp; Relationships)";

        StringBuilder sb = new StringBuilder(32_768);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<html xmlns=\"http://www.w3.org/1999/xhtml\">\n<head>\n");
        sb.append("<meta charset=\"UTF-8\"/>\n");
        sb.append("<title>").append(esc(model.datasourceId())).append(" — ERD</title>\n");
        sb.append("<style>\n");
        sb.append("@page { size: A4 ").append(landscape ? "landscape" : "portrait")
                .append("; margin: 17mm 12mm 17mm 12mm;")
                .append(" @top-left { content: element(erdhdr); width: 100%; }")
                .append(" @bottom-left { content: \"The Datasheet ERD · ").append(escCss(model.datasourceId())).append("\"; font-size: 7.5pt; color: #64748b; }")
                .append(" @bottom-right { content: \"Page \" counter(page) \" of \" counter(pages); font-size: 7.5pt; color: #64748b; } }\n");
        sb.append("body { font-family: Arial, Helvetica, sans-serif; color: #0f172a; font-size: 8.5pt; margin: 0; padding: 0; background: ").append(LIGHT_DOC_BG).append("; }\n");
        sb.append(".running-hdr { position: running(erdhdr); font-size: 7.5pt; color: #64748b; border-bottom: 0.6pt solid #cbd5e1; padding-bottom: 3pt; width: 100%; }\n");
        sb.append(".hdr-tbl { width: 100%; border-collapse: collapse; }\n");
        sb.append(".hdr-right { text-align: right; }\n");
        sb.append(".banner { background: #0f172a; color: #ffffff; padding: 10pt 14pt; margin-bottom: 8pt; }\n");
        sb.append(".banner h1 { margin: 0; font-size: 14pt; }\n");
        sb.append(".banner-sub { font-size: 8pt; color: #cbd5e1; margin-top: 2pt; }\n");
        sb.append(".stats-tbl { width: 100%; border-collapse: separate; border-spacing: 5pt 0; margin: 0 -5pt 8pt -5pt; }\n");
        sb.append(".stat-cell { background: #f8fafc; border: 0.6pt solid #cbd5e1; border-left: 2.5pt solid #0284c7; padding: 5pt 8pt; }\n");
        sb.append(".stat-lbl { font-size: 6.8pt; color: #64748b; text-transform: uppercase; }\n");
        sb.append(".stat-val { font-size: 11.5pt; font-weight: bold; color: #0f172a; }\n");
        sb.append(".diagram-frame { border: 0.8pt solid #cbd5e1; padding: 6pt; background: #f8fafc; text-align: center; page-break-inside: avoid; margin-bottom: 8pt; }\n");
        sb.append(".diagram-img { display: block; margin: 0 auto; }\n");
        sb.append(".legend { font-size: 7.5pt; color: #334155; background: #f8fafc; border: 0.6pt solid #cbd5e1; padding: 5pt 8pt; margin-bottom: 10pt; page-break-inside: avoid; }\n");
        sb.append(".pill { display: inline-block; padding: 0.5pt 3pt; font-size: 6.8pt; font-weight: bold; margin-right: 2pt; }\n");
        sb.append(".pill-pk { background: #fef3c7; color: #92400e; }\n");
        sb.append(".pill-pfk { background: #ede9fe; color: #5b21b6; }\n");
        sb.append(".pill-fk { background: #e0f2fe; color: #075985; }\n");
        sb.append(".pill-uq { background: #dcfce7; color: #166534; }\n");
        sb.append(".pill-nn { color: #dc2626; font-weight: bold; }\n");
        sb.append("h2 { font-size: 10pt; margin: 10pt 0 4pt 0; padding-bottom: 2pt; border-bottom: 1.5pt solid #0284c7; page-break-after: avoid; }\n");
        sb.append("table.erd-table { width: 100%; border-collapse: collapse; font-size: 7.5pt; margin-bottom: 8pt; }\n");
        sb.append("table.erd-table thead { display: table-header-group; }\n");
        sb.append("table.erd-table tr { page-break-inside: avoid; }\n");
        sb.append("table.erd-table th, table.erd-table td { border: 0.5pt solid #cbd5e1; padding: 3.5pt 5pt; text-align: left; vertical-align: top; }\n");
        sb.append("table.erd-table th { background: #f1f5f9; font-weight: bold; font-size: 7pt; }\n");
        sb.append(".mono { font-family: 'Courier New', monospace; }\n");
        sb.append(".empty-note { color: #64748b; font-style: italic; font-size: 8pt; }\n");
        sb.append("</style>\n</head>\n<body>\n");

        sb.append("<div class=\"running-hdr\"><table class=\"hdr-tbl\"><tr><td>")
                .append(esc(model.datasourceId())).append(" (").append(esc(model.databaseProduct())).append(")</td>")
                .append("<td class=\"hdr-right\">").append(modeLabel).append("</td></tr></table></div>\n");

        sb.append("<div class=\"banner\"><h1>").append(esc(model.datasourceId()))
                .append(" — Entity-Relationship Diagram</h1><div class=\"banner-sub\">")
                .append(esc(model.databaseProduct())).append(" · ").append(modeLabel)
                .append(" · Generated ").append(esc(model.generatedAt())).append("</div></div>\n");

        appendStatsTablePrint(sb, model.stats());

        sb.append("<div class=\"diagram-frame\"><img class=\"diagram-img\" alt=\"ERD Diagram\" src=\"")
                .append(dataUri).append("\" style=\"width:")
                .append(fmtPt(fit[0])).append("pt;height:").append(fmtPt(fit[1])).append("pt;\"/></div>\n");

        appendLegendPrintHtml(sb);
        appendReferenceTablesPrintHtml(sb, model, effMode);

        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    /**
     * Word-compatible HTML body used by {@link ErdDocExporter} inside RFC 2557 MHTML (.doc).
     */
    public static String renderWordHtml(
            ErdModel model,
            ErdMode mode,
            ErdCanvasRenderer.RenderedImage img,
            String imageFilename) {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        boolean landscape = img.logicalWidth() >= img.logicalHeight();
        double maxW = landscape ? 720.0 : 480.0;
        double maxH = landscape ? 420.0 : 540.0;
        double[] fit = fitSize(img.logicalWidth(), img.logicalHeight(), maxW, maxH);
        String modeLabel = effMode == ErdMode.DETAILED ? "Detailed (Attributes Shown)" : "Overview (Entities &amp; Relationships)";

        StringBuilder sb = new StringBuilder(16_384);
        sb.append("<!DOCTYPE html>\n<html xmlns:o=\"urn:schemas-microsoft-com:office:office\" ")
                .append("xmlns:w=\"urn:schemas-microsoft-com:office:word\" ")
                .append("xmlns=\"http://www.w3.org/TR/REC-html40\">\n<head>\n")
                .append("<meta charset=\"UTF-8\"/>\n")
                .append("<title>").append(esc(model.datasourceId())).append(" — ERD</title>\n")
                .append("<!--[if gte mso 9]><xml><w:WordDocument><w:View>Print</w:View><w:Zoom>100</w:Zoom></w:WordDocument></xml><![endif]-->\n")
                .append("<style>\n")
                .append("body{font-family:Arial,sans-serif;color:#0f172a;font-size:9pt;margin:16pt;}\n")
                .append(".banner{background:#0f172a;color:#ffffff;padding:12pt 16pt;margin-bottom:10pt;}\n")
                .append(".banner h1{margin:0;font-size:16pt;}\n")
                .append(".banner-sub{font-size:9pt;color:#cbd5e1;margin-top:3pt;}\n")
                .append("table.stats{width:100%;border-collapse:collapse;margin-bottom:10pt;}\n")
                .append("table.stats td{background:#f8fafc;border:1px solid #cbd5e1;border-left:3px solid #0284c7;padding:6pt 9pt;}\n")
                .append(".stat-lbl{font-size:7.5pt;color:#64748b;text-transform:uppercase;}\n")
                .append(".stat-val{font-size:13pt;font-weight:bold;}\n")
                .append(".diagram{border:1px solid #cbd5e1;padding:6pt;background:#f8fafc;text-align:center;margin-bottom:10pt;}\n")
                .append(".legend{font-size:8pt;color:#334155;background:#f8fafc;border:1px solid #cbd5e1;padding:6pt 10pt;margin-bottom:12pt;}\n")
                .append("h2{font-size:11pt;margin:12pt 0 5pt 0;padding-bottom:3pt;border-bottom:2px solid #0284c7;}\n")
                .append("table.erd-table{width:100%;border-collapse:collapse;font-size:8.5pt;margin-bottom:10pt;}\n")
                .append("table.erd-table th,table.erd-table td{border:1px solid #cbd5e1;padding:4pt 6pt;text-align:left;vertical-align:top;}\n")
                .append("table.erd-table th{background:#f1f5f9;font-weight:bold;}\n")
                .append(".mono{font-family:'Courier New',monospace;}\n")
                .append("</style>\n</head>\n<body>\n");

        sb.append("<div class=\"banner\"><h1>").append(esc(model.datasourceId()))
                .append(" — Entity-Relationship Diagram</h1><div class=\"banner-sub\">")
                .append(esc(model.databaseProduct())).append(" · ").append(modeLabel)
                .append(" · Generated ").append(esc(model.generatedAt())).append("</div></div>\n");

        sb.append("<table class=\"stats\"><tr>")
                .append(wordStatCell("Tables", model.stats().tableCount()))
                .append(wordStatCell("Views", model.stats().viewCount()))
                .append(wordStatCell("Columns", model.stats().columnCount()))
                .append(wordStatCell("Primary Keys", model.stats().primaryKeyCount()))
                .append(wordStatCell("Relationships", model.stats().relationshipCount()))
                .append("</tr></table>\n");

        sb.append("<div class=\"diagram\"><img src=\"").append(esc(imageFilename))
                .append("\" alt=\"ERD Diagram\" width=\"").append((int) Math.round(fit[0] * 96.0 / 72.0))
                .append("\" height=\"").append((int) Math.round(fit[1] * 96.0 / 72.0))
                .append("\" style=\"width:").append(fmtPt(fit[0])).append("pt;height:").append(fmtPt(fit[1])).append("pt;\"/></div>\n");

        appendLegendPrintHtml(sb);
        appendReferenceTablesPrintHtml(sb, model, effMode);

        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    private static void appendStatsHtml(StringBuilder sb, ErdModel.ErdStats st) {
        sb.append("<div class=\"erd-stats\">")
                .append(statCard("Tables", st.tableCount()))
                .append(statCard("Views", st.viewCount()))
                .append(statCard("Columns", st.columnCount()))
                .append(statCard("Primary Keys", st.primaryKeyCount()))
                .append(statCard("Relationships", st.relationshipCount()))
                .append("</div>\n");
    }

    private static String statCard(String label, int val) {
        return "<div class=\"erd-stat\"><div class=\"erd-stat-lbl\">" + esc(label)
                + "</div><div class=\"erd-stat-val\">" + val + "</div></div>";
    }

    private static void appendStatsTablePrint(StringBuilder sb, ErdModel.ErdStats st) {
        sb.append("<table class=\"stats-tbl\"><tr>")
                .append(printStatCell("Tables", st.tableCount()))
                .append(printStatCell("Views", st.viewCount()))
                .append(printStatCell("Columns", st.columnCount()))
                .append(printStatCell("Primary Keys", st.primaryKeyCount()))
                .append(printStatCell("Relationships", st.relationshipCount()))
                .append("</tr></table>\n");
    }

    private static String printStatCell(String label, int val) {
        return "<td class=\"stat-cell\"><div class=\"stat-lbl\">" + esc(label)
                + "</div><div class=\"stat-val\">" + val + "</div></td>";
    }

    private static String wordStatCell(String label, int val) {
        return "<td><div class=\"stat-lbl\">" + esc(label)
                + "</div><div class=\"stat-val\">" + val + "</div></td>";
    }

    private static void appendLegendHtml(StringBuilder sb) {
        sb.append("<div class=\"erd-legend\">")
                .append("<span><span class=\"erd-pill pill-pk\">PK</span>Primary Key</span>")
                .append("<span><span class=\"erd-pill pill-pfk\">PFK</span>Primary + Foreign Key</span>")
                .append("<span><span class=\"erd-pill pill-fk\">FK</span>Foreign Key</span>")
                .append("<span><span class=\"erd-pill pill-uq\">UQ</span>Unique</span>")
                .append("<span><span class=\"pill-nn\">NN</span> Not Null</span>")
                .append("<span><strong>Solid line:</strong> Identifying FK</span>")
                .append("<span><strong>Dashed line:</strong> Non-identifying FK</span>")
                .append("<span><strong>Crow's Foot:</strong> || mandatory 1 · o| optional 0..1 · o&lt; zero-or-many</span>")
                .append("</div>\n");
    }

    private static void appendLegendPrintHtml(StringBuilder sb) {
        sb.append("<div class=\"legend\">")
                .append("<span class=\"pill pill-pk\">PK</span> Primary Key &#160;&#160; ")
                .append("<span class=\"pill pill-pfk\">PFK</span> Primary+Foreign Key &#160;&#160; ")
                .append("<span class=\"pill pill-fk\">FK</span> Foreign Key &#160;&#160; ")
                .append("<span class=\"pill pill-uq\">UQ</span> Unique &#160;&#160; ")
                .append("<span class=\"pill-nn\">NN</span> Not Null &#160;&#160; ")
                .append("<b>Solid:</b> Identifying &#160;&#160; <b>Dashed:</b> Non-identifying &#160;&#160; ")
                .append("<b>Crow's Foot:</b> || mandatory 1, o| optional 0..1, o&lt; zero-or-many")
                .append("</div>\n");
    }

    private static void appendReferenceTablesHtml(StringBuilder sb, ErdModel model, ErdMode mode) {
        if (mode == ErdMode.OVERVIEW) {
            sb.append("<section class=\"erd-section\"><h2>Entities</h2>");
            if (model.entities().isEmpty()) {
                sb.append("<p class=\"erd-empty-note\">No tables or views found.</p>");
            } else {
                sb.append("<table class=\"erd-table\"><thead><tr><th>Entity Name</th><th>Type</th></tr></thead><tbody>");
                for (ErdModel.ErdEntity e : model.entities()) {
                    sb.append("<tr><td><strong>").append(esc(e.name())).append("</strong></td><td>")
                            .append(esc(e.tableType())).append("</td></tr>");
                }
                sb.append("</tbody></table>");
            }
            sb.append("</section>\n");

            sb.append("<section class=\"erd-section\"><h2>Relationships</h2>");
            if (model.relationships().isEmpty()) {
                sb.append("<p class=\"erd-empty-note\">No foreign key relationships defined.</p>");
            } else {
                sb.append("<table class=\"erd-table\"><thead><tr><th>From Table</th><th>To Table</th><th>Cardinality</th><th>Constraint</th></tr></thead><tbody>");
                for (ErdModel.ErdRelationship r : model.relationships()) {
                    sb.append("<tr><td>").append(esc(r.fromTable())).append("</td><td>")
                            .append(esc(r.toTable())).append("</td><td><code>")
                            .append(esc(r.cardinalityLabel())).append("</code></td><td><code>")
                            .append(esc(r.constraintName() == null ? "" : r.constraintName()))
                            .append("</code></td></tr>");
                }
                sb.append("</tbody></table>");
            }
            sb.append("</section>\n");
            return;
        }

        sb.append("<section class=\"erd-section\"><h2>Foreign Key Constraints</h2>");
        if (model.relationships().isEmpty()) {
            sb.append("<p class=\"erd-empty-note\">No foreign key constraints defined.</p>");
        } else {
            sb.append("<table class=\"erd-table\"><thead><tr>")
                    .append("<th>Constraint</th><th>From Table</th><th>From Columns</th>")
                    .append("<th>To Table</th><th>To Columns</th><th>Cardinality</th>")
                    .append("<th>On Delete</th><th>On Update</th></tr></thead><tbody>");
            for (ErdModel.ErdRelationship r : model.relationships()) {
                sb.append("<tr><td><code>").append(esc(r.constraintName() == null ? "" : r.constraintName())).append("</code></td>")
                        .append("<td>").append(esc(r.fromTable())).append("</td>")
                        .append("<td><code>").append(esc(String.join(", ", r.fromColumns()))).append("</code></td>")
                        .append("<td>").append(esc(r.toTable())).append("</td>")
                        .append("<td><code>").append(esc(String.join(", ", r.toColumns()))).append("</code></td>")
                        .append("<td><code>").append(esc(r.cardinalityLabel())).append("</code></td>")
                        .append("<td>").append(esc(r.onDelete())).append("</td>")
                        .append("<td>").append(esc(r.onUpdate())).append("</td></tr>");
            }
            sb.append("</tbody></table>");
        }
        sb.append("</section>\n");

        sb.append("<section class=\"erd-section\"><h2>Entities &amp; Attributes</h2>");
        if (model.entities().isEmpty()) {
            sb.append("<p class=\"erd-empty-note\">No tables or views found.</p>");
        } else {
            sb.append("<table class=\"erd-table\"><thead><tr>")
                    .append("<th>Entity</th><th>Type</th><th>Column</th><th>Data Type</th>")
                    .append("<th>Keys</th><th>Nullable</th><th>Default</th></tr></thead><tbody>");
            for (ErdModel.ErdEntity e : model.entities()) {
                for (ErdModel.ErdColumn c : e.columns()) {
                    sb.append("<tr><td><strong>").append(esc(e.name())).append("</strong></td>")
                            .append("<td>").append(esc(e.tableType())).append("</td>")
                            .append("<td><code>").append(esc(c.name())).append("</code></td>")
                            .append("<td><code>").append(esc(c.dataType())).append("</code></td>")
                            .append("<td>").append(esc(formatKeys(c))).append("</td>")
                            .append("<td>").append(c.nullable() ? "YES" : "NO").append("</td>")
                            .append("<td><code>").append(esc(c.defaultValue() == null ? "" : c.defaultValue())).append("</code></td></tr>");
                }
            }
            sb.append("</tbody></table>");
        }
        sb.append("</section>\n");
    }

    private static void appendReferenceTablesPrintHtml(StringBuilder sb, ErdModel model, ErdMode mode) {
        if (mode == ErdMode.OVERVIEW) {
            sb.append("<h2>Entities</h2>");
            if (model.entities().isEmpty()) {
                sb.append("<p class=\"empty-note\">No tables or views found.</p>");
            } else {
                sb.append("<table class=\"erd-table\"><thead><tr><th>Entity Name</th><th>Type</th></tr></thead><tbody>");
                for (ErdModel.ErdEntity e : model.entities()) {
                    sb.append("<tr><td><b>").append(esc(e.name())).append("</b></td><td>")
                            .append(esc(e.tableType())).append("</td></tr>");
                }
                sb.append("</tbody></table>\n");
            }

            sb.append("<h2>Relationships</h2>");
            if (model.relationships().isEmpty()) {
                sb.append("<p class=\"empty-note\">No foreign key relationships defined.</p>");
            } else {
                sb.append("<table class=\"erd-table\"><thead><tr><th>From Table</th><th>To Table</th><th>Cardinality</th><th>Constraint</th></tr></thead><tbody>");
                for (ErdModel.ErdRelationship r : model.relationships()) {
                    sb.append("<tr><td>").append(esc(r.fromTable())).append("</td><td>")
                            .append(esc(r.toTable())).append("</td><td class=\"mono\">")
                            .append(esc(r.cardinalityLabel())).append("</td><td class=\"mono\">")
                            .append(esc(r.constraintName() == null ? "" : r.constraintName()))
                            .append("</td></tr>");
                }
                sb.append("</tbody></table>\n");
            }
            return;
        }

        sb.append("<h2>Foreign Key Constraints</h2>");
        if (model.relationships().isEmpty()) {
            sb.append("<p class=\"empty-note\">No foreign key constraints defined.</p>");
        } else {
            sb.append("<table class=\"erd-table\"><thead><tr>")
                    .append("<th>Constraint</th><th>From Table</th><th>From Columns</th>")
                    .append("<th>To Table</th><th>To Columns</th><th>Cardinality</th>")
                    .append("<th>On Delete</th><th>On Update</th></tr></thead><tbody>");
            for (ErdModel.ErdRelationship r : model.relationships()) {
                sb.append("<tr><td class=\"mono\">").append(esc(r.constraintName() == null ? "" : r.constraintName())).append("</td>")
                        .append("<td>").append(esc(r.fromTable())).append("</td>")
                        .append("<td class=\"mono\">").append(esc(String.join(", ", r.fromColumns()))).append("</td>")
                        .append("<td>").append(esc(r.toTable())).append("</td>")
                        .append("<td class=\"mono\">").append(esc(String.join(", ", r.toColumns()))).append("</td>")
                        .append("<td class=\"mono\">").append(esc(r.cardinalityLabel())).append("</td>")
                        .append("<td>").append(esc(r.onDelete())).append("</td>")
                        .append("<td>").append(esc(r.onUpdate())).append("</td></tr>");
            }
            sb.append("</tbody></table>\n");
        }

        sb.append("<h2>Entities &amp; Attributes</h2>");
        if (model.entities().isEmpty()) {
            sb.append("<p class=\"empty-note\">No tables or views found.</p>");
        } else {
            sb.append("<table class=\"erd-table\"><thead><tr>")
                    .append("<th>Entity</th><th>Type</th><th>Column</th><th>Data Type</th>")
                    .append("<th>Keys</th><th>Nullable</th><th>Default</th></tr></thead><tbody>");
            for (ErdModel.ErdEntity e : model.entities()) {
                for (ErdModel.ErdColumn c : e.columns()) {
                    sb.append("<tr><td><b>").append(esc(e.name())).append("</b></td>")
                            .append("<td>").append(esc(e.tableType())).append("</td>")
                            .append("<td class=\"mono\">").append(esc(c.name())).append("</td>")
                            .append("<td class=\"mono\">").append(esc(c.dataType())).append("</td>")
                            .append("<td>").append(esc(formatKeys(c))).append("</td>")
                            .append("<td>").append(c.nullable() ? "YES" : "NO").append("</td>")
                            .append("<td class=\"mono\">").append(esc(c.defaultValue() == null ? "" : c.defaultValue())).append("</td></tr>");
                }
            }
            sb.append("</tbody></table>\n");
        }
    }

    static String formatKeys(ErdModel.ErdColumn c) {
        StringBuilder sb = new StringBuilder();
        if (c.primaryKey() && c.foreignKey()) {
            sb.append("PK, FK");
        } else if (c.primaryKey()) {
            sb.append("PK");
        } else if (c.foreignKey()) {
            sb.append("FK");
        }
        if (c.unique() && !c.primaryKey()) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append("UQ");
        }
        return sb.toString();
    }

    static double[] fitSize(double srcW, double srcH, double maxW, double maxH) {
        double sw = Math.max(1.0, srcW);
        double sh = Math.max(1.0, srcH);
        double scale = Math.min(maxW / sw, maxH / sh);
        if (scale <= 0.0) {
            scale = 1.0;
        }
        return new double[]{sw * scale, sh * scale};
    }

    private static String fmtPt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String esc(String s) {
        return HtmlXmlEscaper.escapeXml(s);
    }

    private static String escCss(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ");
    }
}
