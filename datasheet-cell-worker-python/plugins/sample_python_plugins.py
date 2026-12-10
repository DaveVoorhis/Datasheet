"""
Sample Python Cell Logic plugins for ds-runtime-python.
"""

from typing import Any, Dict


class PythonStockGuardPlugin:
    def __init__(self):
        self.ctx = None

    def get_name(self) -> str:
        return "PythonStockGuardPlugin"

    def on_attach(self, context: Any) -> None:
        self.ctx = context

    def handle_trigger(self, event: Dict[str, Any]) -> Dict[str, Any]:
        col = (event.get("columnName") or "").lower()
        if col == "stock":
            new_val = event.get("newValue")
            if new_val is not None and float(new_val) < 0:
                return {"status": "REJECTED", "reason": "Stock cannot be negative (enforced by PythonStockGuardPlugin)."}
        return {"status": "APPROVED"}


class PythonInventorySummaryPlugin:
    def __init__(self):
        self.ctx = None

    def get_name(self) -> str:
        return "PythonInventorySummaryPlugin"

    def on_attach(self, context: Any) -> None:
        self.ctx = context

    def handle_request(self, request: Dict[str, Any]) -> Dict[str, Any]:
        table = (request.get("queryParams") or {}).get("table", "Inventory")
        qr = self.ctx.execute_query(f"SELECT COUNT(*) AS item_count, SUM(stock) AS total_stock FROM {table}")
        rows = qr.get("rows") or []
        summary = rows[0] if rows else {}
        return {
            "statusCode": 200,
            "headers": {"X-Datasheet-Runtime": "python"},
            "body": {
                "runtime": "python",
                "cellId": self.ctx.get_cell_id(),
                "summary": summary,
            },
        }
