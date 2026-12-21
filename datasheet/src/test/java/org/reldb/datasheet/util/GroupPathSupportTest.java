package org.reldb.datasheet.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GroupPathSupportTest {

    @Test
    void normalizeGroupHandlesNullBlankSlashesWhitespaceAndNesting() {
        assertNull(GroupPathSupport.normalizeGroup(null));
        assertNull(GroupPathSupport.normalizeGroup(""));
        assertNull(GroupPathSupport.normalizeGroup("   "));
        assertNull(GroupPathSupport.normalizeGroup("///\\\\\\"));
        assertEquals("Sales", GroupPathSupport.normalizeGroup("  Sales  "));
        assertEquals("Sales/Invoicing/EU", GroupPathSupport.normalizeGroup(" / Sales \\\\ Invoicing / / EU / "));
        assertEquals("Accounts Payable/Q4", GroupPathSupport.normalizeGroup("Accounts Payable\\Q4"));
    }

    @Test
    void normalizeGroupRejectsTraversalControlCharsDepthAndLength() {
        assertThrows(IllegalArgumentException.class, () -> GroupPathSupport.normalizeGroup("."));
        assertThrows(IllegalArgumentException.class, () -> GroupPathSupport.normalizeGroup("Sales/../Admin"));
        assertThrows(IllegalArgumentException.class, () -> GroupPathSupport.normalizeGroup("Sales/./EU"));
        assertThrows(IllegalArgumentException.class, () -> GroupPathSupport.normalizeGroup("Sales\u0000Bad"));
        assertThrows(IllegalArgumentException.class, () -> GroupPathSupport.normalizeGroup("Sales\nBad"));

        String tooDeep = "a/b/c/d/e/f/g/h/i/j/k/l/m";
        assertThrows(IllegalArgumentException.class, () -> GroupPathSupport.normalizeGroup(tooDeep));

        String maxDepthOk = "a/b/c/d/e/f/g/h/i/j/k/l";
        assertEquals(maxDepthOk, GroupPathSupport.normalizeGroup(maxDepthOk));

        String tooLong = "x".repeat(GroupPathSupport.MAX_LENGTH + 1);
        assertThrows(IllegalArgumentException.class, () -> GroupPathSupport.normalizeGroup(tooLong));
    }

    @Test
    void packageSegmentAndPathConversionsSanitizeAndEscapeKeywords() {
        assertEquals(List.of(), GroupPathSupport.splitSegments(null));
        assertEquals(List.of("Sales", "Invoicing"), GroupPathSupport.splitSegments("Sales/Invoicing"));

        assertEquals("sales_ops", GroupPathSupport.toPackageSegment("Sales & Ops!"));
        assertEquals("_2026_reports", GroupPathSupport.toPackageSegment("2026 Reports"));
        assertEquals("default_", GroupPathSupport.toPackageSegment("default"));
        assertEquals("class_", GroupPathSupport.toPackageSegment("Class"));
        assertEquals("import_", GroupPathSupport.toPackageSegment("IMPORT"));
        assertEquals("lambda_", GroupPathSupport.toPackageSegment("lambda"));
        assertEquals("group", GroupPathSupport.toPackageSegment("!!!"));
        assertEquals("group", GroupPathSupport.toPackageSegment("   "));

        assertEquals(
                List.of("sales", "default_", "_2026"),
                GroupPathSupport.toPackageSegments("Sales/default/2026"));
        assertEquals("sales.default_._2026", GroupPathSupport.toJavaPackageSuffix("Sales/default/2026"));
        assertEquals("sales/default_/_2026", GroupPathSupport.toFolderSubpath("Sales/default/2026"));
        assertEquals("", GroupPathSupport.toJavaPackageSuffix(null));
        assertEquals("", GroupPathSupport.toFolderSubpath("   "));
    }

    @Test
    void extractGroupSubpathFromCodePathHandlesAllLanguagesAndKinds() {
        assertNull(GroupPathSupport.extractGroupSubpathFromCodePath(null));
        assertNull(GroupPathSupport.extractGroupSubpathFromCodePath("   "));
        assertNull(GroupPathSupport.extractGroupSubpathFromCodePath(
                "java/src/main/java/org/reldb/datasheet/workspace/forms/MyForm.java"));
        assertNull(GroupPathSupport.extractGroupSubpathFromCodePath(
                "java/src/main/java/org/reldb/datasheet/workspace/reports/MyReport.java"));
        assertNull(GroupPathSupport.extractGroupSubpathFromCodePath("python/forms/my_form.py"));
        assertNull(GroupPathSupport.extractGroupSubpathFromCodePath("js/reports/my-report.js"));
        assertNull(GroupPathSupport.extractGroupSubpathFromCodePath(
                "java/src/main/java/org/reldb/datasheet/workspace/hooks/sales/MyHook.java"));

        assertEquals("sales/invoicing", GroupPathSupport.extractGroupSubpathFromCodePath(
                "java/src/main/java/org/reldb/datasheet/workspace/forms/sales/invoicing/InvoiceForm.java"));
        assertEquals("finance", GroupPathSupport.extractGroupSubpathFromCodePath(
                "java/src/main/java/org/reldb/datasheet/workspace/reports/finance/SummaryReport.java"));
        assertEquals("sales/eu", GroupPathSupport.extractGroupSubpathFromCodePath(
                "python/forms/sales/eu/order_form.py"));
        assertEquals("ops/core", GroupPathSupport.extractGroupSubpathFromCodePath(
                "python/reports/ops/core/daily_report.py"));
        assertEquals("billing", GroupPathSupport.extractGroupSubpathFromCodePath(
                "js/forms/billing/invoice-form.js"));
        assertEquals("exec/q4", GroupPathSupport.extractGroupSubpathFromCodePath(
                "\\js\\reports\\exec\\q4\\board-pack.js"));
    }
}
