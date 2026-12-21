package org.reldb.datasheet.sdk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportCodeBehindSdkTest {

    public static class SampleVbaReportPlugin implements ReportCodeBehindPlugin {
        @Override
        public String getName() {
            return "SampleVbaReportPlugin";
        }

        @Override
        public String getDescription() {
            return "Sample report plugin with VBA-style handlers.";
        }

        @Override
        public void onAttach(CellContext context) {
        }

        @SuppressWarnings("unused")
        public ReportEventResponse report_BeforeExecute(ReportEventRequest req) {
            return ReportEventResponse.builder()
                    .titleOverride("Override: " + req.getReportTitle())
                    .setViewParams(Map.of("region", req.getParam("region") == null ? "ALL" : req.getParam("region")))
                    .build();
        }

        @SuppressWarnings("unused")
        public ReportEventResponse report_TransformRows(ReportEventRequest req) {
            List<Map<String, Object>> out = req.getRows().stream()
                    .map(r -> {
                        java.util.LinkedHashMap<String, Object> copy = new java.util.LinkedHashMap<>(r);
                        copy.put("tagged", true);
                        return (Map<String, Object>) copy;
                    })
                    .toList();
            return ReportEventResponse.withRows(out);
        }

        @Override
        public ReportEventResponse onAfterEvaluate(ReportEventRequest req) {
            return ReportEventResponse.builder()
                    .summaryBarLabelOverride("Rows: " + req.getSummary().get("totalRowCount"))
                    .headerOverrides(Map.of("rightText", "Confidential"))
                    .build();
        }

        @Override
        public ReportEventResponse onCustomAction(ReportEventRequest req) {
            return ReportEventResponse.message("Custom: " + req.configString("mode", "std"), "ok");
        }
    }

    @Test
    void dispatchesVbaAndTypedHandlersAndDescribesCapabilities() {
        SampleVbaReportPlugin plugin = new SampleVbaReportPlugin();

        ReportEventResponse desc = plugin.handleReportEvent(
                ReportEventRequest.builder().eventType(ReportEventRequest.EventType.DESCRIBE).build());
        assertTrue(desc.isSuccess());
        assertEquals("Sample report plugin with VBA-style handlers.", desc.getDescription());
        assertTrue(desc.getSupportedEvents().contains("BEFORE_EXECUTE"));
        assertTrue(desc.getSupportedEvents().contains("TRANSFORM_ROWS"));
        assertTrue(desc.getSupportedEvents().contains("AFTER_EVALUATE"));
        assertTrue(desc.getSupportedEvents().contains("CUSTOM"));
        assertTrue(desc.getHandlers().contains("report_BeforeExecute"));
        assertTrue(desc.getHandlers().contains("report_TransformRows"));

        ReportEventResponse before = plugin.handleReportEvent(ReportEventRequest.builder()
                .eventType(ReportEventRequest.EventType.BEFORE_EXECUTE)
                .reportTitle("Quarterly Sales")
                .build());
        assertEquals("Override: Quarterly Sales", before.getTitleOverride());
        assertEquals("ALL", before.getSetViewParams().get("region"));

        ReportEventResponse xform = plugin.handleReportEvent(ReportEventRequest.builder()
                .eventType(ReportEventRequest.EventType.TRANSFORM_ROWS)
                .rows(List.of(Map.of("id", 1, "amount", 42)))
                .build());
        assertEquals(1, xform.getRows().size());
        assertEquals(true, xform.getRows().getFirst().get("tagged"));

        ReportEventResponse after = plugin.handleReportEvent(ReportEventRequest.builder()
                .eventType(ReportEventRequest.EventType.AFTER_EVALUATE)
                .summary(Map.of("totalRowCount", 7))
                .build());
        assertEquals("Rows: 7", after.getSummaryBarLabelOverride());
        assertEquals("Confidential", after.getHeaderOverrides().get("rightText"));

        ReportEventResponse custom = plugin.handleReportEvent(ReportEventRequest.builder()
                .eventType(ReportEventRequest.EventType.CUSTOM)
                .config(Map.of("mode", "audit"))
                .build());
        assertEquals("Custom: audit", custom.getMessage());
        assertFalse(custom.isCancel());
    }

    @Test
    void jsonRoundTripsRequestAndResponse() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        ReportEventRequest req = ReportEventRequest.builder()
                .eventType(ReportEventRequest.EventType.TRANSFORM_ROWS)
                .reportId("sales-q1")
                .reportTitle("Sales Q1")
                .reportGroup("Sales/Quarterly")
                .viewParams(Map.of("year", "2026"))
                .rows(List.of(Map.of("sku", "A1", "qty", 3)))
                .config(Map.of("flag", true))
                .build();
        String reqJson = mapper.writeValueAsString(req);
        ReportEventRequest reqBack = mapper.readValue(reqJson, ReportEventRequest.class);
        assertEquals(ReportEventRequest.EventType.TRANSFORM_ROWS, reqBack.getEventType());
        assertEquals("sales-q1", reqBack.getReportId());
        assertEquals("Sales/Quarterly", reqBack.getReportGroup());
        assertEquals("2026", reqBack.getParam("YEAR"));
        assertEquals("A1", reqBack.getRows().getFirst().get("sku"));

        ReportEventResponse resp = ReportEventResponse.builder()
                .statusCode(200)
                .titleOverride("Updated")
                .headerOverrides(Map.of("leftText", "L"))
                .footerOverrides(Map.of("rightText", "R"))
                .sectionOverrides(Map.of("sec-1", Map.of("title", "New Title")))
                .extraVariables(Map.of("note", "ok"))
                .build();
        String respJson = mapper.writeValueAsString(resp);
        ReportEventResponse respBack = mapper.readValue(respJson, ReportEventResponse.class);
        assertTrue(respBack.isSuccess());
        assertEquals("Updated", respBack.getTitleOverride());
        assertEquals("L", respBack.getHeaderOverrides().get("leftText"));
        assertEquals("R", respBack.getFooterOverrides().get("rightText"));
        assertEquals("New Title", respBack.getSectionOverrides().get("sec-1").get("title"));
        assertEquals("ok", respBack.getExtraVariables().get("note"));
    }
}
