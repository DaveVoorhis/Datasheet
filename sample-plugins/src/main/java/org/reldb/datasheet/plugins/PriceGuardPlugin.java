package org.reldb.datasheet.plugins;

import lombok.AccessLevel;
import lombok.Getter;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellPlugin;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.util.Locale;

/**
 * Sample Cell Logic plugin from the Datasheet design specification.
 *
 * <p>Intercepts updates to a {@code Price} column and rejects any price increase
 * exceeding 20%, or any negative price.</p>
 */
public class PriceGuardPlugin implements CellPlugin {

    private static final double MAX_INCREASE_FACTOR = 1.20;

    @Getter(AccessLevel.PROTECTED)
    private CellContext context;

    @Override
    public String getName() {
        return "PriceGuardPlugin";
    }

    @Override
    public void onAttach(CellContext context) {
        this.context = context;
    }

    @Override
    public ActionResponse handleTrigger(TriggerEvent event) {
        if (event == null || event.getColumnName() == null) {
            return ActionResponse.approve();
        }
        if ("Price".equalsIgnoreCase(event.getColumnName())) {
            if (event.getNewValue().isNull()) {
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
            if (!event.getOldValue().isNull()) {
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
