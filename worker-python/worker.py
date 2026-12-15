"""
Datasheet Python Worker (ds-runtime-python).

Implements the Uniform Cell Worker HTTP contract:
  - GET  /health
  - POST /artifacts/load
  - POST /invoke/{plugin}
  - POST /endpoint/{plugin}
  - POST /datasource/{plugin}
  - POST /type/{plugin}
"""

import base64
import importlib.util
import inspect
import json
import os
import re
import sys
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from cell_context import RestCellContext


class PluginEntry:
    def __init__(self, name: str, instance_or_module: Any, is_endpoint: bool, is_datasource: bool = False, is_type: bool = False):
        self.name = name
        self.target = instance_or_module
        self.is_endpoint = is_endpoint
        self.is_datasource = is_datasource
        self.is_type = is_type


def _discover_plugins_from_file(py_file: Path, namespace_prefix: str) -> Dict[str, PluginEntry]:
    discovered: Dict[str, PluginEntry] = {}
    safe_mod = re.sub(r"[^A-Za-z0-9_]", "_", f"{namespace_prefix}_{py_file.stem}")
    spec = importlib.util.spec_from_file_location(safe_mod, str(py_file))
    if spec is None or spec.loader is None:
        return discovered
    module = importlib.util.module_from_spec(spec)
    sys.modules[safe_mod] = module
    spec.loader.exec_module(module)

    # 1. Explicit PLUGIN_CLASSES or PLUGINS list/dict in module
    explicit = getattr(module, "PLUGINS", None)
    if isinstance(explicit, dict):
        for name, obj in explicit.items():
            inst = obj() if inspect.isclass(obj) else obj
            is_ep = hasattr(inst, "handle_request") or hasattr(inst, "handleRequest")
            is_ds = hasattr(inst, "handle_datasource") or hasattr(inst, "handleDatasource")
            is_tp = hasattr(inst, "handle_type") or hasattr(inst, "handleType")
            discovered[str(name)] = PluginEntry(str(name), inst, is_ep, is_ds, is_tp)

    # 2. Discover classes with handle_trigger / handle_request / handle_datasource / handle_type
    for _, cls in inspect.getmembers(module, inspect.isclass):
        if cls.__module__ != module.__name__:
            continue
        has_trigger = hasattr(cls, "handle_trigger") or hasattr(cls, "handleTrigger")
        has_request = hasattr(cls, "handle_request") or hasattr(cls, "handleRequest")
        has_datasource = hasattr(cls, "handle_datasource") or hasattr(cls, "handleDatasource")
        has_type = hasattr(cls, "handle_type") or hasattr(cls, "handleType")
        if has_trigger or has_request or has_datasource or has_type:
            inst = cls()
            name = inst.get_name() if hasattr(inst, "get_name") else getattr(inst, "NAME", cls.__name__)
            discovered[str(name)] = PluginEntry(str(name), inst, has_request, has_datasource, has_type)

    # 3. Module-level functions handle_trigger / handle_request / handle_datasource / handle_type
    if not discovered and (
        hasattr(module, "handle_trigger")
        or hasattr(module, "handle_request")
        or hasattr(module, "handle_datasource")
        or hasattr(module, "handle_type")
    ):
        name = getattr(module, "PLUGIN_NAME", py_file.stem)
        is_ep = hasattr(module, "handle_request")
        is_ds = hasattr(module, "handle_datasource")
        is_tp = hasattr(module, "handle_type")
        discovered[str(name)] = PluginEntry(str(name), module, is_ep, is_ds, is_tp)

    return discovered


def _load_directory(directory: Path, namespace_prefix: str) -> Dict[str, PluginEntry]:
    loaded: Dict[str, PluginEntry] = {}
    if not directory or not directory.is_dir():
        return loaded
    for py_file in sorted(directory.glob("*.py")):
        if py_file.name.startswith("_"):
            continue
        loaded.update(_discover_plugins_from_file(py_file, namespace_prefix))
    return loaded


