package org.reldb.datasheet.cell.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.cell.engine.code.CodeWorkspaceManager;
import org.reldb.datasheet.cell.engine.util.FileTreeSupport;
import org.reldb.datasheet.cell.engine.util.HtmlXmlEscaper;
import org.reldb.datasheet.cell.engine.util.UrlPathSupport;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellUri;
import org.reldb.datasheet.cell.sdk.CellValue;
import org.reldb.datasheet.cell.sdk.FormCodeBehindPlugin;
import org.reldb.datasheet.cell.sdk.FormEventRequest;
import org.reldb.datasheet.cell.sdk.FormEventResponse;
import org.reldb.datasheet.cell.sdk.SemanticVersion;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReliabilityAndBugfixTest {

    @Test
    void cellValueAsDecimalPreservesIntegralPrecisionAndRejectsNonFinite() {
        long large = 9_007_199_254_740_993L; // > 2^53
        assertEquals(BigDecimal.valueOf(large), CellValue.of(large).asDecimal());

        BigInteger huge = new BigInteger("123456789012345678901234567890");
        assertEquals(new BigDecimal(huge), CellValue.of(huge).asDecimal());

        assertThrows(NumberFormatException.class, () -> CellValue.of(Double.NaN).asDecimal());
        assertThrows(NumberFormatException.class, () -> CellValue.of(Double.POSITIVE_INFINITY).asDecimal());
        assertThrows(NumberFormatException.class, () -> CellValue.of(Float.NEGATIVE_INFINITY).asDecimal());
    }

    @Test
    void cellUriEncodesSpacesAsPercent20AndPreservesPlusOnDecode() {
        CellUri built = CellUri.forTable("cell-1", "files", "my report+v1.csv");
        String encoded = built.toString();
        assertTrue(encoded.contains("my%20report%2Bv1.csv"), "Expected %20 and %2B, got: " + encoded);
        assertEquals(List.of("files", "my report+v1.csv"), CellUri.parse(encoded).getSegments());
        assertEquals(List.of("files", "my report+v1.csv"),
                CellUri.parse("ds://cell-1/files/my%20report+v1.csv").getSegments());
    }

    @Test
    void semanticVersionRejectsInvalidWhitespaceAndIntegerOverflow() {
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.parse("1. 2.3"));
        assertThrows(IllegalArgumentException.class, () -> SemanticVersion.of(1, 2, 3, "alpha ", null));
        assertThrows(ArithmeticException.class,
                () -> SemanticVersion.of(Integer.MAX_VALUE, 0, 0).nextMajor());
    }

    @Test
    void sharedUtilitiesHandleUnicodeEscapingAndAtomicWrites(@TempDir Path tempDir) throws Exception {
        assertEquals("&lt;script&gt;&quot;&#39;&amp;", HtmlXmlEscaper.escapeHtml("<script>\"'&\u0000"));
        assertEquals("#0f172a", HtmlXmlEscaper.sanitizeHexColor("url(javascript:alert(1))", "#0f172a"));
        assertEquals("a b+c", UrlPathSupport.decodePathSegment("a%20b+c"));

        Path out = tempDir.resolve("nested/data.txt");
        FileTreeSupport.writeStringAtomically(out, "hello-utf8-é", StandardCharsets.UTF_8);
        assertEquals("hello-utf8-é", Files.readString(out, StandardCharsets.UTF_8));
    }

    static final class SampleCodeBehind implements FormCodeBehindPlugin {
        @Override
        public String getName() {
            return "SampleCodeBehind";
        }

        @Override
        public void onAttach(CellContext context) {
            // no-op for unit test
        }

        // Invoked via reflection by FormCodeBehindPlugin
        @SuppressWarnings("unused")
        public FormEventResponse customBtn_Click(FormEventRequest request) {
            return FormEventResponse.handled("clicked");
        }
    }

    @Test
    void formCodeBehindSkipsReservedMethodsAndDispatchesCustomHandler() {
        SampleCodeBehind plugin = new SampleCodeBehind();
        FormEventRequest req = FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.CUSTOM)
                .formId("f1")
                .handlerName("toString")
                .build();
        FormEventResponse reserved = plugin.handleFormEvent(req);
        assertTrue(reserved.isSuccess());
        assertNotEquals("clicked", reserved.getMessage());

        FormEventRequest clickReq = FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.CUSTOM)
                .formId("f1")
                .handlerName("customBtn_Click")
                .build();
        FormEventResponse clicked = plugin.handleFormEvent(clickReq);
        assertEquals("clicked", clicked.getMessage());
    }

    @Test
    void priceGuardPluginHandlesNonFiniteAndNonNumericOldPrice(@TempDir Path tempDir) {
        try (CodeWorkspaceManager cwm = new CodeWorkspaceManager("jvm-inprocess", false)) {
            cwm.activateWorkspace("test", tempDir.resolve("code"), null);
            DemoBootstrapper.seedDemoCodeWorkspace(cwm);
            var plugin = cwm.resolveJavaPlugin("PriceGuardPlugin", null);
            assertNotNull(plugin, "Expected PriceGuardPlugin in seeded code/ workspace");

            TriggerEvent nanEvent = TriggerEvent.builder()
                    .datasourceId("inv")
                    .tableName("Inventory")
                    .rowKey("1")
                    .columnName("Price")
                    .oldValue(CellValue.of(10.0))
                    .newValue(CellValue.of(Double.NaN))
                    .build();
            ActionResponse nanResp = plugin.handleTrigger(nanEvent);
            assertTrue(nanResp.isRejected());

            TriggerEvent badOldEvent = TriggerEvent.builder()
                    .datasourceId("inv")
                    .tableName("Inventory")
                    .rowKey("1")
                    .columnName("Price")
                    .oldValue(CellValue.of("not-a-number"))
                    .newValue(CellValue.of(12.0))
                    .build();
            ActionResponse badOldResp = plugin.handleTrigger(badOldEvent);
            assertTrue(badOldResp.isApproved());

            TriggerEvent tooHighEvent = TriggerEvent.builder()
                    .datasourceId("inv")
                    .tableName("Inventory")
                    .rowKey("1")
                    .columnName("Price")
                    .oldValue(CellValue.of(10.0))
                    .newValue(CellValue.of(15.0))
                    .build();
            ActionResponse tooHighResp = plugin.handleTrigger(tooHighEvent);
            assertTrue(tooHighResp.isRejected());
        }
    }
}
