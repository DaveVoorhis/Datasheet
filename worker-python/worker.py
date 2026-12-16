"""
Datasheet Python Worker (ds-runtime-python).

Implements the Uniform Cell Worker HTTP contract:
  - GET  /health
  - POST /artifacts/load
  - POST /invoke/{plugin}
  - POST /endpoint/{plugin}
  - POST /datasource/{plugin}
  - POST /type/{plugin}
  - POST /form/{plugin}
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
    def __init__(self, name: str, instance_or_module: Any, is_endpoint: bool, is_datasource: bool = False, is_type: bool = False, is_form: bool = False):
        self.name = name
        self.target = instance_or_module
        self.is_endpoint = is_endpoint
        self.is_datasource = is_datasource
        self.is_type = is_type
        self.is_form = is_form


FORM_LIFECYCLE_NAMES = (
    "handle_form_event", "handleFormEvent", "on_open", "on_load", "on_current", "on_new_record",
    "on_field_change", "on_field_blur", "on_widget_click", "on_before_save", "on_after_save",
    "on_before_delete", "on_after_delete", "on_params_changed", "on_custom_action",
    "form_open", "form_load", "form_current", "form_new_record", "form_before_update",
    "form_after_update", "form_before_insert", "form_after_insert", "form_before_delete",
    "form_after_delete", "form_params_changed",
)


def _is_form_plugin(obj: Any) -> bool:
    if getattr(obj, "FORM_PLUGIN", False):
        return True
    return any(callable(getattr(obj, n, None)) for n in FORM_LIFECYCLE_NAMES)


def _norm(name: str) -> str:
    return re.sub(r"[^a-z0-9]", "", name.lower())


def _find_handler(target: Any, *candidates: Optional[str]):
    wanted = [_norm(c) for c in candidates if c]
    if not wanted:
        return None
    names = [n for n in dir(target) if not n.startswith("__") and callable(getattr(target, n, None))]
    for w in wanted:
        for n in names:
            if _norm(n) == w:
                return getattr(target, n)
    return None


def _call_handler(fn: Any, request: Dict[str, Any], ctx: Any) -> Any:
    try:
        nparams = len(inspect.signature(fn).parameters)
    except (TypeError, ValueError):
        nparams = 1
    return fn(request, ctx) if nparams >= 2 else fn(request)


def _dispatch_python_form_event(target: Any, request: Dict[str, Any], ctx: Any) -> Any:
    ev = str(request.get("eventType") or "CUSTOM").upper()
    widget = request.get("widgetId")
    field = request.get("fieldName")
    handler = request.get("handlerName")
    is_new = bool(request.get("isNewRecord"))
    if ev == "DESCRIBE":
        events, handlers = [], []
        typed = {"on_open": "FORM_OPEN", "on_load": "FORM_LOAD", "on_current": "RECORD_CURRENT",
                 "on_new_record": "RECORD_NEW", "on_field_change": "FIELD_CHANGE",
                 "on_field_blur": "FIELD_BLUR", "on_widget_click": "WIDGET_CLICK",
                 "on_before_save": "BEFORE_SAVE", "on_after_save": "AFTER_SAVE",
                 "on_before_delete": "BEFORE_DELETE", "on_after_delete": "AFTER_DELETE",
                 "on_params_changed": "PARAMS_CHANGED", "on_custom_action": "CUSTOM",
                 "form_open": "FORM_OPEN", "form_load": "FORM_LOAD", "form_current": "RECORD_CURRENT",
                 "form_new_record": "RECORD_NEW", "form_before_update": "BEFORE_SAVE",
                 "form_before_insert": "BEFORE_SAVE", "form_after_update": "AFTER_SAVE",
                 "form_after_insert": "AFTER_SAVE", "form_before_delete": "BEFORE_DELETE",
                 "form_after_delete": "AFTER_DELETE", "form_params_changed": "PARAMS_CHANGED"}
        for n in dir(target):
            if n.startswith("_") or not callable(getattr(target, n, None)):
                continue
            if n in typed:
                if typed[n] not in events:
                    events.append(typed[n])
            elif n.lower().endswith(("_click", "_change", "_afterupdate", "_after_update", "_exit", "_blur")):
                handlers.append(n)
        desc = getattr(target, "DESCRIPTION", None)
        if callable(getattr(target, "get_description", None)):
            desc = target.get_description()
        return {"description": desc or "", "supportedEvents": events, "handlers": sorted(handlers)}
    if handler:
        fn = _find_handler(target, handler, f"{handler}_click" if ev == "WIDGET_CLICK" else None)
        if fn:
            return _call_handler(fn, request, ctx)
    table = {
        "WIDGET_CLICK": [f"{widget}_click" if widget else None, f"{field}_click" if field else None, "on_widget_click"],
        "FIELD_CHANGE": [f"{widget}_change" if widget else None, f"{widget}_after_update" if widget else None,
                         f"{field}_change" if field else None, f"{field}_after_update" if field else None,
                         "on_field_change"],
        "FIELD_BLUR": [f"{widget}_exit" if widget else None, f"{widget}_blur" if widget else None,
                       f"{field}_exit" if field else None, f"{field}_blur" if field else None, "on_field_blur"],
        "FORM_OPEN": ["form_open", "on_open"],
        "FORM_LOAD": ["form_load", "on_load"],
        "RECORD_CURRENT": ["form_current", "on_current"],
        "RECORD_NEW": ["form_new_record", "on_new_record"],
        "BEFORE_SAVE": ["form_before_insert" if is_new else None, "form_before_update", "on_before_save"],
        "AFTER_SAVE": ["form_after_insert" if is_new else None, "form_after_update", "on_after_save"],
        "BEFORE_DELETE": ["form_before_delete", "on_before_delete"],
        "AFTER_DELETE": ["form_after_delete", "on_after_delete"],
        "PARAMS_CHANGED": ["form_params_changed", "on_params_changed"],
        "CUSTOM": ["on_custom_action"],
    }
    fn = _find_handler(target, *table.get(ev, []))
    if fn is None:
        return {}
    return _call_handler(fn, request, ctx)


def _normalize_form_event_response(result: Any) -> Dict[str, Any]:
    if result is None:
        return {"statusCode": 200}
    if not isinstance(result, dict):
        return {"statusCode": 200, "output": result}
    keymap = {"status_code": "statusCode", "set_values": "setValues", "set_view_params": "setViewParams",
              "field_errors": "fieldErrors", "clear_field_errors": "clearFieldErrors",
              "widget_states": "widgetStates", "message_level": "messageLevel",
              "focus_target": "focusTarget", "supported_events": "supportedEvents"}
    out: Dict[str, Any] = {}
    for k, v in result.items():
        out[keymap.get(k, k)] = v
    out.setdefault("statusCode", 200)
    return out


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
            discovered[str(name)] = PluginEntry(str(name), inst, is_ep, is_ds, is_tp, _is_form_plugin(inst))

    # 2. Discover classes with handle_trigger / handle_request / handle_datasource / handle_type
    for _, cls in inspect.getmembers(module, inspect.isclass):
        if cls.__module__ != module.__name__:
            continue
        has_trigger = hasattr(cls, "handle_trigger") or hasattr(cls, "handleTrigger")
        has_request = hasattr(cls, "handle_request") or hasattr(cls, "handleRequest")
        has_datasource = hasattr(cls, "handle_datasource") or hasattr(cls, "handleDatasource")
        has_type = hasattr(cls, "handle_type") or hasattr(cls, "handleType")
        has_form = _is_form_plugin(cls)
        if has_trigger or has_request or has_datasource or has_type or has_form:
            inst = cls()
            name = inst.get_name() if hasattr(inst, "get_name") else getattr(inst, "NAME", cls.__name__)
            discovered[str(name)] = PluginEntry(str(name), inst, has_request, has_datasource, has_type, has_form)

    # 3. Module-level functions handle_trigger / handle_request / handle_datasource / handle_type
    if not discovered and (
        hasattr(module, "handle_trigger")
        or hasattr(module, "handle_request")
        or hasattr(module, "handle_datasource")
        or hasattr(module, "handle_type")
        or _is_form_plugin(module)
    ):
        name = getattr(module, "PLUGIN_NAME", py_file.stem)
        is_ep = hasattr(module, "handle_request")
        is_ds = hasattr(module, "handle_datasource")
        is_tp = hasattr(module, "handle_type")
        discovered[str(name)] = PluginEntry(str(name), module, is_ep, is_ds, is_tp, _is_form_plugin(module))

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
                form_names = {k for k, v in state.default_plugins.items() if v.is_form}
                for scope in state.artifact_plugins.values():
                    for k, v in scope.items():
                        all_names.add(k)
                        if v.is_endpoint:
                            rest_names.add(k)
                        if v.is_datasource:
                            ds_names.add(k)
                        if v.is_type:
                            type_names.add(k)
                        if v.is_form:
                            form_names.add(k)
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
                        "formPlugins": sorted(form_names),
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

            if path.startswith("/form/"):
                plugin_name = urllib.parse.unquote(path[len("/form/") :])
                self._handle_form_event(plugin_name, artifact_key, body)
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

        def _handle_form_event(self, plugin_name: str, artifact_key: Optional[str], request: Dict[str, Any]) -> None:
            entry = state.resolve(plugin_name, artifact_key)
            if entry is None:
                self._send_json(404, {"statusCode": 404, "cancel": True, "error": f"Plugin not loaded in Python worker: {plugin_name}"})
                return
            if not entry.is_form:
                self._send_json(400, {"statusCode": 400, "cancel": True, "error": f"Plugin is not a form code-behind plugin: {plugin_name}"})
                return
            try:
                ctx = self._build_context(request.get("datasourceId"), request.get("transactionId"))
                target = entry.target
                if hasattr(target, "on_attach"):
                    target.on_attach(ctx)
                elif hasattr(target, "onAttach"):
                    target.onAttach(ctx)
                fn = getattr(target, "handle_form_event", None) or getattr(target, "handleFormEvent", None)
                if callable(fn) and str(request.get("eventType") or "").upper() != "DESCRIBE":
                    raw_res = _call_handler(fn, request, ctx)
                else:
                    raw_res = _dispatch_python_form_event(target, request, ctx)
                self._send_json(200, _normalize_form_event_response(raw_res))
            except Exception as exc:
                self._send_json(500, {"statusCode": 500, "cancel": True, "error": f"Python form error: {exc}"})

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
