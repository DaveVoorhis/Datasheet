package org.reldb.datasheet.cell.engine.erd;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.apache.poi.common.usermodel.PictureType;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.util.Units;
import org.apache.poi.xwpf.model.XWPFHeaderFooterPolicy;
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
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STFldCharType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STLineSpacingRule;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STPageOrientation;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STShd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;
import org.reldb.datasheet.cell.engine.util.HtmlXmlEscaper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Generates standards-compliant WordprocessingML ({@code .docx}) ERD documents using Apache POI
 * {@link XWPFDocument}, matching the OOXML hygiene conventions of {@code ReportDocxExporter}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ErdDocxExporter {

    private static final String BODY_FONT = "Arial";
    private static final String MONO_FONT = "Courier New";
    private static final String ACCENT_HEX = "0284C7";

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

    public static byte[] renderDocx(
            ErdModel model,
            ErdModel.ErdLayout layout,
            ErdMode mode) throws IOException {
        ErdMode effMode = mode == null ? ErdMode.DETAILED : mode;
        ErdModel.ErdLayout effLayout = layout == null ? model.layoutFor(effMode) : layout;
        ErdCanvasRenderer.RenderedImage img = ErdCanvasRenderer.renderPng(model, effLayout, effMode, false);
        boolean landscape = img.logicalWidth() >= img.logicalHeight();
        PageGeometry geom = landscape
                ? new PageGeometry(16838, 11906, 900, 680, 900, 680, true)
                : new PageGeometry(11906, 16838, 900, 680, 900, 680, false);

        AtomicInteger drawingIdSeq = new AtomicInteger(1);
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream(32_768)) {
            configureDefaultStyles(doc);
            CTBody body = doc.getDocument().getBody();
            CTSectPr sectPr = body.isSetSectPr() ? body.getSectPr() : body.addNewSectPr();
            applyGeometryToSectPr(sectPr, geom);
            configureHeaderAndFooter(doc, sectPr, model, effMode, geom);

            appendTitleBanner(doc, model, effMode, geom);
            appendStatsStrip(doc, model.stats(), geom);
            appendDiagramCard(doc, img, model.datasourceId(), geom, drawingIdSeq);
            appendLegendStrip(doc, geom);

            if (effMode == ErdMode.OVERVIEW) {
                appendOverviewEntitiesTable(doc, model.entities(), geom);
                appendOverviewRelationshipsTable(doc, model.relationships(), geom);
            } else {
                appendDetailedRelationshipsTable(doc, model.relationships(), geom);
                appendDetailedEntitiesTables(doc, model.entities(), geom);
            }

            doc.write(out);
            return out.toByteArray();
        } catch (InvalidFormatException e) {
            throw new IOException("Failed to embed ERD image in DOCX: " + e.getMessage(), e);
        }
    }

    private static void applyGeometryToSectPr(CTSectPr sectPr, PageGeometry geom) {
        CTPageSz pgSz = sectPr.isSetPgSz() ? sectPr.getPgSz() : sectPr.addNewPgSz();
        pgSz.setW(BigInteger.valueOf(geom.pageWTwips()));
        pgSz.setH(BigInteger.valueOf(geom.pageHTwips()));
        pgSz.setOrient(geom.landscape() ? STPageOrientation.LANDSCAPE : STPageOrientation.PORTRAIT);

        CTPageMar mar = sectPr.isSetPgMar() ? sectPr.getPgMar() : sectPr.addNewPgMar();
        mar.setTop(BigInteger.valueOf(geom.marginTopTwips()));
        mar.setRight(BigInteger.valueOf(geom.marginRightTwips()));
        mar.setBottom(BigInteger.valueOf(geom.marginBottomTwips()));
        mar.setLeft(BigInteger.valueOf(geom.marginLeftTwips()));
        mar.setHeader(BigInteger.valueOf(360));
        mar.setFooter(BigInteger.valueOf(360));
    }

    private static void configureDefaultStyles(XWPFDocument doc) {
        XWPFStyles styles = doc.createStyles();
        CTStyles ctStyles = styles.getCtStyles();
        CTDocDefaults defs = ctStyles.isSetDocDefaults() ? ctStyles.getDocDefaults() : ctStyles.addNewDocDefaults();

        CTRPrDefault rPrDef = defs.isSetRPrDefault() ? defs.getRPrDefault() : defs.addNewRPrDefault();
        CTRPr rPr = rPrDef.isSetRPr() ? rPrDef.getRPr() : rPrDef.addNewRPr();
        CTFonts fonts = rPr.sizeOfRFontsArray() > 0 ? rPr.getRFontsArray(0) : rPr.addNewRFonts();
        fonts.setAscii(BODY_FONT);
        fonts.setHAnsi(BODY_FONT);
        fonts.setCs(BODY_FONT);
        fonts.setEastAsia(BODY_FONT);
        CTHpsMeasure sz = rPr.sizeOfSzArray() > 0 ? rPr.getSzArray(0) : rPr.addNewSz();
        sz.setVal(BigInteger.valueOf(18));
        CTHpsMeasure szCs = rPr.sizeOfSzCsArray() > 0 ? rPr.getSzCsArray(0) : rPr.addNewSzCs();
        szCs.setVal(BigInteger.valueOf(18));
        CTColor col = rPr.sizeOfColorArray() > 0 ? rPr.getColorArray(0) : rPr.addNewColor();
        col.setVal("0F172A");

        CTPPrDefault pPrDef = defs.isSetPPrDefault() ? defs.getPPrDefault() : defs.addNewPPrDefault();
        CTPPrGeneral pPr = pPrDef.isSetPPr() ? pPrDef.getPPr() : pPrDef.addNewPPr();
        CTSpacing sp = pPr.isSetSpacing() ? pPr.getSpacing() : pPr.addNewSpacing();
        sp.setBefore(BigInteger.ZERO);
        sp.setAfter(BigInteger.ZERO);
        sp.setLine(BigInteger.valueOf(240));
        sp.setLineRule(STLineSpacingRule.AUTO);
    }

    private static void configureHeaderAndFooter(
            XWPFDocument doc,
            CTSectPr sectPr,
            ErdModel model,
            ErdMode mode,
            PageGeometry geom) {
        XWPFHeaderFooterPolicy policy = new XWPFHeaderFooterPolicy(doc, sectPr);
        String modeLabel = mode == ErdMode.DETAILED ? "Detailed Mode" : "Overview Mode";

        XWPFHeader header = policy.createHeader(XWPFHeaderFooterPolicy.DEFAULT);
        populateBandTable(header,
                clean(model.datasourceId()) + " (" + clean(model.databaseProduct()) + ")",
                modeLabel,
                geom,
                true);

        XWPFFooter footer = policy.createFooter(XWPFHeaderFooterPolicy.DEFAULT);
        populateBandTable(footer,
                "The Datasheet ERD · " + clean(model.datasourceId()),
                "Page {{page}} of {{pages}}",
                geom,
                false);
    }

    private static void populateBandTable(
            XWPFHeaderFooter container,
            String left,
            String right,
            PageGeometry geom,
            boolean isHeader) {
        XWPFParagraph initialEmpty = container.getParagraphArray(0);
        int usable = geom.usableWidthTwips();
        int leftW = (int) Math.round(usable * 0.45);
        int centerW = (int) Math.round(usable * 0.15);
        int rightW = usable - leftW - centerW;
        XWPFTable tbl = container.createTable(1, 3);
        setTableLayoutFixed(tbl, new int[]{leftW, centerW, rightW});
        setTableCellMargins(tbl, isHeader ? 20 : 60, 0, isHeader ? 60 : 20, 0);
        setBandHairlineBorders(tbl, isHeader);

        XWPFTableRow row = tbl.getRow(0);
        setRowCantSplit(row);
        String[] texts = {left, "", right};
        ParagraphAlignment[] aligns = {ParagraphAlignment.LEFT, ParagraphAlignment.CENTER, ParagraphAlignment.RIGHT};
        for (int c = 0; c < 3; c++) {
            XWPFTableCell cell = row.getCell(c);
            cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
            XWPFParagraph p = cell.getParagraphArray(0);
            p.setAlignment(aligns[c]);
            setParagraphSpacing(p, 0, 0);
            appendTokenizedRuns(p, texts[c]);
        }
        if (initialEmpty != null) {
            container.removeParagraph(initialEmpty);
        }
    }

    private static void appendTokenizedRuns(XWPFParagraph p, String text) {
        String rem = text == null ? "" : text;
        while (!rem.isEmpty()) {
            int pIdx = rem.indexOf("{{page}}");
            int psIdx = rem.indexOf("{{pages}}");
            int nextIdx = -1;
            boolean isPages = false;
            if (pIdx >= 0 && (psIdx < 0 || pIdx < psIdx)) {
                nextIdx = pIdx;
            } else if (psIdx >= 0) {
                nextIdx = psIdx;
                isPages = true;
            }
            if (nextIdx < 0) {
                addRun(p, rem, BODY_FONT, 8, "64748B", false);
                break;
            }
            if (nextIdx > 0) {
                addRun(p, rem.substring(0, nextIdx), BODY_FONT, 8, "64748B", false);
            }
            appendComplexField(p, isPages ? " NUMPAGES " : " PAGE ");
            rem = rem.substring(nextIdx + (isPages ? "{{pages}}".length() : "{{page}}".length()));
        }
    }

    private static void appendComplexField(XWPFParagraph p, String instr) {
        XWPFRun beginRun = createStyledRun(p, BODY_FONT, 8, "64748B", false);
        CTFldChar begin = beginRun.getCTR().addNewFldChar();
        begin.setFldCharType(STFldCharType.BEGIN);

        XWPFRun instrRun = createStyledRun(p, BODY_FONT, 8, "64748B", false);
        CTText t = instrRun.getCTR().addNewInstrText();
        t.setStringValue(instr);
        t.setSpace(SpaceAttribute.Space.PRESERVE);

        XWPFRun sepRun = createStyledRun(p, BODY_FONT, 8, "64748B", false);
        CTFldChar sep = sepRun.getCTR().addNewFldChar();
        sep.setFldCharType(STFldCharType.SEPARATE);

        addRun(p, "1", BODY_FONT, 8, "64748B", false);

        XWPFRun endRun = createStyledRun(p, BODY_FONT, 8, "64748B", false);
        CTFldChar end = endRun.getCTR().addNewFldChar();
        end.setFldCharType(STFldCharType.END);
    }

    private static void appendTitleBanner(XWPFDocument doc, ErdModel model, ErdMode mode, PageGeometry geom) {
        XWPFTable banner = doc.createTable(1, 1);
        setTableLayoutFixed(banner, new int[]{geom.usableWidthTwips()});
        setTableCellMargins(banner, 140, 200, 140, 200);
        setTableBorders(banner, STBorder.NONE, "0F172A", 0, STBorder.NONE, "0F172A", 0);
        XWPFTableRow row = banner.getRow(0);
        setRowCantSplit(row);
        XWPFTableCell cell = row.getCell(0);
        setCellShading(cell, "0F172A");

        XWPFParagraph p = cell.getParagraphArray(0);
        setParagraphSpacing(p, 0, 40);
        addRun(p, clean(model.datasourceId()) + " — Entity-Relationship Diagram", BODY_FONT, 15, "FFFFFF", true);

        String modeLabel = mode == ErdMode.DETAILED ? "Detailed (Attributes Shown)" : "Overview (Entities & Relationships)";
        XWPFParagraph sub = cell.addParagraph();
        setParagraphSpacing(sub, 0, 0);
        addRun(sub, clean(model.databaseProduct()) + " · " + modeLabel + " · Generated " + clean(model.generatedAt()),
                BODY_FONT, 8, "CBD5E1", false);
        addSpacer(doc, 100);
    }

    private static void appendStatsStrip(XWPFDocument doc, ErdModel.ErdStats st, PageGeometry geom) {
        String[] labels = {"Tables", "Views", "Columns", "Primary Keys", "Relationships"};
        int[] values = {st.tableCount(), st.viewCount(), st.columnCount(), st.primaryKeyCount(), st.relationshipCount()};
        int gap = 90;
        int cardTotal = geom.usableWidthTwips() - (labels.length - 1) * gap;
        int base = cardTotal / labels.length;
        int[] widths = new int[labels.length * 2 - 1];
        for (int i = 0; i < labels.length; i++) {
            widths[i * 2] = (i == labels.length - 1) ? (cardTotal - base * (labels.length - 1)) : base;
            if (i < labels.length - 1) {
                widths[i * 2 + 1] = gap;
            }
        }

        XWPFTable tbl = doc.createTable(1, widths.length);
        setTableLayoutFixed(tbl, widths);
        setTableBorders(tbl, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
        setTableCellMargins(tbl, 0, 0, 0, 0);
        XWPFTableRow row = tbl.getRow(0);
        setRowCantSplit(row);

        for (int i = 0; i < labels.length; i++) {
            if (i > 0) {
                XWPFTableCell g = row.getCell(i * 2 - 1);
                setCellBorders(g, STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0,
                        STBorder.NONE, "FFFFFF", 0, STBorder.NONE, "FFFFFF", 0);
                setParagraphSpacing(g.getParagraphArray(0), 0, 0);
            }
            XWPFTableCell cell = row.getCell(i * 2);
            setCellShading(cell, "F8FAFC");
            setStatCardCellMargins(cell);
            setCellBorders(cell,
                    STBorder.SINGLE, "CBD5E1", 4,
                    STBorder.SINGLE, "CBD5E1", 4,
                    STBorder.SINGLE, "CBD5E1", 4,
                    STBorder.SINGLE, ACCENT_HEX, 18);
            XWPFParagraph lp = cell.getParagraphArray(0);
            setParagraphSpacing(lp, 0, 20);
            addRun(lp, labels[i].toUpperCase(Locale.ROOT), BODY_FONT, 7, "64748B", true);
            XWPFParagraph vp = cell.addParagraph();
            setParagraphSpacing(vp, 0, 0);
            addRun(vp, String.valueOf(values[i]), BODY_FONT, 12, "0F172A", true);
        }
        addSpacer(doc, 100);
    }

    private static void appendDiagramCard(
            XWPFDocument doc,
            ErdCanvasRenderer.RenderedImage img,
            String datasourceId,
            PageGeometry geom,
            AtomicInteger drawingIdSeq) throws IOException, InvalidFormatException {
        double maxW = geom.usableWidthPts() - 16.0;
        double maxH = geom.usableHeightPts() * 0.72;
        double[] fit = ErdHtmlExporter.fitSize(img.logicalWidth(), img.logicalHeight(), maxW, maxH);

        XWPFTable card = doc.createTable(1, 1);
        setTableLayoutFixed(card, new int[]{geom.usableWidthTwips()});
        setTableCellMargins(card, 80, 80, 80, 80);
        setTableBorders(card, STBorder.SINGLE, "CBD5E1", 4, STBorder.SINGLE, "CBD5E1", 4);
        XWPFTableRow row = card.getRow(0);
        setRowCantSplit(row);
        XWPFTableCell cell = row.getCell(0);
        setCellShading(cell, "F8FAFC");

        XWPFParagraph p = cell.getParagraphArray(0);
        p.setAlignment(ParagraphAlignment.CENTER);
        setParagraphSpacing(p, 0, 0);
        XWPFRun run = p.createRun();
        XWPFPicture pic = run.addPicture(
                new ByteArrayInputStream(img.pngBytes()),
                PictureType.PNG,
                clean(datasourceId) + "-erd.png",
                Units.toEMU(fit[0]),
                Units.toEMU(fit[1]));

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
        addSpacer(doc, 80);
    }

    private static void appendLegendStrip(XWPFDocument doc, PageGeometry geom) {
        XWPFTable tbl = doc.createTable(1, 1);
        setTableLayoutFixed(tbl, new int[]{geom.usableWidthTwips()});
        setTableCellMargins(tbl, 60, 120, 60, 120);
        setTableBorders(tbl, STBorder.SINGLE, "CBD5E1", 4, STBorder.SINGLE, "CBD5E1", 4);
        XWPFTableRow row = tbl.getRow(0);
        setRowCantSplit(row);
        XWPFTableCell cell = row.getCell(0);
        setCellShading(cell, "F8FAFC");
        XWPFParagraph p = cell.getParagraphArray(0);
        setParagraphSpacing(p, 0, 0);
        addRun(p, "Legend: ", BODY_FONT, 8, "0F172A", true);
        addRun(p, "PK Primary Key  ·  PFK Primary+Foreign Key  ·  FK Foreign Key  ·  UQ Unique  ·  NN Not Null  ·  "
                + "Solid = Identifying  ·  Dashed = Non-identifying  ·  Crow's Foot: || 1, o| 0..1, o< 0..N",
                BODY_FONT, 8, "334155", false);
        addSpacer(doc, 100);
    }

    private static void appendOverviewEntitiesTable(XWPFDocument doc, List<ErdModel.ErdEntity> entities, PageGeometry geom) {
        appendSectionHeading(doc, "Entities");
        if (entities.isEmpty()) {
            appendEmptyNote(doc, "No tables or views found.");
            return;
        }
        int u = geom.usableWidthTwips();
        int[] widths = {(int) Math.round(u * 0.72), u - (int) Math.round(u * 0.72)};
        XWPFTable tbl = doc.createTable(1 + entities.size(), 2);
        setTableLayoutFixed(tbl, widths);
        setTableCellMargins(tbl, 60, 90, 60, 90);
        setTableBorders(tbl, STBorder.SINGLE, "CBD5E1", 4, STBorder.SINGLE, "E2E8F0", 4);
        writeHeaderRow(tbl.getRow(0), new String[]{"Entity Name", "Type"});
        for (int i = 0; i < entities.size(); i++) {
            ErdModel.ErdEntity e = entities.get(i);
            writeBodyRow(tbl.getRow(1 + i), new String[]{clean(e.name()), clean(e.tableType())}, new boolean[]{false, false}, i % 2 == 1);
        }
        addSpacer(doc, 100);
    }

    private static void appendOverviewRelationshipsTable(XWPFDocument doc, List<ErdModel.ErdRelationship> rels, PageGeometry geom) {
        appendSectionHeading(doc, "Relationships");
        if (rels.isEmpty()) {
            appendEmptyNote(doc, "No foreign key relationships defined.");
            return;
        }
        int u = geom.usableWidthTwips();
        int w1 = (int) Math.round(u * 0.25);
        int w2 = (int) Math.round(u * 0.25);
        int w3 = (int) Math.round(u * 0.16);
        int w4 = u - w1 - w2 - w3;
        XWPFTable tbl = doc.createTable(1 + rels.size(), 4);
        setTableLayoutFixed(tbl, new int[]{w1, w2, w3, w4});
        setTableCellMargins(tbl, 60, 90, 60, 90);
        setTableBorders(tbl, STBorder.SINGLE, "CBD5E1", 4, STBorder.SINGLE, "E2E8F0", 4);
        writeHeaderRow(tbl.getRow(0), new String[]{"From Table", "To Table", "Cardinality", "Constraint"});
        for (int i = 0; i < rels.size(); i++) {
            ErdModel.ErdRelationship r = rels.get(i);
            writeBodyRow(tbl.getRow(1 + i),
                    new String[]{clean(r.fromTable()), clean(r.toTable()), clean(r.cardinalityLabel()),
                            clean(r.constraintName() == null ? "" : r.constraintName())},
                    new boolean[]{false, false, true, true}, i % 2 == 1);
        }
        addSpacer(doc, 100);
    }

    private static void appendDetailedRelationshipsTable(XWPFDocument doc, List<ErdModel.ErdRelationship> rels, PageGeometry geom) {
        appendSectionHeading(doc, "Foreign Key Constraints");
        if (rels.isEmpty()) {
            appendEmptyNote(doc, "No foreign key constraints defined.");
            return;
        }
        int u = geom.usableWidthTwips();
        int[] widths = {
                (int) Math.round(u * 0.17),
                (int) Math.round(u * 0.13),
                (int) Math.round(u * 0.15),
                (int) Math.round(u * 0.13),
                (int) Math.round(u * 0.12),
                (int) Math.round(u * 0.10),
                (int) Math.round(u * 0.10),
                0
        };
        widths[7] = u - widths[0] - widths[1] - widths[2] - widths[3] - widths[4] - widths[5] - widths[6];

        XWPFTable tbl = doc.createTable(1 + rels.size(), 8);
        setTableLayoutFixed(tbl, widths);
        setTableCellMargins(tbl, 50, 70, 50, 70);
        setTableBorders(tbl, STBorder.SINGLE, "CBD5E1", 4, STBorder.SINGLE, "E2E8F0", 4);
        writeHeaderRow(tbl.getRow(0), new String[]{
                "Constraint", "From Table", "From Columns", "To Table", "To Columns", "Cardinality", "On Delete", "On Update"
        });
        for (int i = 0; i < rels.size(); i++) {
            ErdModel.ErdRelationship r = rels.get(i);
            writeBodyRow(tbl.getRow(1 + i),
                    new String[]{
                            clean(r.constraintName() == null ? "" : r.constraintName()),
                            clean(r.fromTable()),
                            clean(String.join(", ", r.fromColumns())),
                            clean(r.toTable()),
                            clean(String.join(", ", r.toColumns())),
                            clean(r.cardinalityLabel()),
                            clean(r.onDelete()),
                            clean(r.onUpdate())
                    },
                    new boolean[]{true, false, true, false, true, true, false, false}, i % 2 == 1);
        }
        addSpacer(doc, 100);
    }

    private static void appendDetailedEntitiesTables(XWPFDocument doc, List<ErdModel.ErdEntity> entities, PageGeometry geom) {
        appendSectionHeading(doc, "Entities & Attributes");
        if (entities.isEmpty()) {
            appendEmptyNote(doc, "No tables or views found.");
            return;
        }
        int u = geom.usableWidthTwips();
        int[] widths = {
                (int) Math.round(u * 0.24),
                (int) Math.round(u * 0.22),
                (int) Math.round(u * 0.14),
                (int) Math.round(u * 0.12),
                0
        };
        widths[4] = u - widths[0] - widths[1] - widths[2] - widths[3];

        for (ErdModel.ErdEntity e : entities) {
            XWPFParagraph sub = doc.createParagraph();
            setParagraphSpacing(sub, 80, 40);
            sub.setKeepNext(true);
            addRun(sub, clean(e.name()) + " (" + clean(e.tableType()) + ")", BODY_FONT, 10, "0F172A", true);

            XWPFTable tbl = doc.createTable(1 + e.columns().size(), 5);
            setTableLayoutFixed(tbl, widths);
            setTableCellMargins(tbl, 50, 75, 50, 75);
            setTableBorders(tbl, STBorder.SINGLE, "CBD5E1", 4, STBorder.SINGLE, "E2E8F0", 4);
            writeHeaderRow(tbl.getRow(0), new String[]{"Column", "Data Type", "Keys", "Nullable", "Default"});
            for (int i = 0; i < e.columns().size(); i++) {
                ErdModel.ErdColumn c = e.columns().get(i);
                writeBodyRow(tbl.getRow(1 + i),
                        new String[]{
                                clean(c.name()),
                                clean(c.dataType()),
                                clean(ErdHtmlExporter.formatKeys(c)),
                                c.nullable() ? "YES" : "NO",
                                clean(c.defaultValue() == null ? "" : c.defaultValue())
                        },
                        new boolean[]{true, true, false, false, true}, i % 2 == 1);
            }
            addSpacer(doc, 70);
        }
    }

    private static void appendSectionHeading(XWPFDocument doc, String text) {
        XWPFParagraph p = doc.createParagraph();
        setParagraphSpacing(p, 120, 60);
        p.setKeepNext(true);
        CTPPr pPr = p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr();
        CTPBdr bdr = pPr.isSetPBdr() ? pPr.getPBdr() : pPr.addNewPBdr();
        applyBorder(bdr.isSetBottom() ? bdr.getBottom() : bdr.addNewBottom(), STBorder.SINGLE, ACCENT_HEX, 12, 3);
        addRun(p, clean(text), BODY_FONT, 11, "0F172A", true);
    }

    private static void appendEmptyNote(XWPFDocument doc, String text) {
        XWPFParagraph p = doc.createParagraph();
        setParagraphSpacing(p, 30, 80);
        XWPFRun r = createStyledRun(p, BODY_FONT, 9, "64748B", false);
        r.setItalic(true);
        r.setText(clean(text));
    }

    private static void writeHeaderRow(XWPFTableRow row, String[] titles) {
        setRowCantSplit(row);
        CTTrPr trPr = row.getCtRow().isSetTrPr() ? row.getCtRow().getTrPr() : row.getCtRow().addNewTrPr();
        trPr.addNewTblHeader();
        for (int i = 0; i < titles.length; i++) {
            XWPFTableCell cell = row.getCell(i);
            setCellShading(cell, "F1F5F9");
            XWPFParagraph p = cell.getParagraphArray(0);
            setParagraphSpacing(p, 0, 0);
            addRun(p, titles[i], BODY_FONT, 8, "0F172A", true);
        }
    }

    private static void writeBodyRow(XWPFTableRow row, String[] values, boolean[] mono, boolean stripe) {
        setRowCantSplit(row);
        for (int i = 0; i < values.length; i++) {
            XWPFTableCell cell = row.getCell(i);
            if (stripe) {
                setCellShading(cell, "F8FAFC");
            }
            XWPFParagraph p = cell.getParagraphArray(0);
            setParagraphSpacing(p, 0, 0);
            addRun(p, values[i], mono[i] ? MONO_FONT : BODY_FONT, 8, "1E293B", false);
        }
    }

    private static void addSpacer(XWPFDocument doc, int afterTwips) {
        XWPFParagraph p = doc.createParagraph();
        setParagraphSpacing(p, 0, afterTwips);
    }

    private static void setParagraphSpacing(XWPFParagraph p, int before, int after) {
        CTPPr pPr = p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr();
        CTSpacing sp = pPr.isSetSpacing() ? pPr.getSpacing() : pPr.addNewSpacing();
        sp.setBefore(BigInteger.valueOf(before));
        sp.setAfter(BigInteger.valueOf(after));
    }

    private static void setRowCantSplit(XWPFTableRow row) {
        CTTrPr trPr = row.getCtRow().isSetTrPr() ? row.getCtRow().getTrPr() : row.getCtRow().addNewTrPr();
        trPr.addNewCantSplit();
    }

    private static CTTblPr getOrCreateTblPr(XWPFTable tbl) {
        CTTbl ct = tbl.getCTTbl();
        return ct.getTblPr() != null ? ct.getTblPr() : ct.addNewTblPr();
    }

    private static CTTcPr getOrCreateTcPr(XWPFTableCell cell) {
        CTTc ct = cell.getCTTc();
        return ct.getTcPr() != null ? ct.getTcPr() : ct.addNewTcPr();
    }

    private static void setCellShading(XWPFTableCell cell, String hex) {
        CTTcPr tcPr = getOrCreateTcPr(cell);
        CTShd shd = tcPr.isSetShd() ? tcPr.getShd() : tcPr.addNewShd();
        shd.setVal(STShd.CLEAR);
        shd.setColor("auto");
        shd.setFill(hex);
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
            List<XWPFTableCell> cells = row.getTableCells();
            for (int c = 0; c < cells.size() && c < colWidthsTwips.length; c++) {
                CTTcPr tcPr = getOrCreateTcPr(cells.get(c));
                CTTblWidth tcW = tcPr.isSetTcW() ? tcPr.getTcW() : tcPr.addNewTcW();
                tcW.setType(STTblWidth.DXA);
                tcW.setW(BigInteger.valueOf(colWidthsTwips[c]));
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

    private static void setStatCardCellMargins(XWPFTableCell cell) {
        CTTcPr tcPr = getOrCreateTcPr(cell);
        CTTcMar mar = tcPr.isSetTcMar() ? tcPr.getTcMar() : tcPr.addNewTcMar();
        setWidthDxa(mar.isSetTop() ? mar.getTop() : mar.addNewTop(), 70);
        setWidthDxa(mar.isSetRight() ? mar.getRight() : mar.addNewRight(), 110);
        setWidthDxa(mar.isSetBottom() ? mar.getBottom() : mar.addNewBottom(), 70);
        setWidthDxa(mar.isSetLeft() ? mar.getLeft() : mar.addNewLeft(), 110);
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
        border.setColor(hexColor);
        border.setSz(BigInteger.valueOf(szEighthPts));
        border.setSpace(BigInteger.valueOf(spacePts));
    }

    private static XWPFRun createStyledRun(XWPFParagraph p, String font, int sizePt, String hex, boolean bold) {
        XWPFRun r = p.createRun();
        r.setFontFamily(font);
        r.setFontSize(sizePt);
        r.setColor(hex);
        r.setBold(bold);
        return r;
    }

    private static void addRun(XWPFParagraph p, String text, String font, int sizePt, String hex, boolean bold) {
        XWPFRun r = createStyledRun(p, font, sizePt, hex, bold);
        r.setText(text == null ? "" : text);
    }

    private static String clean(String raw) {
        return HtmlXmlEscaper.stripIllegalXmlChars(raw);
    }
}
