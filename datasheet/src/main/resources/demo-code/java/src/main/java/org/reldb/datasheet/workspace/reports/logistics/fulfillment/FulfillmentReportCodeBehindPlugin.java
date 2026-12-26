package org.reldb.datasheet.workspace.reports.logistics.fulfillment;

import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.ReportCodeBehindPlugin;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sample report code-behind plugin enriching the {@code fulfillment-dispatch-sheet}
 * banded grid report with computed SLA risk flags and summary metadata.
 */
public class FulfillmentReportCodeBehindPlugin implements ReportCodeBehindPlugin {

    private volatile SiteContext ctx;

    @Override
    public String getName() {
        return "FulfillmentReportCodeBehindPlugin";
    }

    @Override
    public String getDescription() {
        return "Computes SLA risk flags (AT_RISK vs ON_TRACK) and summary metrics for active fulfillment shipments.";
    }

    @Override
    public void onAttach(SiteContext context) {
        this.ctx = context;
    }

    @Override
    public ReportEventResponse onBeforeExecute(ReportEventRequest request) {
        return ReportEventResponse.message(
                "Fulfillment dispatch report prepared by FulfillmentReportCodeBehindPlugin", "info");
    }

    @Override
    public ReportEventResponse onTransformRows(ReportEventRequest request) {
        List<Map<String, Object>> sourceRows = request == null ? List.of() : request.getRows();
        List<Map<String, Object>> enriched = new ArrayList<>(sourceRows.size());
        for (Map<String, Object> row : sourceRows) {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            String status = readString(copy, "status");
            int priority = readInt(copy, "priority_rating");
            String slaFlag = ("DELAYED".equalsIgnoreCase(status) || priority >= 5) ? "AT_RISK" : "ON_TRACK";
            copy.put("sla_flag", slaFlag);
            enriched.add(copy);
        }
        return ReportEventResponse.withRows(enriched);
    }

    @Override
    public ReportEventResponse onAfterEvaluate(ReportEventRequest request) {
        List<Map<String, Object>> rows = request == null ? List.of() : request.getRows();
        long atRiskCount = 0;
        for (Map<String, Object> row : rows) {
            if ("AT_RISK".equalsIgnoreCase(readString(row, "sla_flag"))) {
                atRiskCount++;
            }
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("generatedBy", getName());
        extra.put("atRiskCount", atRiskCount);
        return ReportEventResponse.builder()
                .statusCode(200)
                .summaryBarLabelOverride("Active Dispatch Totals (Fulfillment Code-Behind)")
                .extraVariables(extra)
                .build();
    }

    private static String readString(Map<String, Object> row, String key) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key) && e.getValue() != null) {
                return String.valueOf(e.getValue()).trim();
            }
        }
        return "";
    }

    private static int readInt(Map<String, Object> row, String key) {
        String raw = readString(row, key);
        if (raw.isEmpty()) {
            return 0;
        }
        try {
            return (int) Double.parseDouble(raw);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
