"""
Sample Python Datasheet Logic plugins for ds-runtime-python.
"""

import math
import re
import threading
from typing import Any, Dict

_SQL_IDENT_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")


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
            if new_val is not None:
                try:
                    numeric = float(new_val)
                except (TypeError, ValueError):
                    return {"status": "REJECTED", "reason": "Stock must be a valid number."}
                if not math.isfinite(numeric) or numeric < 0:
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
        table = str((request.get("queryParams") or {}).get("table", "Inventory")).strip()
        if not _SQL_IDENT_RE.fullmatch(table):
            return {
                "statusCode": 400,
                "headers": {"X-Datasheet-Runtime": "python"},
                "body": {"error": f"Invalid table identifier: {table}"},
            }
        qr = self.ctx.execute_query(f'SELECT COUNT(*) AS item_count, SUM(stock) AS total_stock FROM "{table}"')
        rows = qr.get("rows") or []
        summary = rows[0] if rows else {}
        return {
            "statusCode": 200,
            "headers": {"X-Datasheet-Runtime": "python"},
            "body": {
                "runtime": "python",
                "siteId": self.ctx.get_site_id(),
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
        if op in ("LIST_ROWS", "GET_ROW"):
            if table.lower() != "runtimemetrics":
                return {"statusCode": 404, "error": f"Unknown table: {table}"}
            try:
                factor = float((request.get("config") or {}).get("scale", 1.0))
                if not math.isfinite(factor):
                    factor = 1.0
            except (TypeError, ValueError):
                return {"statusCode": 400, "error": "Invalid numeric config 'scale'"}
            rows = [
                {"metric": "worker_uptime_s", "value": round(120.5 * factor, 2), "unit": "seconds"},
                {"metric": "queue_depth", "value": round(3.0 * factor, 2), "unit": "items"},
            ]
            if op == "GET_ROW":
                pk = str(request.get("primaryKey") if request.get("primaryKey") is not None else "")
                match = next((r for r in rows if r["metric"] == pk), None)
                return {"row": match} if match else {"statusCode": 404, "error": f"Not found: {pk}"}
            return {"columns": ["metric", "value", "unit"], "rows": rows}
        return {"statusCode": 403, "error": "PythonMetricsDatasourcePlugin is read-only"}


class PythonScratchpadDatasourcePlugin:
    READ_ONLY = False
    SUPPORTS_QUERY = False

    def __init__(self):
        self.ctx = None
        self._lock = threading.Lock()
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
            with self._lock:
                return {"columns": ["id", "label", "score"], "rows": [dict(v) for v in store.values()]}
        if op == "GET_ROW":
            raw_pk = request.get("primaryKey")
            pk = "" if raw_pk is None else str(raw_pk)
            if pk == "":
                return {"statusCode": 404, "error": "Missing primaryKey"}
            with self._lock:
                row = store.get(pk)
                return {"row": dict(row)} if row else {"statusCode": 404, "error": f"Not found: {pk}"}
        if op == "INSERT_ROW":
            vals = dict(request.get("values") or {})
            with self._lock:
                next_id = self._seqs[ds_id] + 1
                self._seqs[ds_id] = next_id
                row = {"id": next_id, "label": str(vals.get("label", "")), "score": vals.get("score", 0)}
                store[str(next_id)] = row
                return {"statusCode": 201, "row": dict(row), "affected": 1}
        if op == "UPDATE_ROW":
            raw_pk = request.get("primaryKey")
            pk = "" if raw_pk is None else str(raw_pk)
            vals = request.get("values") or {}
            allowed = ("label", "score")
            with self._lock:
                if pk not in store:
                    return {"statusCode": 404, "error": f"Not found: {pk}"}
                for k, v in vals.items():
                    if k in allowed:
                        store[pk][k] = v
                return {"affected": 1, "row": dict(store[pk])}
        if op == "DELETE_ROW":
            raw_pk = request.get("primaryKey")
            pk = "" if raw_pk is None else str(raw_pk)
            with self._lock:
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
            if not re.fullmatch(self.SEMVER_RE, cleaned):
                return {"statusCode": 422, "valid": False, "error": f"Invalid SEMVER value: '{val}'"}
            return {"valid": True, "normalizedValue": cleaned}
        if op == "FORMAT":
            if val is None or str(val).strip() == "":
                return {"valid": True, "formattedValue": ""}
            s = str(val).strip()
            if len(s) > 1 and s[0] in ("v", "V") and s[1].isdigit():
                s = s[1:]
            return {"valid": True, "formattedValue": f"v{s}"}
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
        if new_val is not None and str(new_val) != "":
            try:
                num = float(new_val)
            except (TypeError, ValueError):
                return {
                    "cancel": True,
                    "error": "Price must be a valid number.",
                    "fieldErrors": {"price": "Price must be a number"},
                }
            if not math.isfinite(num) or num < 0:
                return {
                    "cancel": True,
                    "error": "Price cannot be negative.",
                    "fieldErrors": {"price": "Price must be >= 0"},
                }
        return {"clearFieldErrors": ["price"]}

    def btn_restock_click(self, request: Dict[str, Any]) -> Dict[str, Any]:
        values = request.get("values") or {}
        raw_pk = request.get("primaryKey")
        pk = raw_pk if (raw_pk is not None and str(raw_pk) != "") else values.get("id")
        if request.get("isNewRecord") or pk is None or str(pk) == "":
            return {"message": "Save the record before restocking", "messageLevel": "warn"}
        try:
            delta = int((request.get("config") or {}).get("restockDelta", 10))
            next_stock = int(values.get("stock") if values.get("stock") is not None else 0) + delta
        except (TypeError, ValueError):
            return {"message": "Invalid stock or restockDelta value", "messageLevel": "error"}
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
        if values.get("price") is not None:
            try:
                p = float(values["price"])
                if not math.isfinite(p) or p < 0:
                    errors["price"] = "Price must be >= 0"
            except (TypeError, ValueError):
                errors["price"] = "Price must be a valid number"
        if values.get("stock") is not None:
            try:
                s = float(values["stock"])
                if not math.isfinite(s) or s < 0:
                    errors["stock"] = "Stock must be >= 0"
            except (TypeError, ValueError):
                errors["stock"] = "Stock must be a valid number"
        if errors:
            return {"cancel": True, "error": "Invalid inventory values.", "fieldErrors": errors}
        name = values.get("name")
        if isinstance(name, str) and name != name.strip():
            return {"setValues": {"name": name.strip()}}
        return {}