def _normalize_action_response(result: Any) -> Dict[str, Any]:
    if result is None:
        return {"status": "APPROVED"}
    if isinstance(result, dict):
        status = str(result.get("status", "APPROVED")).upper()
        if status == "APPROVE":
            status = "APPROVED"
        elif status == "REJECT":
            status = "REJECTED"
        elif status == "MODIFY":
            status = "MODIFIED"
        out: Dict[str, Any] = {"status": status}
        if result.get("reason") is not None:
            out["reason"] = str(result["reason"])
        if "modifiedValue" in result:
            out["modifiedValue"] = result["modifiedValue"]
        elif "modified_value" in result:
            out["modifiedValue"] = result["modified_value"]
        if result.get("metadata") is not None:
            out["metadata"] = result["metadata"]
        return out
    return {"status": "APPROVED", "metadata": {"result": result}}


def _normalize_endpoint_response(result: Any) -> Dict[str, Any]:
    if isinstance(result, dict) and ("statusCode" in result or "status_code" in result):
        status_code = int(result.get("statusCode", result.get("status_code", 200)))
        headers = result.get("headers") or {}
        body = result.get("body")
        return {"statusCode": status_code, "headers": headers, "body": body}
    return {"statusCode": 200, "headers": {}, "body": result}


def _target_bool_attr(target: Any, snake: str, camel: str, const_name: str) -> Optional[bool]:
    fn = getattr(target, snake, None) or getattr(target, camel, None)
    if callable(fn):
        return bool(fn())
    if hasattr(target, const_name):
        return bool(getattr(target, const_name))
    return None


def _normalize_datasource_response(result: Any, target: Any, operation: str) -> Dict[str, Any]:
    if not isinstance(result, dict):
        return {"statusCode": 500, "error": f"DatasourcePlugin must return a dict, got {type(result).__name__}"}
    status_code = int(result.get("statusCode", result.get("status_code", 200)) or 200)
    out: Dict[str, Any] = {"statusCode": status_code}
    if result.get("error") is not None:
        out["error"] = str(result["error"])
    ro = result.get("readOnly", result.get("read_only"))
    if ro is None and operation == "LIST_TABLES":
        ro = _target_bool_attr(target, "is_read_only", "isReadOnly", "READ_ONLY")
    if ro is not None:
        out["readOnly"] = bool(ro)
    sq = result.get("supportsQuery", result.get("supports_query"))
    if sq is None and operation == "LIST_TABLES":
        sq = _target_bool_attr(target, "supports_query", "supportsQuery", "SUPPORTS_QUERY")
    if sq is not None:
        out["supportsQuery"] = bool(sq)
    if "tables" in result and result["tables"] is not None:
        out["tables"] = list(result["tables"])
    meta = result.get("tableMetadata", result.get("table_metadata", result.get("schema")))
    if meta is not None:
        out["tableMetadata"] = meta
    qr = result.get("queryResult", result.get("query_result"))
    if qr is not None:
        out["queryResult"] = qr
    elif "rows" in result and result["rows"] is not None:
        out["queryResult"] = {
            "columns": result.get("columns") or [],
            "rows": result["rows"],
            "pageInfo": result.get("pageInfo"),
        }
    if "row" in result and result["row"] is not None:
        out["row"] = result["row"]
    if "affected" in result and result["affected"] is not None:
        out["affected"] = int(result["affected"])
    return out


def _normalize_type_response(result: Any) -> Dict[str, Any]:
    if not isinstance(result, dict):
        return {"statusCode": 500, "valid": False, "error": f"TypePlugin must return a dict, got {type(result).__name__}"}
    status_code = int(result.get("statusCode", result.get("status_code", 200)) or 200)
    valid = result.get("valid", status_code < 400)
    out: Dict[str, Any] = {"statusCode": status_code, "valid": bool(valid)}
    if result.get("error") is not None:
        out["error"] = str(result["error"])
    if "normalizedValue" in result:
        out["normalizedValue"] = result["normalizedValue"]
    elif "normalized_value" in result:
        out["normalizedValue"] = result["normalized_value"]
    if "formattedValue" in result:
        out["formattedValue"] = result["formattedValue"]
    elif "formatted_value" in result:
        out["formattedValue"] = result["formatted_value"]
    if result.get("definition") is not None:
        out["definition"] = result["definition"]
    if result.get("definitions") is not None:
        out["definitions"] = result["definitions"]
    return out


