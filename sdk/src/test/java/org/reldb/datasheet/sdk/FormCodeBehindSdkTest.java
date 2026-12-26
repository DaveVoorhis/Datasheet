package org.reldb.datasheet.sdk;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormCodeBehindSdkTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @SuppressWarnings("unused")
    public static class SampleVbaFormPlugin implements FormCodeBehindPlugin {
        @Override
        public String getName() {
            return "SampleVbaFormPlugin";
        }

        @Override
        public String getDescription() {
            return "VBA convention test plugin";
        }

        @Override
        public void onAttach(SiteContext context) {
        }

        @Override
        public FormEventResponse onOpen(FormEventRequest request) {
            return FormEventResponse.message("opened:" + request.getFormId());
        }

        public FormEventResponse form_Current(FormEventRequest request) {
            return FormEventResponse.message("current:" + request.getRecordIndex());
        }

        public FormEventResponse price_Change(FormEventRequest request) {
            return FormEventResponse.builder()
                    .setValues(Map.of("total", 99.5))
                    .clearFieldErrors(List.of("price"))
                    .build();
        }

        public FormEventResponse btnCalc_Click(FormEventRequest request) {
            return FormEventResponse.builder()
                    .message("calculated")
                    .messageLevel("ok")
                    .commands(List.of(FormEventResponse.FormCommand.of("REFRESH")))
                    .build();
        }

        public FormEventResponse form_BeforeUpdate(FormEventRequest request) {
            return FormEventResponse.cancelWithFieldErrors("blocked", Map.of("sku", "Required"));
        }

        public FormEventResponse customActionHandler(FormEventRequest request) {
            return FormEventResponse.message("handler:" + request.getHandlerName());
        }
    }

    @Test
    void roundTripsFormEventDtosWithJackson() throws Exception {
        FormEventRequest req = FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.FIELD_CHANGE)
                .formId("inventory-form")
                .datasourceId("inventory")
                .tableName("Inventory")
                .widgetId("wPrice")
                .fieldName("price")
                .oldValue(10.0)
                .newValue(12.5)
                .values(Map.of(
                        "id", 1,
                        "price", 12.5,
                        "name", "Widget",
                        "active", true,
                        "flagNum", 1,
                        "flagYes", "yes",
                        "flagNo", "no",
                        "flagUnknown", "maybe"))
                .originalValues(Map.of("id", 1, "price", 10.0))
                .viewParams(Map.of("category", "Hardware"))
                .subforms(Map.of("lines", List.of(Map.of("qty", 3))))
                .newRecord(false)
                .dirty(true)
                .recordIndex(2)
                .recordCount(5)
                .primaryKey("1")
                .config(Map.of("taxRate", 0.2))
                .payload(Map.of("source", "ui"))
                .transactionId("tx-42")
                .build();

        String reqJson = MAPPER.writeValueAsString(req);
        FormEventRequest parsedReq = MAPPER.readValue(reqJson, FormEventRequest.class);
        assertEquals(FormEventRequest.EventType.FIELD_CHANGE, parsedReq.getEventType());
        assertEquals("inventory-form", parsedReq.getFormId());
        assertEquals(12.5, parsedReq.getDoubleValue("price"));
        assertEquals(1, parsedReq.getIntValue("id"));
        assertEquals("Widget", parsedReq.getStringValue("name"));
        assertNull(parsedReq.getStringValue("missing"));
        assertEquals(Boolean.TRUE, parsedReq.getBooleanValue("active"));
        assertEquals(Boolean.TRUE, parsedReq.getBooleanValue("flagNum"));
        assertEquals(Boolean.TRUE, parsedReq.getBooleanValue("flagYes"));
        assertEquals(Boolean.FALSE, parsedReq.getBooleanValue("flagNo"));
        assertNull(parsedReq.getBooleanValue("flagUnknown"));
        assertNull(parsedReq.getBooleanValue("missing"));
        assertEquals("0.2", parsedReq.configString("taxRate", "0"));
        assertEquals("default", parsedReq.configString("missing", "default"));
        assertTrue(parsedReq.isDirty());
        assertFalse(parsedReq.isNewRecord());
        assertEquals("tx-42", parsedReq.getTransactionId());

        FormEventResponse resp = FormEventResponse.builder()
                .statusCode(200)
                .cancel(false)
                .handled(true)
                .message("Updated")
                .messageLevel("ok")
                .setValues(Map.of("total", 15.0))
                .setViewParams(Map.of("category", "Hardware"))
                .fieldErrors(Map.of("notes", "Check notes"))
                .clearFieldErrors(List.of("price"))
                .widgetStates(Map.of("btnCalc", new FormEventResponse.WidgetStatePatch(
                        true, false, false, null, "Recalculated", null, "Tooltip", null, Map.of("color", "#fff"))))
                .focusTarget("total")
                .commands(List.of(FormEventResponse.FormCommand.of("OPEN_FORM", Map.of("formId", "summary"))))
                .output(Map.of("ok", true))
                .build();

        String respJson = MAPPER.writeValueAsString(resp);
        FormEventResponse parsedResp = MAPPER.readValue(respJson, FormEventResponse.class);
        assertTrue(parsedResp.isHandled());
        assertEquals(15.0, ((Number) parsedResp.getSetValues().get("total")).doubleValue());
        assertEquals("Hardware", parsedResp.getSetViewParams().get("category"));
        assertEquals("Recalculated", parsedResp.getWidgetStates().get("btnCalc").label());
        assertEquals("OPEN_FORM", parsedResp.getCommands().getFirst().type());
        assertEquals("summary", parsedResp.getCommands().getFirst().args().get("formId"));

        FormEventResponse.WidgetStatePatch styled = FormEventResponse.WidgetStatePatch.ofStyle(
                "Styled", Map.of("color", "#0f0"));
        assertEquals("Styled", styled.label());
        assertEquals("#0f0", styled.style().get("color"));
    }

    @Test
    void describesAndDispatchesVbaStyleAndTypedEvents() {
        SampleVbaFormPlugin plugin = new SampleVbaFormPlugin();

        FormEventResponse desc = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.DESCRIBE).build());
        assertEquals("VBA convention test plugin", desc.getDescription());
        assertNotNull(desc.getSupportedEvents());
        assertTrue(desc.getSupportedEvents().contains("FORM_OPEN"));
        assertTrue(desc.getSupportedEvents().contains("RECORD_CURRENT"));
        assertTrue(desc.getSupportedEvents().contains("FIELD_CHANGE"));
        assertTrue(desc.getSupportedEvents().contains("WIDGET_CLICK"));
        assertTrue(desc.getSupportedEvents().contains("BEFORE_SAVE"));
        assertTrue(desc.getHandlers().contains("btnCalc_Click"));
        assertTrue(desc.getHandlers().contains("price_Change"));

        FormEventResponse openResp = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.FORM_OPEN).formId("f1").build());
        assertEquals("opened:f1", openResp.getMessage());

        FormEventResponse curResp = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.RECORD_CURRENT).recordIndex(3).build());
        assertEquals("current:3", curResp.getMessage());

        FormEventResponse changeResp = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.FIELD_CHANGE).fieldName("PRICE").build());
        assertEquals(99.5, ((Number) changeResp.getSetValues().get("total")).doubleValue());

        FormEventResponse clickResp = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.WIDGET_CLICK).widgetId("btncalc").build());
        assertEquals("calculated", clickResp.getMessage());
        assertEquals("REFRESH", clickResp.getCommands().getFirst().type());

        FormEventResponse beforeSaveResp = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.BEFORE_SAVE).newRecord(false).build());
        assertTrue(beforeSaveResp.isCancel());
        assertEquals("Required", beforeSaveResp.getFieldErrors().get("sku"));

        FormEventResponse explicitResp = plugin.handleFormEvent(
                FormEventRequest.builder()
                        .eventType(FormEventRequest.EventType.CUSTOM)
                        .handlerName("customActionHandler")
                        .build());
        assertEquals("handler:customActionHandler", explicitResp.getMessage());

        FormEventResponse unimplementedResp = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.AFTER_DELETE).build());
        assertNull(unimplementedResp.getMessage());
        assertFalse(unimplementedResp.isCancel());
    }
}
