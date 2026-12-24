package org.reldb.datasheet.workspace.reports.logistics.fulfillment;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FulfillmentReportCodeBehindPluginTest {

    @Test
    void describesAndEnrichesShipmentRowsWithSlaFlag() {
        FulfillmentReportCodeBehindPlugin plugin = new FulfillmentReportCodeBehindPlugin();
        assertEquals("FulfillmentReportCodeBehindPlugin", plugin.getName());

        ReportEventResponse described = plugin.handleReportEvent(
                ReportEventRequest.builder().eventType(ReportEventRequest.EventType.DESCRIBE).build());
        assertEquals(200, described.getStatusCode());
        assertTrue(described.getSupportedEvents().contains("BEFORE_EXECUTE"));
        assertTrue(described.getSupportedEvents().contains("TRANSFORM_ROWS"));
        assertTrue(described.getSupportedEvents().contains("AFTER_EVALUATE"));

        ReportEventResponse before = plugin.handleReportEvent(
                ReportEventRequest.builder().eventType(ReportEventRequest.EventType.BEFORE_EXECUTE).build());
        assertNotNull(before.getMessage());

        List<Map<String, Object>> inputRows = List.of(
                Map.of("tracking_number", "SHP-1", "status", "DELAYED", "priority_rating", 5),
                Map.of("tracking_number", "SHP-2", "status", "IN_TRANSIT", "priority_rating", 3));
        ReportEventResponse transformed = plugin.handleReportEvent(
                ReportEventRequest.builder()
                        .eventType(ReportEventRequest.EventType.TRANSFORM_ROWS)
                        .rows(inputRows)
                        .build());
        assertEquals("AT_RISK", transformed.getRows().get(0).get("sla_flag"));
        assertEquals("ON_TRACK", transformed.getRows().get(1).get("sla_flag"));

        ReportEventResponse after = plugin.handleReportEvent(
                ReportEventRequest.builder()
                        .eventType(ReportEventRequest.EventType.AFTER_EVALUATE)
                        .rows(transformed.getRows())
                        .build());
        assertEquals("Active Dispatch Totals (Fulfillment Code-Behind)", after.getSummaryBarLabelOverride());
        assertEquals(1L, ((Number) after.getExtraVariables().get("atRiskCount")).longValue());
    }
}