class WorkerState:
    def __init__(self, cell_id: str, cell_api_url: str, plugin_dir: Path, builtin_dir: Optional[Path]):
        self.cell_id = cell_id
        self.cell_api_url = cell_api_url
        self.plugin_dir = plugin_dir
        self.default_plugins: Dict[str, PluginEntry] = {}
        if builtin_dir and builtin_dir.is_dir():
            self.default_plugins.update(_load_directory(builtin_dir, "builtin"))
        if plugin_dir and plugin_dir.is_dir():
            self.default_plugins.update(_load_directory(plugin_dir, "plugins"))
        self.artifact_plugins: Dict[str, Dict[str, PluginEntry]] = {}

    def resolve(self, plugin_name: str, artifact_key: Optional[str]) -> Optional[PluginEntry]:
        if artifact_key and artifact_key in self.artifact_plugins:
            found = self.artifact_plugins[artifact_key].get(plugin_name)
            if found is not None:
                return found
        return self.default_plugins.get(plugin_name)


def make_handler(state: WorkerState):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            pass

        def do_GET(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path == "/health":
                all_names = set(state.default_plugins.keys())
                rest_names = {k for k, v in state.default_plugins.items() if v.is_endpoint}
                ds_names = {k for k, v in state.default_plugins.items() if v.is_datasource}
                type_names = {k for k, v in state.default_plugins.items() if v.is_type}
                for scope in state.artifact_plugins.values():
                    for k, v in scope.items():
                        all_names.add(k)
                        if v.is_endpoint:
                            rest_names.add(k)
                        if v.is_datasource:
                            ds_names.add(k)
                        if v.is_type:
                            type_names.add(k)
                self._send_json(
                    200,
                    {
                        "status": "UP",
                        "runtime": "python",
                        "cellId": state.cell_id,
                        "plugins": sorted(all_names),
                        "restEndpoints": sorted(rest_names),
                        "datasources": sorted(ds_names),
                        "typePlugins": sorted(type_names),
                        "loadedArtifacts": sorted(state.artifact_plugins.keys()),
                    },
                )
                return
            self._send_json(404, {"error": f"Not found: {parsed.path}"})

        def do_POST(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path
            query = urllib.parse.parse_qs(parsed.query)
            body = self._read_json_body()

            if path == "/artifacts/load":
                self._handle_load_artifact(body)
                return

            artifact_key = self.headers.get("X-Plugin-Artifact")
            if not artifact_key and "artifactKey" in query:
                artifact_key = query["artifactKey"][0]

            if path.startswith("/invoke/"):
                plugin_name = urllib.parse.unquote(path[len("/invoke/") :])
                self._handle_invoke(plugin_name, artifact_key, body)
                return

            if path.startswith("/endpoint/"):
                plugin_name = urllib.parse.unquote(path[len("/endpoint/") :])
                self._handle_endpoint(plugin_name, artifact_key, body)
                return

            if path.startswith("/datasource/"):
                plugin_name = urllib.parse.unquote(path[len("/datasource/") :])
                self._handle_datasource(plugin_name, artifact_key, body)
                return

            if path.startswith("/type/"):
                plugin_name = urllib.parse.unquote(path[len("/type/") :])
                self._handle_type(plugin_name, artifact_key, body)
                return

            self._send_json(404, {"error": f"Not found: {path}"})

        def _handle_load_artifact(self, body: Dict[str, Any]) -> None:
            artifact_key = (body.get("artifactKey") or "").strip()
            if not artifact_key:
                self._send_json(400, {"error": "Missing artifactKey"})
                return
            safe_key = re.sub(r"[^A-Za-z0-9._-]", "_", artifact_key)
            target_dir = state.plugin_dir / "artifacts" / safe_key
            target_dir.mkdir(parents=True, exist_ok=True)

            written: List[Path] = []
            files_map = body.get("files")
            if isinstance(files_map, dict):
                for rel_name, encoded in files_map.items():
                    file_name = Path(rel_name).name
                    if file_name.endswith(".py"):
                        dest = target_dir / file_name
                        try:
                            raw_bytes = base64.b64decode(encoded)
                            dest.write_bytes(raw_bytes)
                        except Exception:
                            dest.write_text(str(encoded), encoding="utf-8")
                        written.append(dest)

            content_b64 = body.get("contentBase64")
            source_text = body.get("source")
            file_name = Path(body.get("fileName") or f"{safe_key}.py").name
            if content_b64:
                dest = target_dir / file_name
                dest.write_bytes(base64.b64decode(content_b64))
                written.append(dest)
            elif source_text is not None:
                dest = target_dir / file_name
                dest.write_text(str(source_text), encoding="utf-8")
                written.append(dest)

            if not written:
                self._send_json(400, {"error": "No .py files provided in artifact payload"})
                return

            loaded: Dict[str, PluginEntry] = {}
            for p in written:
                loaded.update(_discover_plugins_from_file(p, f"artifact_{safe_key}"))
            state.artifact_plugins[artifact_key] = loaded
            self._send_json(
                200,
                {
                    "status": "LOADED",
                    "artifactKey": artifact_key,
                    "plugins": sorted(loaded.keys()),
                },
            )

        def _handle_invoke(self, plugin_name: str, artifact_key: Optional[str], event: Dict[str, Any]) -> None:
            entry = state.resolve(plugin_name, artifact_key)
            if entry is None:
                self._send_json(404, {"error": f"Plugin not loaded in Python worker: {plugin_name}"})
                return
            try:
                ctx = self._build_context(event.get("datasourceId"), event.get("transactionId"))
                target = entry.target
                if hasattr(target, "on_attach"):
                    target.on_attach(ctx)
                elif hasattr(target, "onAttach"):
                    target.onAttach(ctx)

                if hasattr(target, "handle_trigger"):
                    fn = target.handle_trigger
                elif hasattr(target, "handleTrigger"):
                    fn = target.handleTrigger
                else:
                    raise RuntimeError(f"Plugin '{plugin_name}' does not define handle_trigger")

                sig = inspect.signature(fn)
                raw_res = fn(event, ctx) if len(sig.parameters) >= 2 else fn(event)
                self._send_json(200, _normalize_action_response(raw_res))
            except Exception as exc:
                self._send_json(500, {"status": "REJECTED", "reason": f"Python worker error: {exc}"})

        def _handle_endpoint(self, plugin_name: str, artifact_key: Optional[str], request: Dict[str, Any]) -> None:
            entry = state.resolve(plugin_name, artifact_key)
            if entry is None:
                self._send_json(
                    404,
                    {"statusCode": 404, "headers": {}, "body": {"error": f"Plugin not loaded in Python worker: {plugin_name}"}},
                )
                return
            if not entry.is_endpoint:
                self._send_json(
                    400,
                    {"statusCode": 400, "headers": {}, "body": {"error": f"Plugin does not implement handle_request: {plugin_name}"}},
                )
                return
            try:
                ctx = self._build_context(request.get("datasourceId"), request.get("transactionId"))
                target = entry.target
                if hasattr(target, "on_attach"):
                    target.on_attach(ctx)
                elif hasattr(target, "onAttach"):
                    target.onAttach(ctx)

                fn = getattr(target, "handle_request", None) or getattr(target, "handleRequest")
                sig = inspect.signature(fn)
                raw_res = fn(request, ctx) if len(sig.parameters) >= 2 else fn(request)
                self._send_json(200, _normalize_endpoint_response(raw_res))
            except Exception as exc:
                self._send_json(
                    500,
                    {"statusCode": 500, "headers": {}, "body": {"error": f"Python endpoint error: {exc}"}},
                )

        def _handle_datasource(self, plugin_name: str, artifact_key: Optional[str], request: Dict[str, Any]) -> None:
            entry = state.resolve(plugin_name, artifact_key)
            if entry is None:
                self._send_json(
                    404,
                    {"statusCode": 404, "error": f"Plugin not loaded in Python worker: {plugin_name}"},
                )
                return
            if not entry.is_datasource:
                self._send_json(
                    400,
                    {"statusCode": 400, "error": f"Plugin does not implement handle_datasource: {plugin_name}"},
                )
                return
            try:
                ctx = self._build_context(request.get("datasourceId"), request.get("transactionId"))
                target = entry.target
                if hasattr(target, "on_attach"):
                    target.on_attach(ctx)
                elif hasattr(target, "onAttach"):
                    target.onAttach(ctx)

                fn = getattr(target, "handle_datasource", None) or getattr(target, "handleDatasource")
                sig = inspect.signature(fn)
                raw_res = fn(request, ctx) if len(sig.parameters) >= 2 else fn(request)
                op = str(request.get("operation") or "LIST_TABLES").upper()
                self._send_json(200, _normalize_datasource_response(raw_res, target, op))
            except Exception as exc:
                self._send_json(
                    500,
                    {"statusCode": 500, "error": f"Python datasource error: {exc}"},
                )

        def _handle_type(self, plugin_name: str, artifact_key: Optional[str], request: Dict[str, Any]) -> None:
            entry = state.resolve(plugin_name, artifact_key)
            if entry is None:
                self._send_json(
                    404,
                    {"statusCode": 404, "valid": False, "error": f"Plugin not loaded in Python worker: {plugin_name}"},
                )
                return
            if not entry.is_type:
                self._send_json(
                    400,
                    {"statusCode": 400, "valid": False, "error": f"Plugin does not implement handle_type: {plugin_name}"},
                )
                return
            try:
                ctx = self._build_context(request.get("datasourceId"), None)
                target = entry.target
                if hasattr(target, "on_attach"):
                    target.on_attach(ctx)
                elif hasattr(target, "onAttach"):
                    target.onAttach(ctx)

                fn = getattr(target, "handle_type", None) or getattr(target, "handleType")
                sig = inspect.signature(fn)
                raw_res = fn(request, ctx) if len(sig.parameters) >= 2 else fn(request)
                self._send_json(200, _normalize_type_response(raw_res))
            except Exception as exc:
                self._send_json(
                    500,
                    {"statusCode": 500, "valid": False, "error": f"Python type error: {exc}"},
                )

        def _build_context(self, datasource_id: Optional[str], tx_id: Optional[str]) -> RestCellContext:
            auth = self.headers.get("X-Cell-Auth") or self.headers.get("Authorization")
            if auth and auth.lower().startswith("bearer "):
                auth = auth[7:].strip()
            api_url = self.headers.get("X-Cell-Api-Url") or state.cell_api_url
            ctx = RestCellContext(state.cell_id, api_url, datasource_id, auth)
            if tx_id:
                ctx.join_transaction(tx_id)
            return ctx

        def _read_json_body(self) -> Dict[str, Any]:
            length = int(self.headers.get("Content-Length", "0") or "0")
            if length <= 0:
                return {}
            raw = self.rfile.read(length).decode("utf-8")
            return json.loads(raw) if raw.strip() else {}

        def _send_json(self, status: int, payload: Any) -> None:
            encoded = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(encoded)))
            self.end_headers()
            self.wfile.write(encoded)

    return Handler


def main() -> None:
    port = int(os.environ.get("DATASHEET_WORKER_PORT", "9091"))
    cell_id = os.environ.get("DATASHEET_CELL_ID", "local-cell")
    cell_api_url = os.environ.get("DATASHEET_CELL_API_URL", "http://host.docker.internal:8080")
    plugin_dir = Path(os.environ.get("DATASHEET_PLUGIN_DIR", str(Path(__file__).parent / "plugins")))
    builtin_env = os.environ.get("DATASHEET_BUILTIN_PLUGIN_DIR", str(Path(__file__).parent / "plugins"))
    builtin_dir = Path(builtin_env) if builtin_env else None

    state = WorkerState(cell_id, cell_api_url, plugin_dir, builtin_dir)
    server = ThreadingHTTPServer(("0.0.0.0", port), make_handler(state))
    actual_port = server.server_address[1]
    print(
        f"Datasheet Python Worker listening on port {actual_port} "
        f"(cellId={cell_id}, plugins={sorted(state.default_plugins.keys())})",
        flush=True,
    )
    server.serve_forever()


if __name__ == "__main__":
    main()
