package example;

import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.SitePlugin;
import org.reldb.datasheet.sdk.TriggerEvent;

/**
 * Minimal GitOps governance hook blocking negative stock levels and >20% price jumps.
 */
public class StockGuardPlugin implements SitePlugin {

    @Override
    public String getName() {
        return "StockGuardPlugin";
    }

    @Override
    public void onAttach(SiteContext context) {
        // No startup state required.
    }

    @Override
    public ActionResponse handleTrigger(TriggerEvent event) {
        if ("stock".equalsIgnoreCase(event.getColumnName()) && event.getNewValue() != null && !event.getNewValue().isNull()) {
            if (event.getNewValue().asDouble() < 0) {
                return ActionResponse.reject("Stock cannot be negative");
            }
        }
        if ("price".equalsIgnoreCase(event.getColumnName())
                && event.getOldValue() != null && !event.getOldValue().isNull()
                && event.getNewValue() != null && !event.getNewValue().isNull()) {
            double oldPrice = event.getOldValue().asDouble();
            double newPrice = event.getNewValue().asDouble();
            if (newPrice < 0) {
                return ActionResponse.reject("Price cannot be negative");
            }
            if (oldPrice > 0 && Math.abs(newPrice - oldPrice) / oldPrice > 0.20) {
                return ActionResponse.reject("Price change exceeds 20% limit (" + oldPrice + " -> " + newPrice + ")");
            }
        }
        return ActionResponse.approve();
    }
}
