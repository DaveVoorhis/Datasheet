package org.reldb.datasheet.workspace.hooks;

import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellPlugin;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.util.Locale;

/**
 * Editable cell-logic hook guarding Inventory.price inside the live code/ workspace.
 * Edit here in your IDE or inside Datasheet's Code Workbench to hot-reload live.
 */
public class PriceGuardPlugin implements CellPlugin {
    private static final double MAX_INCREASE_FACTOR = 1.20;
    private volatile CellContext ctx;

    @Override
    public String getName() {
        return "PriceGuardPlugin";
    }

    @Override
    public void onAttach(CellContext context) {
        this.ctx = context;
    }

    @Override
    public ActionResponse handleTrigger(TriggerEvent event) {
        if (event == null || event.getColumnName() == null) {
            return ActionResponse.approve();
        }
        if ("Price".equalsIgnoreCase(event.getColumnName())) {
            if (event.getNewValue() == null || event.getNewValue().isNull()) {
                return ActionResponse.reject("Price must not be null.");
            }
            double newPrice;
            try {
                newPrice = event.getNewValue().asDouble();
            } catch (NumberFormatException ex) {
                return ActionResponse.reject("Price must be a valid number.");
            }
            if (!Double.isFinite(newPrice)) {
                return ActionResponse.reject("Price must be a finite number.");
            }
            if (newPrice < 0) {
                return ActionResponse.reject("Price cannot be negative.");
            }
            if (event.getOldValue() != null && !event.getOldValue().isNull()) {
                double oldPrice;
                try {
                    oldPrice = event.getOldValue().asDouble();
                } catch (NumberFormatException ex) {
                    return ActionResponse.approve();
                }
                if (Double.isFinite(oldPrice) && oldPrice > 0 && newPrice > oldPrice * MAX_INCREASE_FACTOR) {
                    return ActionResponse.reject(String.format(
                            Locale.ROOT,
                            "Price increase exceeds 20%% limit (old: %.2f, proposed: %.2f).",
                            oldPrice, newPrice));
                }
            }
        }
        return ActionResponse.approve();
    }
}
