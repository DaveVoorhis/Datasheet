"""
REST/HTTP-backed SiteContext membrane client for Python Datasheet Logic plugins (ds-runtime-python).
"""

import collections
import json
import os
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Dict, List, Optional, Tuple


_UNSET: Any = object()


class RestSiteContext:
    def __init__(
        self,
        site_id: str,
        site_api_base_url: str,
        default_datasource_id: Optional[str] = None,
        auth_token: Any = _UNSET,
        dry_run: bool = False,
    ):
        self.site_id = site_id
        self.site_api_base_url = site_api_base_url.rstrip("/")
        self.default_datasource_id = default_datasource_id
        self.auth_token = os.environ.get("DATASHEET_AUTH_TOKEN") if auth_token is _UNSET else auth_token
        self.dry_run = bool(dry_run)
        self.active_transaction_id: Optional[str] = None
        self._etag_cache: collections.OrderedDict[str, Tuple[str, Any, Dict[str, str]]] = collections.OrderedDict()
        self._max_cache_entries = 256

    def set_dry_run(self, dry_run: bool) -> None:
        self.dry_run = bool(dry_run)

    def is_dry_run(self) -> bool:
        return self.dry_run

    def get_site_id(self) -> str:
        return self.site_id

    get_cell_id = get_site_id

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
            raise RuntimeError(f"Site API query failed ({status}): {data}")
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
        cache_key = f"{path}|{self.auth_token or 'anon'}"
        cached = self._etag_cache.get(cache_key)
        extra_headers = {"If-None-Match": cached[0]} if cached else None
        status, data, resp_headers = self._request_with_headers("GET", path, None, extra_headers)
        if status == 304:
            if cached is not None:
                self._etag_cache.move_to_end(cache_key)
                refreshed_etag = self._find_etag(resp_headers) or cached[0]
                if not self._is_no_store(resp_headers):
                    self._store_cached(cache_key, refreshed_etag, cached[1], cached[2])
                return cached[1]
            status, data, resp_headers = self._request_with_headers("GET", path)
            if status == 304:
                raise RuntimeError("Site API schema lookup returned 304 Not Modified without cached representation")
        if status >= 400:
            raise RuntimeError(f"Site API schema lookup failed ({status}): {data}")
        etag = self._find_etag(resp_headers)
        if etag and not self._is_no_store(resp_headers):
            self._store_cached(cache_key, etag, data, resp_headers)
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

    def call_remote_site(
        self,
        site_uri: str,
        function_name: str,
        payload: Any = None,
    ) -> Dict[str, Any]:
        if self.dry_run:
            return {"statusCode": 403, "success": False, "error": "Dry-run mode prohibits mutating remote calls"}
        body: Dict[str, Any] = {
            "siteUri": site_uri,
            "function": function_name,
            "payload": payload,
        }
        if self.active_transaction_id:
            body["transactionId"] = self.active_transaction_id
        status, data = self._request("POST", "/api/v1/peers/call", body)
        if isinstance(data, dict):
            return data
        return {"statusCode": status, "success": status < 400, "body": data}

    call_remote_cell = call_remote_site

    def call_endpoint(
        self,
        method: str,
        site_uri: str,
        query_params: Optional[Dict[str, str]] = None,
        payload: Any = None,
        headers: Optional[Dict[str, str]] = None,
    ) -> Dict[str, Any]:
        norm_method = (method or "GET").upper()
        if self.dry_run and norm_method not in ("GET", "HEAD"):
            return {"statusCode": 403, "success": False, "error": "Dry-run mode prohibits non-GET remote endpoint calls"}
        body: Dict[str, Any] = {
            "method": norm_method,
            "siteUri": site_uri,
        }
        if query_params:
            body["queryParams"] = query_params
        if headers:
            body["headers"] = headers
        if payload is not None:
            body["payload"] = payload
        if self.active_transaction_id:
            body["transactionId"] = self.active_transaction_id
        status, data, resp_headers = self._request_with_headers("POST", "/api/v1/peers/request", body)
        if isinstance(data, dict) and data:
            if "headers" not in data and resp_headers:
                return {**data, "headers": resp_headers}
            return data
        return {
            "statusCode": status,
            "success": status < 400,
            "body": None if status == 304 else data,
            "headers": resp_headers,
        }

    def _send_guarded_mutation(
        self,
        method: str,
        path: str,
        payload: Optional[Dict[str, Any]] = None,
    ) -> Dict[str, Any]:
        if self.dry_run:
            return {
                "status": "REJECTED",
                "reason": "Dry-run mode prohibits side-effect mutations inside hooks",
            }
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

    def _store_cached(self, key: str, etag: str, data: Any, headers: Dict[str, str]) -> None:
        if not etag:
            return
        self._etag_cache[key] = (etag, data, dict(headers))
        self._etag_cache.move_to_end(key)
        while len(self._etag_cache) > self._max_cache_entries:
            self._etag_cache.popitem(last=False)

    @staticmethod
    def _find_etag(headers: Dict[str, str]) -> Optional[str]:
        for k, v in headers.items():
            if k.lower() == "etag" and v:
                return v
        return None

    @staticmethod
    def _is_no_store(headers: Dict[str, str]) -> bool:
        for k, v in headers.items():
            if k.lower() == "cache-control":
                for directive in v.split(","):
                    d = directive.strip().lower()
                    if d == "no-store" or d.startswith("no-store="):
                        return True
        return False

    @staticmethod
    def _extract_headers(raw_headers: Any) -> Dict[str, str]:
        out: Dict[str, str] = {}
        if not raw_headers:
            return out
        for k, v in raw_headers.items():
            if not k or k.lower() == "set-cookie":
                continue
            canon = "ETag" if k.lower() == "etag" else k
            out[canon] = f"{out[canon]}, {v}" if canon in out else v
        return out

    def _request(self, method: str, path: str, payload: Any = None) -> tuple[int, Any]:
        status, data, _ = self._request_with_headers(method, path, payload)
        return status, data

    def _request_with_headers(
        self,
        method: str,
        path: str,
        payload: Any = None,
        extra_headers: Optional[Dict[str, str]] = None,
    ) -> tuple[int, Any, Dict[str, str]]:
        url = self.site_api_base_url + path
        headers = {"Accept": "application/json"}
        data_bytes = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            data_bytes = json.dumps(payload).encode("utf-8")
        if self.active_transaction_id:
            headers["X-Datasheet-Tx"] = self.active_transaction_id
        if self.auth_token:
            headers["Authorization"] = f"Bearer {self.auth_token}"
        if self.dry_run:
            headers["X-Datasheet-Dry-Run"] = "true"
        if extra_headers:
            for k, v in extra_headers.items():
                if k and v is not None:
                    headers[k] = str(v)
        req = urllib.request.Request(url, data=data_bytes, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=15) as resp:
                resp_headers = self._extract_headers(resp.headers)
                if resp.status == 304:
                    return 304, None, resp_headers
                raw = resp.read().decode("utf-8")
                return resp.status, (json.loads(raw) if raw else {}), resp_headers
        except urllib.error.HTTPError as err:
            resp_headers = self._extract_headers(err.headers)
            if err.code == 304:
                return 304, None, resp_headers
            raw = err.read().decode("utf-8")
            try:
                parsed = json.loads(raw) if raw else {}
            except Exception:
                parsed = {"error": raw}
            return err.code, parsed, resp_headers

    @staticmethod
    def _encode(value: str) -> str:
        return urllib.parse.quote(value, safe="")


RestCellContext = RestSiteContext
