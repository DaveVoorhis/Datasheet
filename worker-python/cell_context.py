"""
REST/HTTP-backed CellContext membrane client for Python Cell Logic plugins (ds-runtime-python).
"""

import json
import os
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Dict, List, Optional


_UNSET: Any = object()


class RestCellContext:
    def __init__(
        self,
        cell_id: str,
        cell_api_base_url: str,
        default_datasource_id: Optional[str] = None,
        auth_token: Any = _UNSET,
    ):
        self.cell_id = cell_id
        self.cell_api_base_url = cell_api_base_url.rstrip("/")
        self.default_datasource_id = default_datasource_id
        self.auth_token = os.environ.get("DATASHEET_AUTH_TOKEN") if auth_token is _UNSET else auth_token
        self.active_transaction_id: Optional[str] = None

    def get_cell_id(self) -> str:
        return self.cell_id

    def join_transaction(self, tx_id: Optional[str]) -> None:
        self.active_transaction_id = tx_id

    def get_active_transaction_id(self) -> Optional[str]:
        return self.active_transaction_id

    def execute_query(
        self,
        sql: str,
        params: Optional[List[Any]] = None,
        datasource_id: Optional[str] = None,
    ) -> Dict[str, Any]:
        ds_id = self._resolve_ds(datasource_id)
        payload: Dict[str, Any] = {
            "sql": sql,
            "params": params if params is not None else [],
        }
        if self.active_transaction_id:
            payload["transactionId"] = self.active_transaction_id
        if ds_id.lower().startswith("ds:"):
            path = f"/api/v1/ds/{self._encode(ds_id[3:])}/query"
        elif ds_id.lower().startswith("prog:"):
            path = f"/api/v1/programmatic/{self._encode(ds_id[5:])}/query"
        elif ds_id.strip().lower() == "views":
            path = "/api/v1/views/query"
        else:
            path = f"/api/v1/datasources/{self._encode(ds_id)}/query"
        status, data = self._request("POST", path, payload)
        if status >= 400:
            raise RuntimeError(f"Cell API query failed ({status}): {data}")
        return data

    def get_table_metadata(
        self,
        table_name: str,
        datasource_id: Optional[str] = None,
    ) -> Dict[str, Any]:
        ds_id = self._resolve_ds(datasource_id)
        if ds_id.lower().startswith("rest:"):
            path = f"/api/v1/rest/{self._encode(ds_id[5:])}/resources/{self._encode(table_name)}/schema"
        elif ds_id.lower().startswith("ds:"):
            path = f"/api/v1/ds/{self._encode(ds_id[3:])}/tables/{self._encode(table_name)}/schema"
        elif ds_id.lower().startswith("prog:"):
            path = f"/api/v1/programmatic/{self._encode(ds_id[5:])}/tables/{self._encode(table_name)}/schema"
        elif ds_id.lower().startswith("file:"):
            path = f"/api/v1/files/{self._encode(ds_id[5:])}/tables/{self._encode(table_name)}/schema"
        elif ds_id.strip().lower() == "views":
            path = f"/api/v1/views/{self._encode(table_name)}/schema"
        else:
            path = f"/api/v1/datasources/{self._encode(ds_id)}/tables/{self._encode(table_name)}/schema"
        status, data = self._request("GET", path)
        if status >= 400:
            raise RuntimeError(f"Cell API schema lookup failed ({status}): {data}")
        return data

    def insert_row(
        self,
        table_name: str,
        values: Dict[str, Any],
        datasource_id: Optional[str] = None,
    ) -> Dict[str, Any]:
        ds_id = self._resolve_ds(datasource_id)
        path = self._row_collection_path(ds_id, table_name)
        return self._send_guarded_mutation("POST", path, values)

    def update_row(
        self,
        table_name: str,
        row_key: str,
        updates: Dict[str, Any],
        datasource_id: Optional[str] = None,
    ) -> Dict[str, Any]:
        ds_id = self._resolve_ds(datasource_id)
        path = f"{self._row_collection_path(ds_id, table_name)}/{self._encode(str(row_key))}"
        return self._send_guarded_mutation("PATCH", path, updates)

    def delete_row(
        self,
        table_name: str,
        row_key: str,
        datasource_id: Optional[str] = None,
    ) -> Dict[str, Any]:
        ds_id = self._resolve_ds(datasource_id)
        path = f"{self._row_collection_path(ds_id, table_name)}/{self._encode(str(row_key))}"
        return self._send_guarded_mutation("DELETE", path)

    def call_remote_cell(
        self,
        cell_uri: str,
        function_name: str,
        payload: Any = None,
    ) -> Dict[str, Any]:
        body: Dict[str, Any] = {
            "cellUri": cell_uri,
            "function": function_name,
            "payload": payload,
        }
        if self.active_transaction_id:
            body["transactionId"] = self.active_transaction_id
        status, data = self._request("POST", "/api/v1/peers/call", body)
        if isinstance(data, dict):
            return data
        return {"statusCode": status, "success": status < 400, "body": data}

    def call_endpoint(
        self,
        method: str,
        cell_uri: str,
        query_params: Optional[Dict[str, str]] = None,
        payload: Any = None,
    ) -> Dict[str, Any]:
        body: Dict[str, Any] = {
            "method": (method or "GET").upper(),
            "cellUri": cell_uri,
        }
        if query_params:
            body["queryParams"] = query_params
        if payload is not None:
            body["payload"] = payload
        if self.active_transaction_id:
            body["transactionId"] = self.active_transaction_id
        status, data = self._request("POST", "/api/v1/peers/request", body)
        if isinstance(data, dict):
            return data
        return {"statusCode": status, "success": status < 400, "body": data}

    def _send_guarded_mutation(
        self,
        method: str,
        path: str,
        payload: Optional[Dict[str, Any]] = None,
    ) -> Dict[str, Any]:
        status, parsed = self._request(method, path, payload)
        if not isinstance(parsed, dict):
            parsed = {"raw": parsed}
        if status == 422 or str(parsed.get("status", "")).upper() == "REJECTED":
            return {
                "status": "REJECTED",
                "reason": parsed.get("reason") or str(parsed),
            }
        if status >= 400:
            return {
                "status": "REJECTED",
                "reason": parsed.get("error") or f"Mutation failed ({status})",
            }
        return {
            "status": "APPROVED",
            "modifiedValue": parsed.get("row"),
            "metadata": parsed,
        }

    def _row_collection_path(self, ds_id: str, table_name: str) -> str:
        if ds_id.lower().startswith("rest:"):
            return f"/api/v1/rest/{self._encode(ds_id[5:])}/resources/{self._encode(table_name)}/rows"
        if ds_id.lower().startswith("ds:"):
            return f"/api/v1/ds/{self._encode(ds_id[3:])}/tables/{self._encode(table_name)}/rows"
        if ds_id.lower().startswith("prog:"):
            return f"/api/v1/programmatic/{self._encode(ds_id[5:])}/tables/{self._encode(table_name)}/rows"
        if ds_id.lower().startswith("file:"):
            return f"/api/v1/files/{self._encode(ds_id[5:])}/tables/{self._encode(table_name)}/rows"
        if ds_id.strip().lower() == "views":
            return f"/api/v1/views/{self._encode(table_name)}/rows"
        return f"/api/v1/datasources/{self._encode(ds_id)}/tables/{self._encode(table_name)}/rows"

    def _resolve_ds(self, datasource_id: Optional[str]) -> str:
        resolved = datasource_id or self.default_datasource_id
        if not resolved:
            raise ValueError("No default datasource configured for this execution context")
        return resolved

    def _request(self, method: str, path: str, payload: Any = None) -> tuple[int, Any]:
        url = self.cell_api_base_url + path
        headers = {"Accept": "application/json"}
        data_bytes = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            data_bytes = json.dumps(payload).encode("utf-8")
        if self.active_transaction_id:
            headers["X-Datasheet-Tx"] = self.active_transaction_id
        if self.auth_token:
            headers["Authorization"] = f"Bearer {self.auth_token}"
        req = urllib.request.Request(url, data=data_bytes, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=15) as resp:
                raw = resp.read().decode("utf-8")
                return resp.status, json.loads(raw) if raw else {}
        except urllib.error.HTTPError as err:
            raw = err.read().decode("utf-8")
            try:
                parsed = json.loads(raw) if raw else {}
            except Exception:
                parsed = {"error": raw}
            return err.code, parsed

    @staticmethod
    def _encode(value: str) -> str:
        return urllib.parse.quote(value, safe="")
