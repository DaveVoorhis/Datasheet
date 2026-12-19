package org.reldb.datasheet.plugins;

import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.FormCodeBehindPlugin;
import org.reldb.datasheet.cell.sdk.FormEventRequest;
import org.reldb.datasheet.cell.sdk.FormEventResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sample VBA-style code-behind for an Inventory form: lifecycle events, field-change validation,
 * button handlers ({@code btnApplyDiscount_Click}, {@code btnRestock_Click}) and save-time normalization.
 */
public class InventoryFormCodeBehindPlugin implements FormCodeBehindPlugin {

    private volatile CellContext ctx;

    @Override
    public String getName() {
        return "InventoryFormCodeBehindPlugin";
    }

    @Override
    public String getDescription() {
        return "Inventory form logic: low-stock highlighting, price validation, discount and restock buttons.";
    }

    @Override
    public void onAttach(CellContext context) {
        this.ctx = context;
    }

    @Override
    public FormEventResponse onOpen(FormEventRequest req) {
        return FormEventResponse.message("InventoryFormCodeBehindPlugin attached");
    }

    @Override
    public FormEventResponse onCurrent(FormEventRequest req) {
        Integer stock = req.getIntValue("stock");
        FormEventResponse.WidgetStatePatch patch;
        if (stock != null && stock < 50) {
            patch = FormEventResponse.WidgetStatePatch.ofStyle("Restock Now!", Map.of("borderColor", "#d97706"));
            return FormEventResponse.builder()
                    .widgetStates(Map.of("btnRestock", patch))
                    .message("Low stock: " + stock)
                    .messageLevel("info")
                    .build();
        }
        patch = FormEventResponse.WidgetStatePatch.ofStyle("Restock +10", Map.of());
        return FormEventResponse.builder().widgetStates(Map.of("btnRestock", patch)).build();
    }

    // Invoked via reflection by FormCodeBehindPlugin
    @SuppressWarnings("unused")
    public FormEventResponse price_Change(FormEventRequest req) {
        Double price = req.getNewValue() instanceof Number n ? Double.valueOf(n.doubleValue()) : req.getDoubleValue("price");
        if (price != null && price < 0) {
            return FormEventResponse.cancelWithFieldErrors(
                    "Price cannot be negative.", Map.of("price", "Price must be >= 0"));
        }
        return FormEventResponse.builder().clearFieldErrors(List.of("price")).build();
    }

    // Invoked via reflection by FormCodeBehindPlugin
    @SuppressWarnings("unused")
    public FormEventResponse btnApplyDiscount_Click(FormEventRequest req) {
        Double price = req.getDoubleValue("price");
        if (price == null || !Double.isFinite(price)) {
            return FormEventResponse.message("No price to discount", "warn");
        }
        double pct = 10.0;
        Object cfg = req.getConfig().get("discountPct");
        if (cfg instanceof Number n) {
            pct = n.doubleValue();
        } else if (cfg != null) {
            try {
                pct = Double.parseDouble(String.valueOf(cfg));
            } catch (NumberFormatException ignored) {
                // keep default
            }
        }
        if (!Double.isFinite(pct) || pct < 0.0 || pct > 100.0) {
            return FormEventResponse.message("Discount percentage must be between 0 and 100", "error");
        }
        double discounted = Math.round(price * (1.0 - pct / 100.0) * 100.0) / 100.0;
        return FormEventResponse.builder()
                .setValues(Map.of("price", discounted))
                .message("Applied " + (pct == Math.rint(pct) ? String.valueOf((long) pct) : String.valueOf(pct)) + "% discount")
                .messageLevel("ok")
                .build();
    }

    // Invoked via reflection by FormCodeBehindPlugin
    @SuppressWarnings("unused")
    public FormEventResponse btnRestock_Click(FormEventRequest req) {
        if (ctx == null) {
            return FormEventResponse.message("Form plugin is not attached to a CellContext", "error");
        }
        Integer stock = req.getIntValue("stock");
        String pk = (req.getPrimaryKey() != null && !req.getPrimaryKey().isBlank())
                ? req.getPrimaryKey()
                : req.getStringValue("id");
        if (stock == null || pk == null || pk.isBlank() || req.isNewRecord()) {
            return FormEventResponse.message("Save the record before restocking", "warn");
        }
        int delta = 10;
        Object cfg = req.getConfig().get("restockDelta");
        if (cfg instanceof Number n) {
            delta = n.intValue();
        }
        int next = stock + delta;
        String ds = req.getDatasourceId();
        String table = req.getTableName();
        ActionResponse res = ds != null && table != null
                ? ctx.updateRow(ds, table, pk, Map.of("stock", next))
                : ctx.updateRow(table, pk, Map.of("stock", next));
        if (res.isRejected()) {
            return FormEventResponse.message("Restock rejected: " + res.getReason(), "error");
        }
        return FormEventResponse.builder()
                .setValues(Map.of("stock", next))
                .commands(List.of(FormEventResponse.FormCommand.of("REFRESH")))
                .message("Restocked to " + next)
                .messageLevel("ok")
                .build();
    }

    @Override
    public FormEventResponse onBeforeSave(FormEventRequest req) {
        Double price = req.getDoubleValue("price");
        Integer stock = req.getIntValue("stock");
        Map<String, String> errors = new LinkedHashMap<>();
        if (price != null && price < 0) {
            errors.put("price", "Price must be >= 0");
        }
        if (stock != null && stock < 0) {
            errors.put("stock", "Stock must be >= 0");
        }
        if (!errors.isEmpty()) {
            return FormEventResponse.cancelWithFieldErrors("Invalid inventory values.", errors);
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (String f : List.of("sku", "name")) {
            String v = req.getStringValue(f);
            if (v != null && !v.equals(v.trim())) {
                normalized.put(f, v.trim());
            }
        }
        return normalized.isEmpty()
                ? FormEventResponse.ok()
                : FormEventResponse.builder().setValues(normalized).build();
    }
}
