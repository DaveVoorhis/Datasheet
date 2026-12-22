package org.reldb.datasheet.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.poi.common.usermodel.PictureType;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.util.Units;
import org.apache.poi.xwpf.model.XWPFHeaderFooterPolicy;
import org.apache.poi.xwpf.usermodel.BreakType;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFPicture;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.xmlbeans.impl.xb.xmlschema.SpaceAttribute;
import org.openxmlformats.schemas.drawingml.x2006.wordprocessingDrawing.CTInline;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBody;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTColor;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTDecimalNumber;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTDocDefaults;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTDrawing;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTFldChar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTFonts;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTHpsMeasure;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPBdr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPrDefault;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPrGeneral;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPrDefault;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTShd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSpacing;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyles;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTbl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblBorders;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblCellMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTc;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcBorders;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTText;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTrPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTVMerge;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STFldCharType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STLineSpacingRule;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STPageOrientation;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STShd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Generates clean, standards-compliant WordprocessingML ({@code .docx}) summary reports using Apache POI
 * {@link XWPFDocument}, matching theme palettes, exact fixed-width table grids, cross-platform fonts,
 * native running headers/footers with styled complex page fields, keep-together/keep-next pagination rules,
 * richly formatted markdown callouts, and properly scaled 2D/3D charts.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportDocxExporter {

    private static final double MM_TO_TWIPS = 56.6929133858;
    private static final String MONO_FONT = "Courier New";

    private record PageGeometry(
            int pageWTwips,
            int pageHTwips,
            int marginTopTwips,
            int marginRightTwips,
            int marginBottomTwips,
            int marginLeftTwips,
            boolean landscape) {

        int usableWidthTwips() {
            return Math.max(2880, pageWTwips - marginLeftTwips - marginRightTwips);
        }

        int usableHeightTwips() {
            return Math.max(2880, pageHTwips - marginTopTwips - marginBottomTwips);
        }

        double usableWidthPts() {
            return usableWidthTwips() / 20.0;
        }

        double usableHeightPts() {
            return usableHeightTwips() / 20.0;
        }
    }

    public static byte[] renderDocx(EvaluatedReport evaluated) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream(32_768)) {
            ReportDefinition def = evaluated.report();
            ReportPageSetup ps = def.pageSetup() == null ? ReportPageSetup.defaults() : def.pageSetup();
            String accentHex = stripHash(ps.effectiveAccentColor(), "1D4ED8");
            String fontName = resolveDocxFont(ps.effectiveFontFamily());
            AtomicInteger drawingIdSeq = new AtomicInteger(1);

            boolean hasHeader;
            boolean hasFooter;
            if (evaluated.evaluatedGrid() != null) {
                hasHeader = evaluated.evaluatedGrid().pageHeader() != null
                        && evaluated.evaluatedGrid().pageHeader().visible()
                        && !evaluated.evaluatedGrid().pageHeader().cells().isEmpty();
                hasFooter = evaluated.evaluatedGrid().pageFooter() != null
                        && evaluated.evaluatedGrid().pageFooter().visible()
                        && !evaluated.evaluatedGrid().pageFooter().cells().isEmpty();
            } else {
                hasHeader = evaluated.resolvedHeader() != null && evaluated.resolvedHeader().visible();
                hasFooter = evaluated.resolvedFooter() != null && evaluated.resolvedFooter().visible();
            }
            PageGeometry geom = computeGeometry(ps, hasHeader, hasFooter);

            configureDefaultStyles(doc, fontName);
            CTBody body = doc.getDocument().getBody();
            CTSectPr sectPr = body.isSetSectPr() ? body.getSectPr() : body.addNewSectPr();
            applyGeometryToSectPr(sectPr, geom);

            if (evaluated.evaluatedGrid() != null) {
                renderGridReportDocx(doc, sectPr, evaluated.evaluatedGrid(), geom, fontName, drawingIdSeq);
            } else {
                configureHeaderAndFooter(doc, sectPr, evaluated, geom, fontName);

                if (evaluated.summaryBar() != null && evaluated.summaryBar().enabled()
                        && ("TOP".equalsIgnoreCase(evaluated.summaryBar().position())
                        || "BOTH".equalsIgnoreCase(evaluated.summaryBar().position()))) {
                    appendSummaryBar(doc, evaluated.summaryBar(), geom, accentHex, fontName);
                }

                for (EvaluatedReport.EvaluatedSection sec : evaluated.sections()) {
                    appendSection(doc, evaluated, sec, ps, geom, accentHex, fontName, drawingIdSeq);
                }

                if (evaluated.summaryBar() != null && evaluated.summaryBar().enabled()
                        && ("BOTTOM".equalsIgnoreCase(evaluated.summaryBar().position())
                        || "BOTH".equalsIgnoreCase(evaluated.summaryBar().position()))) {
                    appendSummaryBar(doc, evaluated.summaryBar(), geom, accentHex, fontName);
                }
            }

            doc.write(out);
            return out.toByteArray();
        } catch (InvalidFormatException e) {
            throw new IOException("Failed to embed chart image in DOCX report: " + e.getMessage(), e);
        }
    }

    // ==================== Page Geometry, Styles, Headers & Footers ====================

    private static PageGeometry computeGeometry(ReportPageSetup ps, boolean hasHeader, boolean hasFooter) {
        int wTwips;
        int hTwips;
        switch (ps.effectivePageSize()) {
            case "LETTER" -> { wTwips = 12240; hTwips = 15840; }
            case "LEGAL" -> { wTwips = 12240; hTwips = 20160; }
            case "TABLOID" -> { wTwips = 15840; hTwips = 24480; }
            default -> { wTwips = 11906; hTwips = 16838; }
        }
        boolean landscape = ps.isLandscape();
        if (landscape) {
            int tmp = wTwips;
            wTwips = hTwips;
            hTwips = tmp;
        }
        int mTop = Math.max(hasHeader ? 900 : 540, (int) Math.round(ps.marginTopOrDefault() * MM_TO_TWIPS));
        int mBottom = Math.max(hasFooter ? 900 : 540, (int) Math.round(ps.marginBottomOrDefault() * MM_TO_TWIPS));
        int mRight = Math.max(540, (int) Math.round(ps.marginRightOrDefault() * MM_TO_TWIPS));
        int mLeft = Math.max(540, (int) Math.round(ps.marginLeftOrDefault() * MM_TO_TWIPS));
        return new PageGeometry(wTwips, hTwips, mTop, mRight, mBottom, mLeft, landscape);
    }

    private static void applyGeometryToSectPr(CTSectPr sectPr, PageGeometry geom) {
        CTPageSz pageSize = sectPr.isSetPgSz() ? sectPr.getPgSz() : sectPr.addNewPgSz();
        pageSize.setW(BigInteger.valueOf(geom.pageWTwips()));
        pageSize.setH(BigInteger.valueOf(geom.pageHTwips()));
        pageSize.setOrient(geom.landscape() ? STPageOrientation.LANDSCAPE : STPageOrientation.PORTRAIT);

        CTPageMar margins = sectPr.isSetPgMar() ? sectPr.getPgMar() : sectPr.addNewPgMar();
        margins.setTop(BigInteger.valueOf(geom.marginTopTwips()));
        margins.setRight(BigInteger.valueOf(geom.marginRightTwips()));
        margins.setBottom(BigInteger.valueOf(geom.marginBottomTwips()));
        margins.setLeft(BigInteger.valueOf(geom.marginLeftTwips()));
        margins.setHeader(BigInteger.valueOf(360));
        margins.setFooter(BigInteger.valueOf(360));
    }

    private static void configureDefaultStyles(XWPFDocument doc, String fontName) {
        XWPFStyles styles = doc.createStyles();
        CTStyles ctStyles = styles.getCtStyles();
        CTDocDefaults defs = ctStyles.isSetDocDefaults() ? ctStyles.getDocDefaults() : ctStyles.addNewDocDefaults();

        CTRPrDefault rPrDef = defs.isSetRPrDefault() ? defs.getRPrDefault() : defs.addNewRPrDefault();
        CTRPr rPr = rPrDef.isSetRPr() ? rPrDef.getRPr() : rPrDef.addNewRPr();
        CTFonts fonts = rPr.sizeOfRFontsArray() > 0 ? rPr.getRFontsArray(0) : rPr.addNewRFonts();
        fonts.setAscii(fontName);
        fonts.setHAnsi(fontName);
        fonts.setCs(fontName);
        fonts.setEastAsia(fontName);
        CTHpsMeasure sz = rPr.sizeOfSzArray() > 0 ? rPr.getSzArray(0) : rPr.addNewSz();
        sz.setVal(BigInteger.valueOf(19));
        CTHpsMeasure szCs = rPr.sizeOfSzCsArray() > 0 ? rPr.getSzCsArray(0) : rPr.addNewSzCs();
        szCs.setVal(BigInteger.valueOf(19));
        CTColor col = rPr.sizeOfColorArray() > 0 ? rPr.getColorArray(0) : rPr.addNewColor();
        col.setVal("0F172A");

        CTPPrDefault pPrDef = defs.isSetPPrDefault() ? defs.getPPrDefault() : defs.addNewPPrDefault();
        CTPPrGeneral pPr = pPrDef.isSetPPr() ? pPrDef.getPPr() : pPrDef.addNewPPr();
        CTSpacing sp = pPr.isSetSpacing() ? pPr.getSpacing() : pPr.addNewSpacing();
        sp.setBefore(BigInteger.ZERO);
        sp.setAfter(BigInteger.ZERO);
        sp.setLine(BigInteger.valueOf(264));
        sp.setLineRule(STLineSpacingRule.AUTO);
    }

    private static void configureHeaderAndFooter(
            XWPFDocument doc,
            CTSectPr sectPr,
            EvaluatedReport evaluated,
            PageGeometry geom,
            String fontName) {
        XWPFHeaderFooterPolicy policy = new XWPFHeaderFooterPolicy(doc, sectPr);
        EvaluatedReport.EvaluatedBand hdr = evaluated.resolvedHeader();
        if (hdr != null && hdr.visible()) {
            XWPFHeader header = policy.createHeader(XWPFHeaderFooterPolicy.DEFAULT);
            populateBandTable(header, hdr, geom, fontName, true);
        }

        EvaluatedReport.EvaluatedBand ftr = evaluated.resolvedFooter();
        if (ftr != null && ftr.visible()) {
            XWPFFooter footer = policy.createFooter(XWPFHeaderFooterPolicy.DEFAULT);
            populateBandTable(footer, ftr, geom, fontName, false);
        }
    }

    private static void populateBandTable(
            XWPFHeaderFooter container,
            EvaluatedReport.EvaluatedBand band,
            PageGeometry geom,
            String fontName,
            boolean isHeader) {
        XWPFParagraph initialEmpty = container.getParagraphArray(0);
        int usable = geom.usableWidthTwips();
        int leftW = (int) Math.round(usable * 0.34);
        int centerW = (int) Math.round(usable * 0.32);
        int rightW = usable - leftW - centerW;
        int[] widths = {leftW, centerW, rightW};

        XWPFTable tbl = container.createTable(1, 3);
        setTableLayoutFixed(tbl, widths);
        boolean hasCustomBg = band.backgroundColor() != null && !band.backgroundColor().isBlank();
        String bgHex = hasCustomBg ? stripHash(band.backgroundColor(), "F8FAFC") : null;
        String fgHex = (band.textColor() != null && !band.textColor().isBlank())
                ? stripHash(band.textColor(), "64748B")
                : "64748B";

        if (hasCustomBg) {
            setTableCellMargins(tbl, 80, 120, 80, 120);
            setTableBorders(tbl, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
        } else {
            setTableCellMargins(tbl, isHeader ? 20 : 60, 0, isHeader ? 60 : 20, 0);
            setBandHairlineBorders(tbl, isHeader);
        }

        XWPFTableRow row = tbl.getRow(0);
        setRowCantSplit(row);
        String[] texts = {band.leftText(), band.centerText(), band.rightText()};
        ParagraphAlignment[] aligns = {ParagraphAlignment.LEFT, ParagraphAlignment.CENTER, ParagraphAlignment.RIGHT};
        for (int c = 0; c < 3; c++) {
            XWPFTableCell cell = row.getCell(c);
            cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
            if (bgHex != null) {
                setCellShading(cell, bgHex);
            }
            XWPFParagraph p = cell.getParagraphArray(0);
            p.setAlignment(aligns[c]);
            setParagraphSpacing(p, 0, 0);
            appendTokenizedRuns(p, texts[c], fontName, fgHex);
        }
        if (initialEmpty != null) {
            container.removeParagraph(initialEmpty);
        }
    }

    private static void appendTokenizedRuns(
            XWPFParagraph p,
            String text,
            String fontName,
            String hexColor) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String remaining = text;
        while (!remaining.isEmpty()) {
            int pIdx = remaining.indexOf("{{page}}");
            int psIdx = remaining.indexOf("{{pages}}");
            int nextIdx = -1;
            boolean isPages = false;
            if (pIdx >= 0 && (psIdx < 0 || pIdx < psIdx)) {
                nextIdx = pIdx;
            } else if (psIdx >= 0) {
                nextIdx = psIdx;
                isPages = true;
            }
            if (nextIdx < 0) {
                addStyledRun(p, remaining, fontName, 8, hexColor, false, false);
                break;
            }
            if (nextIdx > 0) {
                addStyledRun(p, remaining.substring(0, nextIdx), fontName, 8, hexColor, false, false);
            }
            appendComplexField(p, isPages ? " NUMPAGES " : " PAGE ", fontName, hexColor);
            remaining = remaining.substring(nextIdx + (isPages ? "{{pages}}".length() : "{{page}}".length()));
        }
    }

    private static void appendComplexField(
            XWPFParagraph p,
            String instruction,
            String fontName,
            String hexColor) {
        XWPFRun beginRun = createStyledRun(p, fontName, 8, hexColor, false, false);
        CTFldChar beginChar = beginRun.getCTR().addNewFldChar();
        beginChar.setFldCharType(STFldCharType.BEGIN);

        XWPFRun instrRun = createStyledRun(p, fontName, 8, hexColor, false, false);
        CTText instrText = instrRun.getCTR().addNewInstrText();
        instrText.setStringValue(instruction);
        instrText.setSpace(SpaceAttribute.Space.PRESERVE);

        XWPFRun sepRun = createStyledRun(p, fontName, 8, hexColor, false, false);
        CTFldChar sepChar = sepRun.getCTR().addNewFldChar();
        sepChar.setFldCharType(STFldCharType.SEPARATE);

        // Styled fallback run so static viewers render clean typography before field evaluation
        addStyledRun(p, "1", fontName, 8, hexColor, false, false);

        XWPFRun endRun = createStyledRun(p, fontName, 8, hexColor, false, false);
        CTFldChar endChar = endRun.getCTR().addNewFldChar();
        endChar.setFldCharType(STFldCharType.END);
    }

    // ==================== Banded Grid Layout Rendering ====================

    private static void renderGridReportDocx(
            XWPFDocument doc,
            CTSectPr sectPr,
            EvaluatedGridReport grid,
            PageGeometry geom,
            String fontName,
            AtomicInteger drawingIdSeq) throws IOException, InvalidFormatException {
        XWPFHeaderFooterPolicy policy = new XWPFHeaderFooterPolicy(doc, sectPr);
        if (grid.pageHeader() != null && grid.pageHeader().visible() && !grid.pageHeader().cells().isEmpty()) {
            XWPFHeader header = policy.createHeader(XWPFHeaderFooterPolicy.DEFAULT);
            XWPFParagraph initial = header.getParagraphArray(0);
            populateGridBandTable(header.createTable(grid.pageHeader().rows().size(), grid.pageHeader().columns().size()),
                    grid.pageHeader(), null, geom, fontName, drawingIdSeq, true);
            if (initial != null) {
                header.removeParagraph(initial);
            }
        }
        if (grid.pageFooter() != null && grid.pageFooter().visible() && !grid.pageFooter().cells().isEmpty()) {
            XWPFFooter footer = policy.createFooter(XWPFHeaderFooterPolicy.DEFAULT);
            XWPFParagraph initial = footer.getParagraphArray(0);
            populateGridBandTable(footer.createTable(grid.pageFooter().rows().size(), grid.pageFooter().columns().size()),
                    grid.pageFooter(), null, geom, fontName, drawingIdSeq, true);
            if (initial != null) {
                footer.removeParagraph(initial);
            }
        }

        appendGridBandDocx(doc, grid.reportHeader(), null, geom, fontName, drawingIdSeq);
        if (!grid.groups().isEmpty()) {
            for (int i = 0; i < grid.groups().size(); i++) {
                appendGridGroupDocx(doc, grid.groups().get(i), i == 0, geom, fontName, drawingIdSeq);
            }
        } else {
            for (int i = 0; i < grid.bodyRows().size(); i++) {
                EvaluatedGridReport.EvaluatedGridBand rowBand = grid.bodyRows().get(i);
                String altBg = (i % 2 == 1 && rowBand.alternateRowColor() != null) ? rowBand.alternateRowColor() : null;
                appendGridBandDocx(doc, rowBand, altBg, geom, fontName, drawingIdSeq);
            }
        }
        appendGridBandDocx(doc, grid.reportFooter(), null, geom, fontName, drawingIdSeq);
    }

    private static void appendGridGroupDocx(
            XWPFDocument doc,
            EvaluatedGridReport.EvaluatedGridGroup group,
            boolean isFirst,
            PageGeometry geom,
            String fontName,
            AtomicInteger drawingIdSeq) throws IOException, InvalidFormatException {
        ReportGridBreakSection bs = group.breakSection();
        if (bs.isPageBreakBefore() && !isFirst) {
            XWPFParagraph br = doc.createParagraph();
            setParagraphSpacing(br, 0, 0);
            br.createRun().addBreak(BreakType.PAGE);
        }
        appendGridBandDocx(doc, group.header(), null, geom, fontName, drawingIdSeq);
        if (!group.subgroups().isEmpty()) {
            for (int i = 0; i < group.subgroups().size(); i++) {
                appendGridGroupDocx(doc, group.subgroups().get(i), i == 0, geom, fontName, drawingIdSeq);
            }
        } else {
            for (int i = 0; i < group.bodyRows().size(); i++) {
                EvaluatedGridReport.EvaluatedGridBand rowBand = group.bodyRows().get(i);
                String altBg = (i % 2 == 1 && rowBand.alternateRowColor() != null) ? rowBand.alternateRowColor() : null;
                appendGridBandDocx(doc, rowBand, altBg, geom, fontName, drawingIdSeq);
            }
        }
        appendGridBandDocx(doc, group.footer(), null, geom, fontName, drawingIdSeq);
        if (bs.isPageBreakAfter()) {
            XWPFParagraph br = doc.createParagraph();
            setParagraphSpacing(br, 0, 0);
            br.createRun().addBreak(BreakType.PAGE);
        }
    }

    private static void appendGridBandDocx(
            XWPFDocument doc,
            EvaluatedGridReport.EvaluatedGridBand band,
            String rowBgOverride,
            PageGeometry geom,
            String fontName,
            AtomicInteger drawingIdSeq) throws IOException, InvalidFormatException {
        if (band == null || !band.visible() || band.columns().isEmpty() || band.rows().isEmpty()) {
            return;
        }
        if (band.pageBreakBefore()) {
            XWPFParagraph br = doc.createParagraph();
            setParagraphSpacing(br, 0, 0);
            br.createRun().addBreak(BreakType.PAGE);
        }
        XWPFTable tbl = doc.createTable(band.rows().size(), band.columns().size());
        populateGridBandTable(tbl, band, rowBgOverride, geom, fontName, drawingIdSeq, false);
        if (band.pageBreakAfter()) {
            XWPFParagraph br = doc.createParagraph();
            setParagraphSpacing(br, 0, 0);
            br.createRun().addBreak(BreakType.PAGE);
        }
    }

    private static void populateGridBandTable(
            XWPFTable tbl,
            EvaluatedGridReport.EvaluatedGridBand band,
            String rowBgOverride,
            PageGeometry geom,
            String fontName,
            AtomicInteger drawingIdSeq,
            boolean tokenizePageFields) throws IOException, InvalidFormatException {
        int colCount = band.columns().size();
        int rowCount = band.rows().size();
        double[] pcts = ReportHtmlExporter.computeGridColumnPercentages(band.columns());
        int[] colWidths = new int[colCount];
        int allocated = 0;
        for (int c = 0; c < colCount; c++) {
            if (c == colCount - 1) {
                colWidths[c] = Math.max(240, geom.usableWidthTwips() - allocated);
            } else {
                colWidths[c] = Math.max(240, (int) Math.round((pcts[c] / 100.0) * geom.usableWidthTwips()));
                allocated += colWidths[c];
            }
        }

        EvaluatedGridReport.EvaluatedGridCell[][] owners = new EvaluatedGridReport.EvaluatedGridCell[rowCount][colCount];
        boolean[][] isVertCont = new boolean[rowCount][colCount];
        for (EvaluatedGridReport.EvaluatedGridCell cell : band.cells()) {
            if (cell.row() >= rowCount || cell.column() >= colCount) {
                continue;
            }
            int rs = Math.clamp(cell.rowSpan(), 1, rowCount - cell.row());
            int cs = Math.clamp(cell.colSpan(), 1, colCount - cell.column());
            for (int rr = cell.row(); rr < cell.row() + rs; rr++) {
                for (int cc = cell.column(); cc < cell.column() + cs; cc++) {
                    owners[rr][cc] = cell;
                    isVertCont[rr][cc] = rr > cell.row();
                }
            }
        }

        setTableBorders(tbl, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
        setTableCellMargins(tbl, 40, 60, 40, 60);
        String defaultBorderHex = stripHash(band.borderColor(), "CBD5E1");
        String defaultBandBg = stripHash(rowBgOverride != null ? rowBgOverride : band.backgroundColor(), null);

        record GridSlot(EvaluatedGridReport.EvaluatedGridCell cell, int startCol, int colSpan, boolean vRestart, boolean vCont) {
        }

        for (int r = 0; r < rowCount; r++) {
            List<GridSlot> slots = new ArrayList<>();
            int c = 0;
            while (c < colCount) {
                EvaluatedGridReport.EvaluatedGridCell owner = owners[r][c];
                if (owner != null) {
                    int cs = Math.clamp(owner.colSpan(), 1, colCount - owner.column());
                    int rs = Math.clamp(owner.rowSpan(), 1, rowCount - owner.row());
                    boolean vCont = isVertCont[r][c];
                    boolean vRestart = !vCont && rs > 1;
                    slots.add(new GridSlot(owner, c, cs, vRestart, vCont));
                    c += cs;
                } else {
                    slots.add(new GridSlot(null, c, 1, false, false));
                    c += 1;
                }
            }

            XWPFTableRow tr = tbl.getRow(r);
            if (band.keepTogether()) {
                setRowCantSplit(tr);
            }
            while (tr.getTableCells().size() > slots.size()) {
                tr.removeCell(tr.getTableCells().size() - 1);
            }
            for (int i = 0; i < slots.size(); i++) {
                GridSlot slot = slots.get(i);
                XWPFTableCell tc = tr.getCell(i);
                CTTcPr tcPr = getOrCreateTcPr(tc);
                if (slot.colSpan() > 1) {
                    CTDecimalNumber gs = tcPr.isSetGridSpan() ? tcPr.getGridSpan() : tcPr.addNewGridSpan();
                    gs.setVal(BigInteger.valueOf(slot.colSpan()));
                }
                if (slot.vRestart() || slot.vCont()) {
                    CTVMerge vm = tcPr.isSetVMerge() ? tcPr.getVMerge() : tcPr.addNewVMerge();
                    vm.setVal(slot.vRestart() ? STMerge.RESTART : STMerge.CONTINUE);
                }

                EvaluatedGridReport.EvaluatedGridCell cell = slot.cell();
                String bgHex = cell != null && cell.backgroundColor() != null && !cell.backgroundColor().isBlank()
                        ? stripHash(cell.backgroundColor(), null)
                        : defaultBandBg;
                if (bgHex != null && !bgHex.isBlank()) {
                    setCellShading(tc, bgHex);
                }
                applyGridCellBorders(tc, cell, band.showGridLines(), defaultBorderHex);

                if (cell != null) {
                    int padTwips = (cell.paddingPx() != null ? cell.paddingPx() : 4) * 15;
                    setCellMargins(tc, padTwips, padTwips, padTwips, padTwips);
                    tc.setVerticalAlignment(switch (cell.verticalAlign() == null ? "MIDDLE" : cell.verticalAlign().toUpperCase(Locale.ROOT)) {
                        case "TOP" -> XWPFTableCell.XWPFVertAlign.TOP;
                        case "BOTTOM" -> XWPFTableCell.XWPFVertAlign.BOTTOM;
                        default -> XWPFTableCell.XWPFVertAlign.CENTER;
                    });
                }

                XWPFParagraph p = tc.getParagraphArray(0);
                setParagraphSpacing(p, 0, 0);
                if (cell == null || slot.vCont()) {
                    continue;
                }
                p.setAlignment(toParagraphAlignment(cell.align()));
                int fontSize = cell.fontSizePt() != null ? cell.fontSizePt() : 9;
                String fgHex = stripHash(cell.textColor(), "0F172A");
                boolean bold = "BOLD".equalsIgnoreCase(cell.fontWeight()) || "SEMIBOLD".equalsIgnoreCase(cell.fontWeight());
                boolean italic = "ITALIC".equalsIgnoreCase(cell.fontStyle());

                String formattedVal = cell.formattedValue() == null ? "" : cell.formattedValue();
                switch (cell.cellType()) {
                    case LABEL, PAGE_NUMBER -> {
                        String text = cell.rawText() != null ? cell.rawText() : formattedVal;
                        if (tokenizePageFields && (text.contains("{{page}}") || text.contains("{{pages}}"))) {
                            appendTokenizedRuns(p, text, fontName, fgHex);
                        } else {
                            addStyledRun(p, text, fontName, fontSize, fgHex, bold, italic);
                        }
                    }
                    case FIELD, EXPRESSION -> addStyledRun(p, formattedVal, fontName, fontSize, fgHex, bold, italic);
                    case AGGREGATE -> {
                        if (cell.label() != null && !cell.label().isBlank()) {
                            addStyledRun(p, cell.label().toUpperCase(Locale.ROOT), fontName, Math.max(7, fontSize - 2), "64748B", true, false);
                            XWPFParagraph vp = tc.addParagraph();
                            vp.setAlignment(toParagraphAlignment(cell.align()));
                            setParagraphSpacing(vp, 0, 0);
                            addStyledRun(vp, formattedVal, fontName, fontSize, fgHex, true, italic);
                        } else {
                            addStyledRun(p, formattedVal, fontName, fontSize, fgHex, bold, italic);
                        }
                    }
                    case CHART -> {
                        if (cell.chart() != null) {
                            int spanTwips = 0;
                            for (int k = 0; k < slot.colSpan() && (slot.startCol() + k) < colWidths.length; k++) {
                                spanTwips += colWidths[slot.startCol() + k];
                            }
                            double maxWPts = Math.max(90.0, (spanTwips / 20.0) - 12.0);
                            double maxHPts = Math.max(120.0, geom.usableHeightPts() * 0.36);
                            embedChartInCell(tc, cell.chart(), maxWPts, maxHPts, drawingIdSeq);
                        }
                    }
                    case DIVIDER -> setParagraphBottomBorder(p, defaultBorderHex, 6, 1);
                    case IMAGE -> {
                        if (cell.label() != null) {
                            addStyledRun(p, cell.label(), fontName, fontSize, fgHex, bold, italic);
                        }
                    }
                    case EMPTY -> { }
                }
            }
        }
        setTableLayoutFixed(tbl, colWidths);
    }

    private static void applyGridCellBorders(
            XWPFTableCell tc,
            EvaluatedGridReport.EvaluatedGridCell cell,
            boolean showGridLines,
            String defaultBorderHex) {
        String bStyle = cell == null ? "INHERIT" : (cell.borderStyle() == null ? "INHERIT" : cell.borderStyle().toUpperCase(Locale.ROOT));
        String bHex = stripHash(cell != null ? cell.borderColor() : null, defaultBorderHex);
        switch (bStyle) {
            case "ALL", "BOX" -> setCellBorders(tc,
                    STBorder.SINGLE, bHex, 4, STBorder.SINGLE, bHex, 4,
                    STBorder.SINGLE, bHex, 4, STBorder.SINGLE, bHex, 4);
            case "TOP" -> setCellBorders(tc,
                    STBorder.SINGLE, bHex, 4, STBorder.NONE, bHex, 0,
                    STBorder.NONE, bHex, 0, STBorder.NONE, bHex, 0);
            case "BOTTOM" -> setCellBorders(tc,
                    STBorder.NONE, bHex, 0, STBorder.NONE, bHex, 0,
                    STBorder.SINGLE, bHex, 6, STBorder.NONE, bHex, 0);
            case "TOP_BOTTOM" -> setCellBorders(tc,
                    STBorder.SINGLE, bHex, 6, STBorder.NONE, bHex, 0,
                    STBorder.SINGLE, bHex, 6, STBorder.NONE, bHex, 0);
            case "NONE" -> setCellBorders(tc,
                    STBorder.NONE, bHex, 0, STBorder.NONE, bHex, 0,
                    STBorder.NONE, bHex, 0, STBorder.NONE, bHex, 0);
            default -> {
                if (showGridLines) {
                    setCellBorders(tc,
                            STBorder.SINGLE, bHex, 4, STBorder.SINGLE, bHex, 4,
                            STBorder.SINGLE, bHex, 4, STBorder.SINGLE, bHex, 4);
                } else {
                    setCellBorders(tc,
                            STBorder.NONE, bHex, 0, STBorder.NONE, bHex, 0,
                            STBorder.NONE, bHex, 0, STBorder.NONE, bHex, 0);
                }
            }
        }
    }

    // ==================== Report Sections ====================

    private static void appendSection(
            XWPFDocument doc,
            EvaluatedReport evaluated,
            EvaluatedReport.EvaluatedSection evalSec,
            ReportPageSetup ps,
            PageGeometry geom,
            String accentHex,
            String fontName,
            AtomicInteger drawingIdSeq) throws IOException, InvalidFormatException {
        ReportSection sec = evalSec.section();
        if (sec.isPageBreakBefore() || sec.sectionType() == ReportSectionType.PAGE_BREAK) {
            XWPFParagraph br = doc.createParagraph();
            setParagraphSpacing(br, 0, 0);
            br.createRun().addBreak(BreakType.PAGE);
            if (sec.sectionType() == ReportSectionType.PAGE_BREAK) {
                return;
            }
        }
        if (sec.sectionType() == ReportSectionType.DIVIDER) {
            XWPFParagraph hr = doc.createParagraph();
            setParagraphSpacing(hr, 100, 120);
            setParagraphBottomBorder(hr, "CBD5E1", 6, 1);
            return;
        }

        switch (sec.sectionType()) {
            case TITLE_BANNER -> appendTitleBanner(doc, evaluated, evalSec, ps, geom, accentHex, fontName);
            case KPI_SUMMARY_BAR -> {
                appendSectionTitle(doc, evalSec, accentHex, fontName);
                appendKpiTable(doc, evalSec.metrics(), geom, accentHex, fontName);
            }
            case RICH_TEXT -> {
                appendSectionTitle(doc, evalSec, accentHex, fontName);
                appendRichTextCallout(doc, evalSec.resolvedContentMarkdown(), geom, accentHex, fontName);
            }
            case DETAIL_TABLE -> {
                appendSectionTitle(doc, evalSec, accentHex, fontName);
                appendDetailGroups(doc, evaluated, geom, accentHex, fontName);
            }
            case SUMMARY_TABLE, SUB_DATASET_TABLE -> {
                appendSectionTitle(doc, evalSec, accentHex, fontName);
                appendDataTable(doc, evalSec.columns(), evalSec.rows(), evalSec.formattedSummaryTotals(),
                        sec.sectionType() == ReportSectionType.SUMMARY_TABLE ? "Summary Total" : "Section Total",
                        geom, fontName);
            }
            case CHART -> {
                appendSectionTitle(doc, evalSec, accentHex, fontName);
                appendCharts(doc, evalSec.charts(), geom, drawingIdSeq);
            }
            default -> { }
        }

        if (sec.isPageBreakAfter()) {
            XWPFParagraph br = doc.createParagraph();
            setParagraphSpacing(br, 0, 0);
            br.createRun().addBreak(BreakType.PAGE);
        }
    }

    private static void appendTitleBanner(
            XWPFDocument doc,
            EvaluatedReport evaluated,
            EvaluatedReport.EvaluatedSection evalSec,
            ReportPageSetup ps,
            PageGeometry geom,
            String accentHex,
            String fontName) {
        String theme = ps.effectiveTheme();
        String bannerBg = switch (theme) {
            case "MODERN" -> "0F766E";
            case "CLASSIC" -> "1E293B";
            case "MINIMAL" -> "F1F5F9";
            case "SLATE" -> "312E81";
            default -> accentHex;
        };
        boolean isMinimal = "MINIMAL".equals(theme);
        String titleFg = isMinimal ? "0F172A" : "FFFFFF";
        String subFg = isMinimal ? "475569" : "E2E8F0";
        String descFg = isMinimal ? "334155" : "F8FAFC";

        String title = evalSec.resolvedTitle() != null ? evalSec.resolvedTitle() : evaluated.report().title();
        String sub = evalSec.resolvedSubtitle() != null ? evalSec.resolvedSubtitle() : evaluated.report().subtitle();
        String desc = evaluated.report().description();

        XWPFTable banner = doc.createTable(1, 1);
        setTableLayoutFixed(banner, new int[]{geom.usableWidthTwips()});
        setTableCellMargins(banner, 200, 260, 200, 260);
        if (isMinimal) {
            setTableBorders(banner, STBorder.SINGLE, "CBD5E1", 6, STBorder.NONE, "CBD5E1", 0);
        } else {
            setTableBorders(banner, STBorder.NONE, bannerBg, 0, STBorder.NONE, bannerBg, 0);
        }

        XWPFTableRow row = banner.getRow(0);
        setRowCantSplit(row);
        XWPFTableCell cell = row.getCell(0);
        setCellShading(cell, bannerBg);

        XWPFParagraph p = cell.getParagraphArray(0);
        setParagraphSpacing(p, 0, (sub != null && !sub.isBlank()) || (desc != null && !desc.isBlank()) ? 60 : 0);
        addStyledRun(p, title, fontName, 18, titleFg, true, false);

        if (sub != null && !sub.isBlank()) {
            XWPFParagraph sp = cell.addParagraph();
            setParagraphSpacing(sp, 0, (desc != null && !desc.isBlank()) ? 70 : 0);
            addStyledRun(sp, sub, fontName, 11, subFg, false, false);
        }
        if (desc != null && !desc.isBlank()) {
            XWPFParagraph dp = cell.addParagraph();
            setParagraphSpacing(dp, 0, 0);
            addStyledRun(dp, desc, fontName, 9, descFg, false, false);
        }
        addSpacerParagraph(doc, 140);
    }

    private static void appendSectionTitle(
            XWPFDocument doc,
            EvaluatedReport.EvaluatedSection evalSec,
            String accentHex,
            String fontName) {
        if (evalSec.resolvedTitle() == null || evalSec.resolvedTitle().isBlank()) {
            return;
        }
        boolean hasSubtitle = evalSec.resolvedSubtitle() != null && !evalSec.resolvedSubtitle().isBlank();
        XWPFParagraph p = doc.createParagraph();
        setParagraphSpacing(p, 160, hasSubtitle ? 30 : 80);
        p.setKeepNext(true);
        if (!hasSubtitle) {
            setParagraphBottomBorder(p, accentHex, 12, 4);
        }
        addStyledRun(p, evalSec.resolvedTitle(), fontName, 12, "0F172A", true, false);

        if (hasSubtitle) {
            XWPFParagraph sp = doc.createParagraph();
            setParagraphSpacing(sp, 0, 80);
            sp.setKeepNext(true);
            setParagraphBottomBorder(sp, accentHex, 12, 4);
            addStyledRun(sp, evalSec.resolvedSubtitle(), fontName, 9, "64748B", false, false);
        }
    }

    private static void appendKpiTable(
            XWPFDocument doc,
            List<EvaluatedReport.EvaluatedMetric> metrics,
            PageGeometry geom,
            String accentHex,
            String fontName) {
        if (metrics == null || metrics.isEmpty()) {
            return;
        }
        int cardsPerRow = Math.min(4, metrics.size());
        int gapTwips = cardsPerRow > 1 ? 140 : 0;
        int totalCardW = geom.usableWidthTwips() - (cardsPerRow - 1) * gapTwips;
        int[] cardWidths = distributeEqualWidths(totalCardW, cardsPerRow);

        int tableCols = cardsPerRow * 2 - 1;
        int[] allWidths = new int[tableCols];
        for (int c = 0; c < cardsPerRow; c++) {
            allWidths[c * 2] = cardWidths[c];
            if (c < cardsPerRow - 1) {
                allWidths[c * 2 + 1] = gapTwips;
            }
        }

        int rowCount = (int) Math.ceil((double) metrics.size() / cardsPerRow);
        for (int r = 0; r < rowCount; r++) {
            XWPFTable tbl = doc.createTable(1, tableCols);
            setTableLayoutFixed(tbl, allWidths);
            setTableBorders(tbl, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
            setTableCellMargins(tbl, 0, 0, 0, 0);

            XWPFTableRow tr = tbl.getRow(0);
            setRowCantSplit(tr);
            for (int c = 0; c < cardsPerRow; c++) {
                if (c > 0) {
                    XWPFTableCell gapCell = tr.getCell(c * 2 - 1);
                    setCellBorders(gapCell, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0,
                            STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
                    setParagraphSpacing(gapCell.getParagraphArray(0), 0, 0);
                }
                int idx = r * cardsPerRow + c;
                XWPFTableCell cell = tr.getCell(c * 2);
                if (idx < metrics.size()) {
                    EvaluatedReport.EvaluatedMetric m = metrics.get(idx);
                    String cardAccent = m.accentColor() != null && !m.accentColor().isBlank()
                            ? stripHash(m.accentColor(), accentHex)
                            : accentHex;
                    setCellShading(cell, "F8FAFC");
                    setCellMargins(cell, 110, 150, 110, 150);
                    setCellBorders(cell,
                            STBorder.SINGLE, cardAccent, 18,
                            STBorder.SINGLE, "CBD5E1", 4,
                            STBorder.SINGLE, "CBD5E1", 4,
                            STBorder.SINGLE, "CBD5E1", 4);

                    XWPFParagraph lp = cell.getParagraphArray(0);
                    setParagraphSpacing(lp, 0, 40);
                    addStyledRun(lp, m.label().toUpperCase(Locale.ROOT), fontName, 8, "64748B", true, false);
                    XWPFParagraph vp = cell.addParagraph();
                    setParagraphSpacing(vp, 0, 0);
                    addStyledRun(vp, m.formattedValue(), fontName, 14, "0F172A", true, false);
                } else {
                    setCellBorders(cell, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0,
                            STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
                    setParagraphSpacing(cell.getParagraphArray(0), 0, 0);
                }
            }
            addSpacerParagraph(doc, 100);
        }
    }

    private static void appendRichTextCallout(
            XWPFDocument doc,
            String markdown,
            PageGeometry geom,
            String accentHex,
            String fontName) {
        if (markdown == null || markdown.isBlank()) {
            return;
        }
        List<ReportExpressionEvaluator.MarkdownBlock> blocks = ReportExpressionEvaluator.parseMarkdownBlocks(markdown);
        if (blocks.isEmpty()) {
            return;
        }

        XWPFTable callout = doc.createTable(1, 1);
        setTableLayoutFixed(callout, new int[]{geom.usableWidthTwips()});
        setTableCellMargins(callout, 120, 180, 120, 180);
        setTableBorders(callout, STBorder.NONE, "F8FAFC", 0, STBorder.NONE, "F8FAFC", 0);

        XWPFTableRow row = callout.getRow(0);
        if (blocks.size() <= 12) {
            setRowCantSplit(row);
        }
        XWPFTableCell cell = row.getCell(0);
        setCellShading(cell, "F8FAFC");
        setCellBorders(cell,
                STBorder.NONE, "F8FAFC", 0,
                STBorder.NONE, "F8FAFC", 0,
                STBorder.NONE, "F8FAFC", 0,
                STBorder.SINGLE, accentHex, 20);

        int numberedCounter = 0;
        for (int i = 0; i < blocks.size(); i++) {
            ReportExpressionEvaluator.MarkdownBlock block = blocks.get(i);
            XWPFParagraph p = i == 0 ? cell.getParagraphArray(0) : cell.addParagraph();
            boolean isLast = (i == blocks.size() - 1);
            setParagraphSpacing(p, 0, isLast ? 0 : 60);

            if (!"numbered".equals(block.kind())) {
                numberedCounter = 0;
            }
            switch (block.kind()) {
                case "heading" -> {
                    int size = Math.max(10, 14 - block.level());
                    appendFormattedMarkdownRuns(p, block.text(), fontName, size, "0F172A", true, false);
                }
                case "quote" -> {
                    p.setIndentationLeft(260);
                    appendFormattedMarkdownRuns(p, block.text(), fontName, 9, "334155", false, true);
                }
                case "bullet" -> {
                    p.setIndentationLeft(260);
                    p.setFirstLineIndent(-160);
                    addStyledRun(p, "•  ", fontName, 9, accentHex, true, false);
                    appendFormattedMarkdownRuns(p, block.text(), fontName, 9, "1E293B", false, false);
                }
                case "numbered" -> {
                    numberedCounter++;
                    p.setIndentationLeft(300);
                    p.setFirstLineIndent(-200);
                    addStyledRun(p, numberedCounter + ". ", fontName, 9, accentHex, true, false);
                    appendFormattedMarkdownRuns(p, block.text(), fontName, 9, "1E293B", false, false);
                }
                case "hr" -> setParagraphBottomBorder(p, "CBD5E1", 4, 2);
                default -> appendFormattedMarkdownRuns(p, block.text(), fontName, 9, "1E293B", false, false);
            }
        }
        addSpacerParagraph(doc, 120);
    }

    private static void appendFormattedMarkdownRuns(
            XWPFParagraph p,
            String rawText,
            String fontName,
            int sizePt,
            String hexColor,
            boolean baseBold,
            boolean baseItalic) {
        if (rawText == null || rawText.isEmpty()) {
            return;
        }
        int pos = 0;
        int len = rawText.length();
        StringBuilder plain = new StringBuilder();
        while (pos < len) {
            if (pos + 1 < len && rawText.charAt(pos) == '*' && rawText.charAt(pos + 1) == '*') {
                int close = rawText.indexOf("**", pos + 2);
                if (close > pos + 2) {
                    flushPlainRun(p, plain, fontName, sizePt, hexColor, baseBold, baseItalic);
                    addStyledRun(p, rawText.substring(pos + 2, close), fontName, sizePt, hexColor, true, baseItalic);
                    pos = close + 2;
                    continue;
                }
            }
            if (rawText.charAt(pos) == '*') {
                int close = rawText.indexOf('*', pos + 1);
                if (close > pos + 1) {
                    flushPlainRun(p, plain, fontName, sizePt, hexColor, baseBold, baseItalic);
                    addStyledRun(p, rawText.substring(pos + 1, close), fontName, sizePt, hexColor, baseBold, true);
                    pos = close + 1;
                    continue;
                }
            }
            if (rawText.charAt(pos) == '`') {
                int close = rawText.indexOf('`', pos + 1);
                if (close > pos + 1) {
                    flushPlainRun(p, plain, fontName, sizePt, hexColor, baseBold, baseItalic);
                    addStyledRun(p, rawText.substring(pos + 1, close), MONO_FONT, Math.max(8, sizePt - 1),
                            "0F172A", true, false);
                    pos = close + 1;
                    continue;
                }
            }
            plain.append(rawText.charAt(pos));
            pos++;
        }
        flushPlainRun(p, plain, fontName, sizePt, hexColor, baseBold, baseItalic);
    }

    private static void flushPlainRun(
            XWPFParagraph p,
            StringBuilder plain,
            String fontName,
            int sizePt,
            String hexColor,
            boolean bold,
            boolean italic) {
        if (!plain.isEmpty()) {
            addStyledRun(p, plain.toString(), fontName, sizePt, hexColor, bold, italic);
            plain.setLength(0);
        }
    }

    // ==================== Detail & Grouped Tables ====================

    private static void appendDetailGroups(
            XWPFDocument doc,
            EvaluatedReport evaluated,
            PageGeometry geom,
            String accentHex,
            String fontName) {
        List<ReportColumn> visibleCols = evaluated.columns().stream().filter(ReportColumn::isVisible).toList();
        if (visibleCols.isEmpty() || evaluated.flatRows().isEmpty()) {
            XWPFParagraph empty = doc.createParagraph();
            setParagraphSpacing(empty, 40, 80);
            addStyledRun(empty, "No matching records.", fontName, 9, "64748B", false, true);
            return;
        }
        if (evaluated.groups().isEmpty()) {
            appendDataTable(doc, visibleCols, evaluated.flatRows(),
                    evaluated.summaryBar() != null ? evaluated.summaryBar().formattedColumnAggregates() : Map.of(),
                    evaluated.summaryBar() != null ? evaluated.summaryBar().label() : "Totals",
                    geom, fontName);
            return;
        }
        for (int i = 0; i < evaluated.groups().size(); i++) {
            appendGroupRecursive(doc, evaluated.groups().get(i), visibleCols, i == 0, geom, accentHex, fontName);
        }
    }

    private static void appendGroupRecursive(
            XWPFDocument doc,
            EvaluatedReport.EvaluatedGroup group,
            List<ReportColumn> visibleCols,
            boolean isFirstGroup,
            PageGeometry geom,
            String accentHex,
            String fontName) {
        ReportBreakpoint bp = group.breakpoint();
        if (bp.isPageBreakBefore() && !isFirstGroup) {
            XWPFParagraph br = doc.createParagraph();
            setParagraphSpacing(br, 0, 0);
            br.createRun().addBreak(BreakType.PAGE);
        }
        if (bp.isShowGroupHeader()) {
            String fillHex = bp.backgroundColor() != null && !bp.backgroundColor().isBlank()
                    ? stripHash(bp.backgroundColor(), "E2E8F0")
                    : (group.level() > 1 ? "EEF2F7" : "E2E8F0");
            boolean hasMetrics = !group.metrics().isEmpty();
            int usable = geom.usableWidthTwips();
            int[] widths = hasMetrics ? new int[]{(int) Math.round(usable * 0.52), usable - (int) Math.round(usable * 0.52)}
                    : new int[]{usable};

            XWPFTable gh = doc.createTable(1, widths.length);
            setTableLayoutFixed(gh, widths);
            setTableCellMargins(gh, 80, 140, 80, 140);
            setTableBorders(gh, STBorder.NONE, fillHex, 0, STBorder.NONE, fillHex, 0);

            XWPFTableRow row = gh.getRow(0);
            setRowCantSplit(row);
            XWPFTableCell leftCell = row.getCell(0);
            setCellShading(leftCell, fillHex);
            leftCell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
            setCellBorders(leftCell,
                    STBorder.NONE, fillHex, 0,
                    STBorder.NONE, fillHex, 0,
                    STBorder.NONE, fillHex, 0,
                    STBorder.SINGLE, accentHex, 24);
            XWPFParagraph gp = leftCell.getParagraphArray(0);
            setParagraphSpacing(gp, 0, 0);
            gp.setKeepNext(true);
            addStyledRun(gp, group.headerText(), fontName, 10, "0F172A", true, false);

            if (hasMetrics) {
                XWPFTableCell rightCell = row.getCell(1);
                setCellShading(rightCell, fillHex);
                rightCell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
                setCellBorders(rightCell, STBorder.NONE, fillHex, 0, STBorder.NONE, fillHex, 0,
                        STBorder.NONE, fillHex, 0, STBorder.NONE, fillHex, 0);
                XWPFParagraph mp = rightCell.getParagraphArray(0);
                mp.setAlignment(ParagraphAlignment.RIGHT);
                setParagraphSpacing(mp, 0, 0);
                mp.setKeepNext(true);
                for (int i = 0; i < group.metrics().size(); i++) {
                    if (i > 0) {
                        addStyledRun(mp, " · ", fontName, 9, "334155", false, false);
                    }
                    EvaluatedReport.EvaluatedMetric m = group.metrics().get(i);
                    addStyledRun(mp, m.label() + ": ", fontName, 9, "334155", false, false);
                    addStyledRun(mp, m.formattedValue(), fontName, 9, "0F172A", true, false);
                }
            }
            addSpacerParagraph(doc, 60);
        }

        if (!group.subgroups().isEmpty()) {
            for (int i = 0; i < group.subgroups().size(); i++) {
                appendGroupRecursive(doc, group.subgroups().get(i), visibleCols, i == 0, geom, accentHex, fontName);
            }
        } else if (!bp.isHideDetailRows()) {
            appendDataTable(doc, visibleCols, group.rows(), Map.of(), null, geom, fontName);
        }

        if (bp.isShowSubtotalBar()) {
            XWPFTable sub = doc.createTable(1, 1);
            setTableLayoutFixed(sub, new int[]{geom.usableWidthTwips()});
            setTableCellMargins(sub, 80, 140, 80, 140);
            setTableBorders(sub, STBorder.NONE, "F1F5F9", 0, STBorder.NONE, "F1F5F9", 0);

            XWPFTableRow row = sub.getRow(0);
            setRowCantSplit(row);
            XWPFTableCell cell = row.getCell(0);
            setCellShading(cell, "F1F5F9");
            setCellBorders(cell,
                    STBorder.SINGLE, "94A3B8", 6,
                    STBorder.NONE, "F1F5F9", 0,
                    STBorder.SINGLE, "94A3B8", 12,
                    STBorder.NONE, "F1F5F9", 0);

            XWPFParagraph lp = cell.getParagraphArray(0);
            setParagraphSpacing(lp, 0, 30);
            addStyledRun(lp, group.subtotalLabel(), fontName, 9, "0F172A", true, false);

            XWPFParagraph vp = cell.addParagraph();
            setParagraphSpacing(vp, 0, 0);
            addStyledRun(vp, "Rows: ", fontName, 8, "475569", false, false);
            addStyledRun(vp, String.valueOf(group.rowCount()), fontName, 8, "0F172A", true, false);
            for (EvaluatedReport.EvaluatedMetric m : group.metrics()) {
                addStyledRun(vp, "   |   " + m.label() + ": ", fontName, 8, "475569", false, false);
                addStyledRun(vp, m.formattedValue(), fontName, 8, "0F172A", true, false);
            }
            for (ReportColumn col : visibleCols) {
                if (col.effectiveAggregate() != ReportAggregateType.NONE) {
                    String formatted = group.formattedColumnAggregates().get(col.fieldName());
                    if (formatted != null) {
                        addStyledRun(vp, "   |   " + col.label() + ": ", fontName, 8, "475569", false, false);
                        addStyledRun(vp, formatted, fontName, 8, "0F172A", true, false);
                    }
                }
            }
            addSpacerParagraph(doc, 100);
        }

        if (bp.isPageBreakAfter()) {
            XWPFParagraph br = doc.createParagraph();
            setParagraphSpacing(br, 0, 0);
            br.createRun().addBreak(BreakType.PAGE);
        }
    }

    private static void appendDataTable(
            XWPFDocument doc,
            List<ReportColumn> columns,
            List<Map<String, Object>> rows,
            Map<String, String> columnTotals,
            String totalLabel,
            PageGeometry geom,
            String fontName) {
        List<ReportColumn> visibleCols = columns.stream().filter(ReportColumn::isVisible).toList();
        if (visibleCols.isEmpty()) {
            return;
        }
        int[] colWidths = computeColumnWidthsTwips(visibleCols, rows, geom.usableWidthTwips());
        boolean hasTotals = columnTotals != null && !columnTotals.isEmpty()
                && visibleCols.stream().anyMatch(c -> columnTotals.containsKey(c.fieldName()));
        int rowCount = 1 + rows.size() + (hasTotals ? 1 : 0);

        XWPFTable tbl = doc.createTable(rowCount, visibleCols.size());
        setTableLayoutFixed(tbl, colWidths);
        setTableCellMargins(tbl, 75, 100, 75, 100);
        setTableBorders(tbl, STBorder.SINGLE, "CBD5E1", 4, STBorder.SINGLE, "E2E8F0", 4);

        // Header row (repeats across page breaks)
        XWPFTableRow headerRow = tbl.getRow(0);
        setRowHeader(headerRow);
        setRowCantSplit(headerRow);
        for (int c = 0; c < visibleCols.size(); c++) {
            ReportColumn col = visibleCols.get(c);
            XWPFTableCell cell = headerRow.getCell(c);
            setCellShading(cell, "1E293B");
            setCellBorders(cell,
                    STBorder.SINGLE, "334155", 4,
                    STBorder.SINGLE, "334155", 4,
                    STBorder.SINGLE, "334155", 4,
                    STBorder.SINGLE, "334155", 4);
            cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
            XWPFParagraph p = cell.getParagraphArray(0);
            p.setAlignment(toParagraphAlignment(col.effectiveAlign()));
            setParagraphSpacing(p, 0, 0);
            addStyledRun(p, col.label(), fontName, 8, "FFFFFF", true, false);
        }

        // Data rows
        for (int r = 0; r < rows.size(); r++) {
            Map<String, Object> row = rows.get(r);
            XWPFTableRow tr = tbl.getRow(r + 1);
            setRowCantSplit(tr);
            String bg = (r % 2 == 1) ? "F8FAFC" : "FFFFFF";
            for (int c = 0; c < visibleCols.size(); c++) {
                ReportColumn col = visibleCols.get(c);
                XWPFTableCell cell = tr.getCell(c);
                setCellShading(cell, bg);
                cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
                Object val = ReportExpressionEvaluator.resolveFieldValue(row, col.fieldName());
                String formatted = ReportExpressionEvaluator.formatValue(
                        val, col.effectiveFormat(), col.currencySymbol(), col.decimals());
                XWPFParagraph p = cell.getParagraphArray(0);
                p.setAlignment(toParagraphAlignment(col.effectiveAlign()));
                setParagraphSpacing(p, 0, 0);
                addStyledRun(p, formatted, fontName, 8, "0F172A", false, false);
            }
        }

        if (hasTotals) {
            XWPFTableRow totalRow = tbl.getRow(rowCount - 1);
            setRowCantSplit(totalRow);
            for (int c = 0; c < visibleCols.size(); c++) {
                ReportColumn col = visibleCols.get(c);
                XWPFTableCell cell = totalRow.getCell(c);
                setCellShading(cell, "E2E8F0");
                setCellBorders(cell,
                        STBorder.SINGLE, "475569", 12,
                        STBorder.SINGLE, "E2E8F0", 4,
                        STBorder.SINGLE, "CBD5E1", 4,
                        STBorder.SINGLE, "E2E8F0", 4);
                cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
                String text = columnTotals.get(col.fieldName());
                if (text == null && c == 0) {
                    text = (totalLabel == null || totalLabel.isBlank()) ? "Total" : totalLabel;
                }
                XWPFParagraph p = cell.getParagraphArray(0);
                p.setAlignment(toParagraphAlignment(col.effectiveAlign()));
                setParagraphSpacing(p, 0, 0);
                addStyledRun(p, text == null ? "" : text, fontName, 8, "0F172A", true, false);
            }
        }
        addSpacerParagraph(doc, 100);
    }

    // ==================== Charts ====================

    private static void appendCharts(
            XWPFDocument doc,
            List<EvaluatedReport.EvaluatedChart> charts,
            PageGeometry geom,
            AtomicInteger drawingIdSeq) throws IOException, InvalidFormatException {
        if (charts == null || charts.isEmpty()) {
            return;
        }
        boolean twoColumn = geom.landscape() && charts.size() >= 2;
        if (!twoColumn) {
            double maxW = geom.usableWidthPts() - 14.0;
            double maxH = Math.max(160.0, geom.usableHeightPts() * 0.40);
            for (EvaluatedReport.EvaluatedChart ch : charts) {
                XWPFTable card = doc.createTable(1, 1);
                setTableLayoutFixed(card, new int[]{geom.usableWidthTwips()});
                setTableCellMargins(card, 90, 90, 90, 90);
                setTableBorders(card, STBorder.SINGLE, "CBD5E1", 4, STBorder.SINGLE, "CBD5E1", 4);
                XWPFTableRow row = card.getRow(0);
                setRowCantSplit(row);
                XWPFTableCell cell = row.getCell(0);
                setCellShading(cell, "FFFFFF");
                embedChartInCell(cell, ch, maxW, maxH, drawingIdSeq);
                addSpacerParagraph(doc, 100);
            }
            return;
        }

        int gapTwips = 180;
        int leftTwips = (geom.usableWidthTwips() - gapTwips) / 2;
        int rightTwips = geom.usableWidthTwips() - gapTwips - leftTwips;
        int[] widths = {leftTwips, gapTwips, rightTwips};
        double maxH = Math.max(150.0, geom.usableHeightPts() * 0.44);

        for (int i = 0; i < charts.size(); i += 2) {
            XWPFTable rowTbl = doc.createTable(1, 3);
            setTableLayoutFixed(rowTbl, widths);
            setTableBorders(rowTbl, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
            setTableCellMargins(rowTbl, 0, 0, 0, 0);

            XWPFTableRow row = rowTbl.getRow(0);
            setRowCantSplit(row);

            XWPFTableCell c0 = row.getCell(0);
            styleChartCardCell(c0);
            embedChartInCell(c0, charts.get(i), (leftTwips / 20.0) - 12.0, maxH, drawingIdSeq);

            XWPFTableCell gapCell = row.getCell(1);
            setCellBorders(gapCell, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0,
                    STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
            setParagraphSpacing(gapCell.getParagraphArray(0), 0, 0);

            XWPFTableCell c2 = row.getCell(2);
            if (i + 1 < charts.size()) {
                styleChartCardCell(c2);
                embedChartInCell(c2, charts.get(i + 1), (rightTwips / 20.0) - 12.0, maxH, drawingIdSeq);
            } else {
                setCellBorders(c2, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0,
                        STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
                setParagraphSpacing(c2.getParagraphArray(0), 0, 0);
            }
            addSpacerParagraph(doc, 100);
        }
    }

    private static void styleChartCardCell(XWPFTableCell cell) {
        setCellShading(cell, "FFFFFF");
        setCellMargins(cell, 80, 80, 80, 80);
        setCellBorders(cell,
                STBorder.SINGLE, "CBD5E1", 4,
                STBorder.SINGLE, "CBD5E1", 4,
                STBorder.SINGLE, "CBD5E1", 4,
                STBorder.SINGLE, "CBD5E1", 4);
    }

    private static void embedChartInCell(
            XWPFTableCell cell,
            EvaluatedReport.EvaluatedChart ch,
            double maxWPts,
            double maxHPts,
            AtomicInteger drawingIdSeq) throws IOException, InvalidFormatException {
        byte[] png = ReportChartRenderer.renderPng(ch, false);
        double natW = Math.max(1.0, ch.chart().effectiveWidth());
        double natH = Math.max(1.0, ch.chart().effectiveHeight());
        double aspect = natH / natW;

        double targetW = Math.max(80.0, maxWPts);
        double targetH = targetW * aspect;
        if (targetH > maxHPts) {
            targetH = maxHPts;
            targetW = targetH / aspect;
        }

        XWPFParagraph p = cell.getParagraphArray(0);
        p.setAlignment(ParagraphAlignment.CENTER);
        setParagraphSpacing(p, 0, 0);
        XWPFRun run = p.createRun();
        XWPFPicture pic = run.addPicture(
                new ByteArrayInputStream(png),
                PictureType.PNG,
                ch.chart().id() + ".png",
                Units.toEMU(targetW),
                Units.toEMU(targetH));

        int docPrId = drawingIdSeq.getAndIncrement();
        int picPrId = drawingIdSeq.getAndIncrement();
        if (pic.getCTPicture() != null && pic.getCTPicture().getNvPicPr() != null
                && pic.getCTPicture().getNvPicPr().getCNvPr() != null) {
            pic.getCTPicture().getNvPicPr().getCNvPr().setId(picPrId);
        }
        for (CTDrawing drawing : run.getCTR().getDrawingList()) {
            for (CTInline inline : drawing.getInlineList()) {
                if (inline.getDocPr() != null) {
                    inline.getDocPr().setId(docPrId);
                }
            }
        }
    }

    // ==================== Summary Bar ====================

    private static void appendSummaryBar(
            XWPFDocument doc,
            EvaluatedReport.EvaluatedSummaryBar bar,
            PageGeometry geom,
            String accentHex,
            String fontName) {
        String bgHex = bar.backgroundColor() != null && !bar.backgroundColor().isBlank()
                ? stripHash(bar.backgroundColor(), "EFF6FF")
                : "EFF6FF";
        List<String[]> items = new ArrayList<>();
        if (bar.showRowCount()) {
            items.add(new String[]{"Total Records", String.valueOf(bar.totalRowCount())});
        }
        for (EvaluatedReport.EvaluatedMetric m : bar.metrics()) {
            items.add(new String[]{m.label(), m.formattedValue()});
        }

        int metricCols = Math.max(1, items.size());
        int maxColsPerRow = Math.min(4, metricCols);
        int[] widths = distributeEqualWidths(geom.usableWidthTwips(), maxColsPerRow);
        int dataRowCount = items.isEmpty() ? 0 : (int) Math.ceil((double) items.size() / maxColsPerRow);

        XWPFTable tbl = doc.createTable(1 + dataRowCount, maxColsPerRow);
        setTableCellMargins(tbl, 100, 160, 100, 160);
        setTableBorders(tbl,
                STBorder.SINGLE, accentHex, 4,
                STBorder.NONE, accentHex, 0);

        // Title row: horizontally merge across all metric columns via gridSpan
        XWPFTableRow titleRow = tbl.getRow(0);
        setRowCantSplit(titleRow);
        if (maxColsPerRow > 1) {
            titleRow.getTableCells();
            for (int i = maxColsPerRow - 1; i >= 1; i--) {
                titleRow.removeCell(i);
            }
        }
        XWPFTableCell titleCell = titleRow.getCell(0);
        CTTcPr titleTcPr = getOrCreateTcPr(titleCell);
        if (maxColsPerRow > 1) {
            CTDecimalNumber span = titleTcPr.isSetGridSpan() ? titleTcPr.getGridSpan() : titleTcPr.addNewGridSpan();
            span.setVal(BigInteger.valueOf(maxColsPerRow));
        }
        setCellShading(titleCell, bgHex);
        setCellBorders(titleCell,
                STBorder.SINGLE, accentHex, 4,
                STBorder.SINGLE, accentHex, 4,
                items.isEmpty() ? STBorder.SINGLE : STBorder.NONE, accentHex, items.isEmpty() ? 4 : 0,
                STBorder.SINGLE, accentHex, 24);
        XWPFParagraph titleP = titleCell.getParagraphArray(0);
        setParagraphSpacing(titleP, 0, items.isEmpty() ? 0 : 20);
        titleP.setKeepNext(!items.isEmpty());
        addStyledRun(titleP, bar.label().toUpperCase(Locale.ROOT), fontName, 9, accentHex, true, false);

        for (int dr = 0; dr < dataRowCount; dr++) {
            XWPFTableRow valRow = tbl.getRow(1 + dr);
            setRowCantSplit(valRow);
            boolean isLastRow = (dr == dataRowCount - 1);
            for (int c = 0; c < maxColsPerRow; c++) {
                int idx = dr * maxColsPerRow + c;
                XWPFTableCell cell = valRow.getCell(c);
                setCellShading(cell, bgHex);
                setCellBorders(cell,
                        dr == 0 ? STBorder.NONE : STBorder.SINGLE, dr == 0 ? accentHex : "CBD5E1", dr == 0 ? 0 : 4,
                        STBorder.SINGLE, c == maxColsPerRow - 1 ? accentHex : "CBD5E1", 4,
                        isLastRow ? STBorder.SINGLE : STBorder.NONE, accentHex, isLastRow ? 4 : 0,
                        c == 0 ? STBorder.SINGLE : STBorder.NONE, accentHex, c == 0 ? 24 : 0);
                XWPFParagraph lblP = cell.getParagraphArray(0);
                if (idx < items.size()) {
                    setParagraphSpacing(lblP, 0, 20);
                    addStyledRun(lblP, items.get(idx)[0], fontName, 8, "475569", false, false);

                    XWPFParagraph valP = cell.addParagraph();
                    setParagraphSpacing(valP, 0, 0);
                    addStyledRun(valP, items.get(idx)[1], fontName, 10, "0F172A", true, false);
                } else {
                    setParagraphSpacing(lblP, 0, 0);
                }
            }
        }
        setTableLayoutFixed(tbl, widths);
        addSpacerParagraph(doc, 140);
    }

    // ==================== Column Width Distribution ====================

    private static int[] computeColumnWidthsTwips(
            List<ReportColumn> visibleCols,
            List<Map<String, Object>> rows,
            int usableWidthTwips) {
        int n = visibleCols.size();
        if (n == 1) {
            return new int[]{usableWidthTwips};
        }

        double[] weights = new double[n];
        boolean hasExplicitPercent = visibleCols.stream().anyMatch(c -> c.widthPercent() != null && c.widthPercent() > 0);
        if (hasExplicitPercent) {
            double explicitSum = 0.0;
            int unspecifiedCount = 0;
            for (ReportColumn col : visibleCols) {
                if (col.widthPercent() != null && col.widthPercent() > 0) {
                    explicitSum += col.widthPercent();
                } else {
                    unspecifiedCount++;
                }
            }
            double fallbackPct = unspecifiedCount == 0 ? 0.0 : Math.max(8.0, (100.0 - explicitSum) / unspecifiedCount);
            for (int c = 0; c < n; c++) {
                ReportColumn col = visibleCols.get(c);
                weights[c] = (col.widthPercent() != null && col.widthPercent() > 0) ? col.widthPercent() : fallbackPct;
            }
        } else {
            int sampleRows = Math.min(40, rows.size());
            for (int c = 0; c < n; c++) {
                ReportColumn col = visibleCols.get(c);
                int maxLen = col.label() == null ? 6 : col.label().length() + 2;
                for (int r = 0; r < sampleRows; r++) {
                    Object val = ReportExpressionEvaluator.resolveFieldValue(rows.get(r), col.fieldName());
                    String formatted = ReportExpressionEvaluator.formatValue(
                            val, col.effectiveFormat(), col.currencySymbol(), col.decimals());
                    if (formatted != null) {
                        maxLen = Math.max(maxLen, formatted.length() + 2);
                    }
                }
                boolean numericOrCompact = col.effectiveFormat() == ReportValueFormat.INTEGER
                        || col.effectiveFormat() == ReportValueFormat.DECIMAL
                        || col.effectiveFormat() == ReportValueFormat.CURRENCY
                        || col.effectiveFormat() == ReportValueFormat.PERCENT
                        || col.effectiveFormat() == ReportValueFormat.BOOLEAN;
                int cap = numericOrCompact ? 16 : 34;
                weights[c] = Math.clamp(maxLen, 7, cap);
            }
        }

        double totalW = 0.0;
        for (double w : weights) {
            totalW += w;
        }
        int minColW = Math.min(820, usableWidthTwips / n);
        int[] widths = new int[n];
        for (int c = 0; c < n; c++) {
            int w = (int) Math.round((weights[c] / Math.max(1.0, totalW)) * usableWidthTwips);
            widths[c] = Math.max(minColW, w);
        }
        int allocated = 0;
        for (int w : widths) {
            allocated += w;
        }
        if (allocated != usableWidthTwips) {
            double scale = (double) (usableWidthTwips - n * minColW) / Math.max(1, allocated - n * minColW);
            allocated = 0;
            for (int c = 0; c < n - 1; c++) {
                widths[c] = minColW + (int) Math.round((widths[c] - minColW) * Math.max(0.0, scale));
                allocated += widths[c];
            }
            widths[n - 1] = Math.max(minColW, usableWidthTwips - allocated);
        }
        return widths;
    }

    private static int[] distributeEqualWidths(int totalTwips, int count) {
        int[] out = new int[count];
        int base = totalTwips / count;
        int rem = totalTwips % count;
        for (int i = 0; i < count; i++) {
            out[i] = base + (i < rem ? 1 : 0);
        }
        return out;
    }

    // ==================== Single-Element OOXML Property Helpers ====================

    private static CTPPr getOrCreatePPr(XWPFParagraph p) {
        return p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr();
    }

    private static CTTcPr getOrCreateTcPr(XWPFTableCell cell) {
        CTTc tc = cell.getCTTc();
        return tc.isSetTcPr() ? tc.getTcPr() : tc.addNewTcPr();
    }

    private static CTTrPr getOrCreateTrPr(XWPFTableRow row) {
        return row.getCtRow().isSetTrPr() ? row.getCtRow().getTrPr() : row.getCtRow().addNewTrPr();
    }

    private static CTTblPr getOrCreateTblPr(XWPFTable tbl) {
        CTTbl ct = tbl.getCTTbl();
        return ct.getTblPr() != null ? ct.getTblPr() : ct.addNewTblPr();
    }

    private static void setParagraphSpacing(XWPFParagraph p, int beforeTwips, int afterTwips) {
        CTPPr pPr = getOrCreatePPr(p);
        CTSpacing sp = pPr.isSetSpacing() ? pPr.getSpacing() : pPr.addNewSpacing();
        sp.setBefore(BigInteger.valueOf(beforeTwips));
        sp.setAfter(BigInteger.valueOf(afterTwips));
    }

    private static void addSpacerParagraph(XWPFDocument doc, int heightTwips) {
        XWPFParagraph p = doc.createParagraph();
        CTPPr pPr = getOrCreatePPr(p);
        CTSpacing sp = pPr.isSetSpacing() ? pPr.getSpacing() : pPr.addNewSpacing();
        sp.setBefore(BigInteger.ZERO);
        sp.setAfter(BigInteger.ZERO);
        sp.setLine(BigInteger.valueOf(Math.max(20, heightTwips)));
        sp.setLineRule(STLineSpacingRule.EXACT);
    }

    private static void setParagraphBottomBorder(XWPFParagraph p, String hexColor, int szEighthPts, int spacePts) {
        CTPPr pPr = getOrCreatePPr(p);
        CTPBdr bdr = pPr.isSetPBdr() ? pPr.getPBdr() : pPr.addNewPBdr();
        CTBorder bot = bdr.isSetBottom() ? bdr.getBottom() : bdr.addNewBottom();
        applyBorder(bot, STBorder.SINGLE, hexColor, szEighthPts, spacePts);
    }

    private static void setCellShading(XWPFTableCell cell, String hexColor) {
        CTTcPr tcPr = getOrCreateTcPr(cell);
        CTShd shd = tcPr.isSetShd() ? tcPr.getShd() : tcPr.addNewShd();
        shd.setVal(STShd.CLEAR);
        shd.setColor("auto");
        shd.setFill(stripHash(hexColor, "FFFFFF"));
    }

    private static void setRowCantSplit(XWPFTableRow row) {
        CTTrPr trPr = getOrCreateTrPr(row);
        if (trPr.sizeOfCantSplitArray() == 0) {
            trPr.addNewCantSplit();
        }
    }

    private static void setRowHeader(XWPFTableRow row) {
        CTTrPr trPr = getOrCreateTrPr(row);
        if (trPr.sizeOfTblHeaderArray() == 0) {
            trPr.addNewTblHeader();
        }
    }

    private static void setTableLayoutFixed(XWPFTable tbl, int[] colWidthsTwips) {
        int totalW = 0;
        for (int w : colWidthsTwips) {
            totalW += w;
        }
        CTTblPr tblPr = getOrCreateTblPr(tbl);
        CTTblWidth tblW = tblPr.isSetTblW() ? tblPr.getTblW() : tblPr.addNewTblW();
        tblW.setType(STTblWidth.DXA);
        tblW.setW(BigInteger.valueOf(totalW));

        CTTblLayoutType layout = tblPr.isSetTblLayout() ? tblPr.getTblLayout() : tblPr.addNewTblLayout();
        layout.setType(STTblLayoutType.FIXED);

        CTTbl ctTbl = tbl.getCTTbl();
        CTTblGrid grid = ctTbl.getTblGrid();
        if (grid == null) {
            grid = ctTbl.addNewTblGrid();
        } else {
            while (grid.sizeOfGridColArray() > 0) {
                grid.removeGridCol(0);
            }
        }
        for (int w : colWidthsTwips) {
            grid.addNewGridCol().setW(BigInteger.valueOf(w));
        }

        for (XWPFTableRow row : tbl.getRows()) {
            int colCursor = 0;
            for (XWPFTableCell cell : row.getTableCells()) {
                CTTcPr tcPr = getOrCreateTcPr(cell);
                int span = tcPr.isSetGridSpan() && tcPr.getGridSpan().getVal() != null
                        ? Math.max(1, tcPr.getGridSpan().getVal().intValue())
                        : 1;
                int spanW = 0;
                for (int k = 0; k < span && (colCursor + k) < colWidthsTwips.length; k++) {
                    spanW += colWidthsTwips[colCursor + k];
                }
                if (spanW <= 0 && colWidthsTwips.length > 0) {
                    spanW = colWidthsTwips[Math.min(colCursor, colWidthsTwips.length - 1)];
                }
                CTTblWidth tcW = tcPr.isSetTcW() ? tcPr.getTcW() : tcPr.addNewTcW();
                tcW.setType(STTblWidth.DXA);
                tcW.setW(BigInteger.valueOf(spanW));
                colCursor += span;
            }
        }
    }

    private static void setTableCellMargins(XWPFTable tbl, int top, int right, int bottom, int left) {
        CTTblPr tblPr = getOrCreateTblPr(tbl);
        CTTblCellMar mar = tblPr.isSetTblCellMar() ? tblPr.getTblCellMar() : tblPr.addNewTblCellMar();
        setWidthDxa(mar.isSetTop() ? mar.getTop() : mar.addNewTop(), top);
        setWidthDxa(mar.isSetRight() ? mar.getRight() : mar.addNewRight(), right);
        setWidthDxa(mar.isSetBottom() ? mar.getBottom() : mar.addNewBottom(), bottom);
        setWidthDxa(mar.isSetLeft() ? mar.getLeft() : mar.addNewLeft(), left);
    }

    private static void setCellMargins(XWPFTableCell cell, int top, int right, int bottom, int left) {
        CTTcPr tcPr = getOrCreateTcPr(cell);
        CTTcMar mar = tcPr.isSetTcMar() ? tcPr.getTcMar() : tcPr.addNewTcMar();
        setWidthDxa(mar.isSetTop() ? mar.getTop() : mar.addNewTop(), top);
        setWidthDxa(mar.isSetRight() ? mar.getRight() : mar.addNewRight(), right);
        setWidthDxa(mar.isSetBottom() ? mar.getBottom() : mar.addNewBottom(), bottom);
        setWidthDxa(mar.isSetLeft() ? mar.getLeft() : mar.addNewLeft(), left);
    }

    private static void setWidthDxa(CTTblWidth width, int twips) {
        width.setType(STTblWidth.DXA);
        width.setW(BigInteger.valueOf(twips));
    }

    private static void setTableBorders(
            XWPFTable tbl,
            STBorder.Enum outerType, String outerHex, int outerSz,
            STBorder.Enum innerType, String innerHex, int innerSz) {
        CTTblPr tblPr = getOrCreateTblPr(tbl);
        CTTblBorders b = tblPr.isSetTblBorders() ? tblPr.getTblBorders() : tblPr.addNewTblBorders();
        applyBorder(b.isSetTop() ? b.getTop() : b.addNewTop(), outerType, outerHex, outerSz, 0);
        applyBorder(b.isSetLeft() ? b.getLeft() : b.addNewLeft(), outerType, outerHex, outerSz, 0);
        applyBorder(b.isSetBottom() ? b.getBottom() : b.addNewBottom(), outerType, outerHex, outerSz, 0);
        applyBorder(b.isSetRight() ? b.getRight() : b.addNewRight(), outerType, outerHex, outerSz, 0);
        applyBorder(b.isSetInsideH() ? b.getInsideH() : b.addNewInsideH(), innerType, innerHex, innerSz, 0);
        applyBorder(b.isSetInsideV() ? b.getInsideV() : b.addNewInsideV(), innerType, innerHex, innerSz, 0);
    }

    private static void setBandHairlineBorders(XWPFTable tbl, boolean isHeader) {
        CTTblPr tblPr = getOrCreateTblPr(tbl);
        CTTblBorders b = tblPr.isSetTblBorders() ? tblPr.getTblBorders() : tblPr.addNewTblBorders();
        applyBorder(b.isSetTop() ? b.getTop() : b.addNewTop(),
                isHeader ? STBorder.NONE : STBorder.SINGLE, "CBD5E1", isHeader ? 0 : 4, 0);
        applyBorder(b.isSetBottom() ? b.getBottom() : b.addNewBottom(),
                isHeader ? STBorder.SINGLE : STBorder.NONE, "CBD5E1", isHeader ? 4 : 0, 0);
        applyBorder(b.isSetLeft() ? b.getLeft() : b.addNewLeft(), STBorder.NONE, "CBD5E1", 0, 0);
        applyBorder(b.isSetRight() ? b.getRight() : b.addNewRight(), STBorder.NONE, "CBD5E1", 0, 0);
        applyBorder(b.isSetInsideH() ? b.getInsideH() : b.addNewInsideH(), STBorder.NONE, "CBD5E1", 0, 0);
        applyBorder(b.isSetInsideV() ? b.getInsideV() : b.addNewInsideV(), STBorder.NONE, "CBD5E1", 0, 0);
    }

    private static void setCellBorders(
            XWPFTableCell cell,
            STBorder.Enum topT, String topHex, int topSz,
            STBorder.Enum rightT, String rightHex, int rightSz,
            STBorder.Enum botT, String botHex, int botSz,
            STBorder.Enum leftT, String leftHex, int leftSz) {
        CTTcPr tcPr = getOrCreateTcPr(cell);
        CTTcBorders b = tcPr.isSetTcBorders() ? tcPr.getTcBorders() : tcPr.addNewTcBorders();
        applyBorder(b.isSetTop() ? b.getTop() : b.addNewTop(), topT, topHex, topSz, 0);
        applyBorder(b.isSetRight() ? b.getRight() : b.addNewRight(), rightT, rightHex, rightSz, 0);
        applyBorder(b.isSetBottom() ? b.getBottom() : b.addNewBottom(), botT, botHex, botSz, 0);
        applyBorder(b.isSetLeft() ? b.getLeft() : b.addNewLeft(), leftT, leftHex, leftSz, 0);
    }

    private static void applyBorder(CTBorder border, STBorder.Enum type, String hexColor, int szEighthPts, int spacePts) {
        border.setVal(type);
        if (type == STBorder.NONE) {
            if (border.isSetColor()) border.unsetColor();
            if (border.isSetSz()) border.unsetSz();
            if (border.isSetSpace()) border.unsetSpace();
            return;
        }
        border.setColor(stripHash(hexColor, "CBD5E1"));
        border.setSz(BigInteger.valueOf(szEighthPts));
        border.setSpace(BigInteger.valueOf(spacePts));
    }

    private static XWPFRun createStyledRun(
            XWPFParagraph p,
            String fontName,
            int sizePt,
            String hexColor,
            boolean bold,
            boolean italic) {
        XWPFRun run = p.createRun();
        run.setFontFamily(fontName);
        run.setFontSize(sizePt);
        run.setColor(stripHash(hexColor, "0F172A"));
        run.setBold(bold);
        run.setItalic(italic);
        return run;
    }

    private static void addStyledRun(
            XWPFParagraph p,
            String text,
            String fontName,
            int sizePt,
            String hexColor,
            boolean bold,
            boolean italic) {
        XWPFRun run = createStyledRun(p, fontName, sizePt, hexColor, bold, italic);
        run.setText(text == null ? "" : text);
    }

    private static ParagraphAlignment toParagraphAlignment(String align) {
        if ("RIGHT".equalsIgnoreCase(align)) return ParagraphAlignment.RIGHT;
        if ("CENTER".equalsIgnoreCase(align)) return ParagraphAlignment.CENTER;
        return ParagraphAlignment.LEFT;
    }

    private static String resolveDocxFont(String family) {
        return switch (family == null ? "SANS" : family.toUpperCase(Locale.ROOT)) {
            case "SERIF" -> "Georgia";
            case "MONO" -> MONO_FONT;
            default -> "Arial";
        };
    }

    private static String stripHash(String color, String fallbackHex) {
        if (color == null || color.isBlank()) {
            return fallbackHex;
        }
        String trimmed = color.trim();
        String hex = (trimmed.startsWith("#") ? trimmed.substring(1) : trimmed).toUpperCase(Locale.ROOT);
        if (hex.length() == 6 && isHexDigits(hex)) {
            return hex;
        }
        if (hex.length() == 3 && isHexDigits(hex)) {
            return new String(new char[]{
                    hex.charAt(0), hex.charAt(0),
                    hex.charAt(1), hex.charAt(1),
                    hex.charAt(2), hex.charAt(2)
            });
        }
        return fallbackHex;
    }

    private static boolean isHexDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F');
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
