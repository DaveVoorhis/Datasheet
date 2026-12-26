"""Sample Python datasheet-logic hook inside the live code/ workspace."""

import math
from typing import Any, Dict


class PromoDiscountGuard:
    MAX_DISCOUNT = 0.40

    def get_name(self) -> str:
        return "PromoDiscountGuard"

    def handle_trigger(self, event: Dict[str, Any]) -> Dict[str, Any]:
        if not event:
            return {"status": "APPROVED"}
        col = str(event.get("columnName") or "").strip().lower()
        new_val = event.get("newValue")
        if new_val is None:
            return {"status": "APPROVED"}

        if col == "discount":
            try:
                discount = float(new_val)
            except (TypeError, ValueError):
                return {"status": "REJECTED", "reason": "Discount must be numeric."}
            if not math.isfinite(discount) or discount < 0.0:
                return {"status": "REJECTED", "reason": "Discount cannot be negative."}
            if discount > self.MAX_DISCOUNT:
                return {
                    "status": "REJECTED",
                    "reason": f"Discount {discount:.0%} exceeds maximum {self.MAX_DISCOUNT:.0%} policy.",
                }

        if col == "stock":
            try:
                stock = float(new_val)
            except (TypeError, ValueError):
                return {"status": "REJECTED", "reason": "Stock must be numeric."}
            if not math.isfinite(stock) or stock < 0.0:
                return {"status": "REJECTED", "reason": "Stock cannot be negative."}

        return {"status": "APPROVED"}
