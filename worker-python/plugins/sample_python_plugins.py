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


class PythonMetricsDatasourcePlugin:
    READ_ONLY = True
    SUPPORTS_QUERY = False

    def __init__(self):
        self.ctx = None

    def get_name(self) -> str:
        return "PythonMetricsDatasourcePlugin"

    def is_read_only(self) -> bool:
        return True

    def on_attach(self, context: Any) -> None:
        self.ctx = context

    def handle_datasource(self, request: Dict[str, Any]) -> Dict[str, Any]:
        op = str(request.get("operation") or "LIST_TABLES").upper()
        table = request.get("tableName") or "RuntimeMetrics"
        ds_id = request.get("datasourceId") or "prog:py-metrics"
        if op == "LIST_TABLES":
            return {"tables": ["RuntimeMetrics"], "readOnly": True, "supportsQuery": False}
        if op == "INSPECT_TABLE":
            if table.lower() != "runtimemetrics":
                return {"statusCode": 404, "error": f"Unknown table: {table}"}
            return {
                "readOnly": True,
                "tableMetadata": {
                    "datasourceId": ds_id,
                    "tableName": "RuntimeMetrics",
                    "tableType": "PROGRAMMATIC_VIRTUAL",
                    "primaryKeyColumns": ["metric"],
                    "columns": [
                        {"name": "metric", "nativeType": "STRING", "datasheetType": "STRING", "nullable": False, "primaryKey": True, "editable": False},
                        {"name": "value", "nativeType": "DECIMAL", "datasheetType": "DECIMAL", "nullable": False, "primaryKey": False, "editable": False},
                        {"name": "unit", "nativeType": "STRING", "datasheetType": "STRING", "nullable": False, "primaryKey": False, "editable": False},
                    ],
                },
            }
        if op == "LIST_ROWS":
            if table.lower() != "runtimemetrics":
                return {"statusCode": 404, "error": f"Unknown table: {table}"}
            factor = float((request.get("config") or {}).get("scale", 1.0))
            rows = [
                {"metric": "worker_uptime_s", "value": round(120.5 * factor, 2), "unit": "seconds"},
                {"metric": "queue_depth", "value": round(3.0 * factor, 2), "unit": "items"},
            ]
            return {"columns": ["metric", "value", "unit"], "rows": rows}
        return {"statusCode": 403, "error": "PythonMetricsDatasourcePlugin is read-only"}


class PythonScratchpadDatasourcePlugin:
    READ_ONLY = False
    SUPPORTS_QUERY = False

    def __init__(self):
        self.ctx = None
        self._stores: Dict[str, Dict[str, Dict[str, Any]]] = {}
        self._seqs: Dict[str, int] = {}

    def get_name(self) -> str:
        return "PythonScratchpadDatasourcePlugin"

    def is_read_only(self) -> bool:
        return False

    def on_attach(self, context: Any) -> None:
        self.ctx = context

    def _store(self, ds_id: str) -> Dict[str, Dict[str, Any]]:
        if ds_id not in self._stores:
            self._seqs[ds_id] = 1
            self._stores[ds_id] = {
                "1": {"id": 1, "label": "Initial Python Note", "score": 10}
            }
        return self._stores[ds_id]

    def handle_datasource(self, request: Dict[str, Any]) -> Dict[str, Any]:
        op = str(request.get("operation") or "LIST_TABLES").upper()
        table = request.get("tableName") or "Scratchpad"
        ds_id = request.get("datasourceId") or "prog:py-scratchpad"
        if op == "LIST_TABLES":
            return {"tables": ["Scratchpad"], "readOnly": False, "supportsQuery": False}
        if table.lower() != "scratchpad":
            return {"statusCode": 404, "error": f"Unknown table: {table}"}
        store = self._store(ds_id)
        if op == "INSPECT_TABLE":
            return {
                "readOnly": False,
                "tableMetadata": {
                    "datasourceId": ds_id,
                    "tableName": "Scratchpad",
                    "tableType": "PROGRAMMATIC_VIRTUAL",
                    "primaryKeyColumns": ["id"],
                    "columns": [
                        {"name": "id", "nativeType": "INTEGER", "datasheetType": "INTEGER", "nullable": False, "primaryKey": True, "editable": False},
                        {"name": "label", "nativeType": "STRING", "datasheetType": "STRING", "nullable": False, "primaryKey": False, "editable": True},
                        {"name": "score", "nativeType": "INTEGER", "datasheetType": "INTEGER", "nullable": True, "primaryKey": False, "editable": True},
                    ],
                },
            }
        if op == "LIST_ROWS":
            return {"columns": ["id", "label", "score"], "rows": [dict(v) for v in store.values()]}
        if op == "GET_ROW":
            pk = str(request.get("primaryKey") or "")
            row = store.get(pk)
            return {"row": dict(row)} if row else {"statusCode": 404, "error": f"Not found: {pk}"}
        if op == "INSERT_ROW":
            vals = dict(request.get("values") or {})
            next_id = self._seqs[ds_id] + 1
            self._seqs[ds_id] = next_id
            row = {"id": next_id, "label": vals.get("label", ""), "score": vals.get("score", 0)}
            store[str(next_id)] = row
            return {"statusCode": 201, "row": dict(row), "affected": 1}
        if op == "UPDATE_ROW":
            pk = str(request.get("primaryKey") or "")
            if pk not in store:
                return {"statusCode": 404, "error": f"Not found: {pk}"}
            vals = request.get("values") or {}
            for k, v in vals.items():
                if k != "id":
                    store[pk][k] = v
            return {"affected": 1, "row": dict(store[pk])}
        if op == "DELETE_ROW":
            pk = str(request.get("primaryKey") or "")
            if pk not in store:
                return {"statusCode": 404, "error": f"Not found: {pk}"}
            del store[pk]
            return {"affected": 1}
        return {"statusCode": 400, "error": f"Unsupported operation: {op}"}


