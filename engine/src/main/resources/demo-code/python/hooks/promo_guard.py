"""Sample Python cell-logic hook inside the live code/ workspace."""

from typing import Any, Dict


class PromoDiscountGuard:
    def get_name(self) -> str:
        return "PromoDiscountGuard"

    def handle_trigger(self, event: Dict[str, Any]) -> Dict[str, Any]:
        return {"status": "APPROVED"}