class PythonSemverTypePlugin:
    """Sample Python DatasheetTypePlugin defining a SEMVER fundamental type."""

    SEMVER_RE = r"^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?$"

    def get_name(self) -> str:
        return "PythonSemverTypePlugin"

    def on_attach(self, context: Any) -> None:
        self.ctx = context

    def handle_type(self, request: Dict[str, Any]) -> Dict[str, Any]:
        import re
        op = str(request.get("operation") or "DESCRIBE").upper()
        definition = {
            "name": "SEMVER",
            "baseType": "STRING",
            "description": "Semantic Version 2.0.0 string (Python-backed)",
            "defaultSqlType": "VARCHAR(64)",
            "maxLength": 64,
            "pattern": self.SEMVER_RE,
            "placeholder": "1.2.3",
            "inputHint": "text",
            "align": "left",
        }
        if op == "DESCRIBE":
            return {"definition": definition, "definitions": [definition]}
        val = request.get("value")
        if op in ("VALIDATE", "PARSE"):
            if val is None or str(val).strip() == "":
                return {"valid": True, "normalizedValue": None}
            cleaned = str(val).strip()
            if cleaned.startswith("v") and len(cleaned) > 1 and cleaned[1].isdigit():
                cleaned = cleaned[1:]
            if not re.match(self.SEMVER_RE, cleaned):
                return {"statusCode": 422, "valid": False, "error": f"Invalid SEMVER value: '{val}'"}
            return {"valid": True, "normalizedValue": cleaned}
        if op == "FORMAT":
            return {"valid": True, "formattedValue": "" if val is None else f"v{str(val).strip().lstrip('v')}"}
        return {"statusCode": 400, "valid": False, "error": f"Unsupported operation: {op}"}


class PythonInventoryFormCodeBehindPlugin:
    """Sample Python form code-behind (VBA-style naming by convention)."""

    DESCRIPTION = "Python inventory form logic: price validation, restock button, save-time checks."

    def __init__(self):
        self.ctx = None

    def get_name(self) -> str:
        return "PythonInventoryFormCodeBehindPlugin"

    def on_attach(self, context: Any) -> None:
        self.ctx = context

    def on_current(self, request: Dict[str, Any]) -> Dict[str, Any]:
        stock = (request.get("values") or {}).get("stock")
        low = stock is not None and float(stock) < 50
        return {
            "widgetStates": {"btnRestock": {"label": "Restock Now!" if low else "Restock +10"}},
        }

    def price_change(self, request: Dict[str, Any]) -> Dict[str, Any]:
        new_val = request.get("newValue")
        if new_val is not None and str(new_val) != "" and float(new_val) < 0:
            return {
                "cancel": True,
                "error": "Price cannot be negative.",
                "fieldErrors": {"price": "Price must be >= 0"},
            }
        return {"clearFieldErrors": ["price"]}

    def btn_restock_click(self, request: Dict[str, Any]) -> Dict[str, Any]:
        values = request.get("values") or {}
        pk = request.get("primaryKey") or values.get("id")
        if request.get("isNewRecord") or pk is None:
            return {"message": "Save the record before restocking", "messageLevel": "warn"}
        delta = int((request.get("config") or {}).get("restockDelta", 10))
        next_stock = int(values.get("stock") or 0) + delta
        res = self.ctx.update_row(
            request.get("tableName"), str(pk), {"stock": next_stock}, request.get("datasourceId"))
        if str(res.get("status", "")).upper() == "REJECTED":
            return {"message": f"Restock rejected: {res.get('reason')}", "messageLevel": "error"}
        return {
            "setValues": {"stock": next_stock},
            "commands": [{"type": "REFRESH"}],
            "message": f"Restocked to {next_stock}",
            "messageLevel": "ok",
        }

    def on_before_save(self, request: Dict[str, Any]) -> Dict[str, Any]:
        values = request.get("values") or {}
        errors = {}
        if values.get("price") is not None and float(values["price"]) < 0:
            errors["price"] = "Price must be >= 0"
        if values.get("stock") is not None and float(values["stock"]) < 0:
            errors["stock"] = "Stock must be >= 0"
        if errors:
            return {"cancel": True, "error": "Invalid inventory values.", "fieldErrors": errors}
        name = values.get("name")
        if isinstance(name, str) and name != name.strip():
            return {"setValues": {"name": name.strip()}}
        return {}
