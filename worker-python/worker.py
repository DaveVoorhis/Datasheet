"""
Datasheet Python Worker (ds-runtime-python).

Implements the Uniform Site Worker HTTP contract:
  - GET  /health
  - POST /artifacts/load
  - POST /invoke/{plugin}
  - POST /endpoint/{plugin}
  - POST /datasource/{plugin}
  - POST /type/{plugin}
  - POST /form/{plugin}
  - POST /report/{plugin}
"""

import base64
import binascii
import collections
import contextvars
import hmac
import importlib.util
import inspect
import json
import os
import re
import signal
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

from site_context import RestSiteContext

MAX_BODY_BYTES = 25 * 1024 * 1024
WORKER_PROTOCOL_VERSION = 1
_SYS_MODULES_LOCK = threading.Lock()
_LOAD_SEQ = 0
_LOAD_SEQ_LOCK = threading.Lock()
_IDENT_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*$")
_RESERVED_HANDLER_NAMES = frozenset({
    "constructor", "__proto__", "prototype", "tostring", "valueof", "hasownproperty",
    "onattach", "on_attach", "ondetach", "on_detach", "getname", "get_name",
    "getdescription", "get_description", "isreadonly", "is_read_only",
    "supportsquery", "supports_query", "handletrigger", "handle_trigger",
    "handlerequest", "handle_request", "handledatasource", "handle_datasource",
    "handletype", "handle_type", "handleformevent", "handle_form_event",
    "handlereportevent", "handle_report_event",
    "providelookupoptions", "provide_lookup_options", "describe", "describeplugin",
})


def _is_safe_handler_name(name: Optional[str]) -> bool:
    if not name or not isinstance(name, str) or name.startswith("_"):
        return False
    if not _IDENT_RE.fullmatch(name):
        return False
    return name.lower() not in _RESERVED_HANDLER_NAMES


class _ContextProxy:
    """Thread/contextvar-safe proxy so plugin.on_attach(ctx) never races across requests."""

    def __init__(self, var: contextvars.ContextVar[Optional[RestSiteContext]]):
        object.__setattr__(self, "_var", var)

    def _current(self) -> RestSiteContext:
        ctx = object.__getattribute__(self, "_var").get()
        if ctx is None:
            raise RuntimeError("No active SiteContext bound to this worker execution")
        return ctx

    def __getattr__(self, name: str) -> Any:
        return getattr(self._current(), name)

    def __setattr__(self, name: str, value: Any) -> None:
        setattr(self._current(), name, value)


class PluginEntry:
    def __init__(
        self,
        name: str,
        instance_or_module: Any,
        is_endpoint: bool,
        is_datasource: bool = False,
        is_type: bool = False,
        is_form: bool = False,
        is_report: bool = False,
    ):
        self.name = name
        self.target = instance_or_module
        self.is_endpoint = is_endpoint
        self.is_datasource = is_datasource
        self.is_type = is_type
        self.is_form = is_form
        self.is_report = is_report
        self._ctx_var: contextvars.ContextVar[Optional[RestSiteContext]] = contextvars.ContextVar(
            f"datasheet_ctx_{id(self)}", default=None
        )
        self._ctx_proxy: Optional[_ContextProxy] = None
        self._attach_lock = threading.Lock()

    def run_with_context(self, ctx: RestSiteContext, fn: Callable[[Any], Any], debugger: Optional[Any] = None) -> Any:
        token = self._ctx_var.set(ctx)
        try:
            if self._ctx_proxy is None:
                with self._attach_lock:
                    if self._ctx_proxy is None:
                        proxy = _ContextProxy(self._ctx_var)
                        target = self.target
                        if hasattr(target, "on_attach"):
                            target.on_attach(proxy)
                        elif hasattr(target, "onAttach"):
                            target.onAttach(proxy)
                        self._ctx_proxy = proxy
            if debugger is not None and debugger.enabled:
                return debugger.run_traced(lambda: fn(self._ctx_proxy))
            return fn(self._ctx_proxy)
        finally:
            self._ctx_var.reset(token)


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


REPORT_LIFECYCLE_NAMES = (
    "handle_report_event", "handleReportEvent",
    "on_before_execute", "on_transform_rows", "on_after_evaluate", "on_custom_action",
    "report_before_execute", "report_open", "report_transform_rows",
    "report_after_evaluate", "report_render",
)


def _is_report_plugin(obj: Any) -> bool:
    if getattr(obj, "REPORT_PLUGIN", False):
        return True
    return any(callable(getattr(obj, n, None)) for n in REPORT_LIFECYCLE_NAMES)


def _norm(name: str) -> str:
    return re.sub(r"[^a-z0-9]", "", name.lower())


def _find_handler(target: Any, *candidates: Optional[str]):
    wanted = [_norm(c) for c in candidates if _is_safe_handler_name(c)]
    if not wanted:
        return None
    names = [
        n
        for n in dir(target)
        if _is_safe_handler_name(n) and callable(getattr(target, n, None))
    ]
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
        typed = {
            "on_open": "FORM_OPEN", "on_load": "FORM_LOAD", "on_current": "RECORD_CURRENT",
            "on_new_record": "RECORD_NEW", "on_field_change": "FIELD_CHANGE",
            "on_field_blur": "FIELD_BLUR", "on_widget_click": "WIDGET_CLICK",
            "on_before_save": "BEFORE_SAVE", "on_after_save": "AFTER_SAVE",
            "on_before_delete": "BEFORE_DELETE", "on_after_delete": "AFTER_DELETE",
            "on_params_changed": "PARAMS_CHANGED", "on_custom_action": "CUSTOM",
            "form_open": "FORM_OPEN", "form_load": "FORM_LOAD", "form_current": "RECORD_CURRENT",
            "form_new_record": "RECORD_NEW", "form_before_update": "BEFORE_SAVE",
            "form_before_insert": "BEFORE_SAVE", "form_after_update": "AFTER_SAVE",
            "form_after_insert": "AFTER_SAVE", "form_before_delete": "BEFORE_DELETE",
            "form_after_delete": "AFTER_DELETE", "form_params_changed": "PARAMS_CHANGED",
        }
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
        "FIELD_CHANGE": [
            f"{widget}_change" if widget else None, f"{widget}_after_update" if widget else None,
            f"{field}_change" if field else None, f"{field}_after_update" if field else None,
            "on_field_change",
        ],
        "FIELD_BLUR": [
            f"{widget}_exit" if widget else None, f"{widget}_blur" if widget else None,
            f"{field}_exit" if field else None, f"{field}_blur" if field else None,
            "on_field_blur",
        ],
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
    keymap = {
        "status_code": "statusCode", "set_values": "setValues", "set_view_params": "setViewParams",
        "field_errors": "fieldErrors", "clear_field_errors": "clearFieldErrors",
        "widget_states": "widgetStates", "message_level": "messageLevel",
        "focus_target": "focusTarget", "supported_events": "supportedEvents",
    }
    out: Dict[str, Any] = {}
    for k, v in result.items():
        out[keymap.get(k, k)] = v
    out.setdefault("statusCode", 200)
    return out


def _dispatch_python_report_event(target: Any, request: Dict[str, Any], ctx: Any) -> Any:
    ev = str(request.get("eventType") or "CUSTOM").upper()
    if ev == "DESCRIBE":
        events, handlers = [], []
        typed = {
            "on_before_execute": "BEFORE_EXECUTE",
            "on_transform_rows": "TRANSFORM_ROWS",
            "on_after_evaluate": "AFTER_EVALUATE",
            "on_custom_action": "CUSTOM",
            "report_before_execute": "BEFORE_EXECUTE",
            "report_open": "BEFORE_EXECUTE",
            "report_transform_rows": "TRANSFORM_ROWS",
            "report_after_evaluate": "AFTER_EVALUATE",
            "report_render": "AFTER_EVALUATE",
        }
        for n in dir(target):
            if n.startswith("_") or not callable(getattr(target, n, None)):
                continue
            if n in typed:
                if typed[n] not in events:
                    events.append(typed[n])
                if n.startswith("report_"):
                    handlers.append(n)
            elif n.lower().startswith("report_"):
                handlers.append(n)
        desc = getattr(target, "DESCRIPTION", None)
        if callable(getattr(target, "get_description", None)):
            desc = target.get_description()
        return {"description": desc or "", "supportedEvents": events, "handlers": sorted(handlers)}
    table = {
        "BEFORE_EXECUTE": ["report_before_execute", "report_open", "on_before_execute"],
        "TRANSFORM_ROWS": ["report_transform_rows", "on_transform_rows"],
        "AFTER_EVALUATE": ["report_after_evaluate", "report_render", "on_after_evaluate"],
        "CUSTOM": ["on_custom_action"],
    }
    fn = _find_handler(target, *table.get(ev, []))
    if fn is None:
        return {}
    return _call_handler(fn, request, ctx)


def _normalize_report_event_response(result: Any) -> Dict[str, Any]:
    if result is None:
        return {"statusCode": 200}
    if not isinstance(result, dict):
        return {"statusCode": 200, "output": result}
    keymap = {
        "status_code": "statusCode",
        "set_view_params": "setViewParams",
        "override_filter": "overrideFilter",
        "title_override": "titleOverride",
        "subtitle_override": "subtitleOverride",
        "header_overrides": "headerOverrides",
        "footer_overrides": "footerOverrides",
        "summary_bar_label_override": "summaryBarLabelOverride",
        "section_overrides": "sectionOverrides",
        "extra_variables": "extraVariables",
        "message_level": "messageLevel",
        "supported_events": "supportedEvents",
    }
    out: Dict[str, Any] = {}
    for k, v in result.items():
        out[keymap.get(k, k)] = v
    out.setdefault("statusCode", 200)
    return out


def _next_load_seq() -> int:
    global _LOAD_SEQ
    with _LOAD_SEQ_LOCK:
        _LOAD_SEQ += 1
        return _LOAD_SEQ


def _is_test_or_internal_py(rel_path: Path) -> bool:
    name = rel_path.name
    if name.startswith("_"):
        return True
    if name.startswith("test_") or name.endswith("_test.py"):
        return True
    for part in rel_path.parts[:-1]:
        lower = part.lower()
        if lower in ("tests", "test", "__pycache__", ".venv", "venv"):
            return True
    return False


def _discover_plugins_from_file(py_file: Path, namespace_prefix: str) -> Dict[str, PluginEntry]:
    discovered: Dict[str, PluginEntry] = {}
    seq = _next_load_seq()
    safe_mod = re.sub(r"[^A-Za-z0-9_]", "_", f"{namespace_prefix}_{seq}_{py_file.stem}")
    with _SYS_MODULES_LOCK:
        spec = importlib.util.spec_from_file_location(safe_mod, str(py_file))
        if spec is None or spec.loader is None:
            return discovered
        module = importlib.util.module_from_spec(spec)
        sys.modules[safe_mod] = module
        spec.loader.exec_module(module)

    explicit = getattr(module, "PLUGINS", None)
    if isinstance(explicit, dict):
        for name, obj in explicit.items():
            inst = obj() if inspect.isclass(obj) else obj
            is_ep = hasattr(inst, "handle_request") or hasattr(inst, "handleRequest")
            is_ds = hasattr(inst, "handle_datasource") or hasattr(inst, "handleDatasource")
            is_tp = hasattr(inst, "handle_type") or hasattr(inst, "handleType")
            discovered[str(name)] = PluginEntry(
                str(name), inst, is_ep, is_ds, is_tp, _is_form_plugin(inst), _is_report_plugin(inst)
            )

    for _, cls in inspect.getmembers(module, inspect.isclass):
        if cls.__module__ != module.__name__:
            continue
        has_trigger = hasattr(cls, "handle_trigger") or hasattr(cls, "handleTrigger")
        has_request = hasattr(cls, "handle_request") or hasattr(cls, "handleRequest")
        has_datasource = hasattr(cls, "handle_datasource") or hasattr(cls, "handleDatasource")
        has_type = hasattr(cls, "handle_type") or hasattr(cls, "handleType")
        has_form = _is_form_plugin(cls)
        has_report = _is_report_plugin(cls)
        if has_trigger or has_request or has_datasource or has_type or has_form or has_report:
            inst = cls()
            name = inst.get_name() if hasattr(inst, "get_name") else getattr(inst, "NAME", cls.__name__)
            discovered[str(name)] = PluginEntry(
                str(name), inst, has_request, has_datasource, has_type, has_form, has_report
            )

    if not discovered and (
        hasattr(module, "handle_trigger")
        or hasattr(module, "handle_request")
        or hasattr(module, "handle_datasource")
        or hasattr(module, "handle_type")
        or _is_form_plugin(module)
        or _is_report_plugin(module)
    ):
        name = getattr(module, "PLUGIN_NAME", py_file.stem)
        is_ep = hasattr(module, "handle_request")
        is_ds = hasattr(module, "handle_datasource")
        is_tp = hasattr(module, "handle_type")
        discovered[str(name)] = PluginEntry(
            str(name), module, is_ep, is_ds, is_tp, _is_form_plugin(module), _is_report_plugin(module)
        )

    return discovered


def _load_directory(directory: Path, namespace_prefix: str) -> Dict[str, PluginEntry]:
    loaded: Dict[str, PluginEntry] = {}
    if not directory or not directory.is_dir():
        return loaded
    for py_file in sorted(directory.glob("*.py")):
        if py_file.name.startswith("_") or py_file.is_symlink():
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


def _sanitize_key(raw: str) -> str:
    cleaned = re.sub(r"[^A-Za-z0-9._-]", "_", raw.strip())
    if not cleaned or cleaned in (".", "..") or ".." in cleaned:
        raise ValueError(f"Invalid artifactKey: {raw}")
    return cleaned


def _resolve_confined_relative_py(target_dir: Path, raw_path: Optional[str], fallback: str) -> Path:
    text = (raw_path or fallback).replace("\\", "/").strip()
    if "\0" in text or text.startswith("/"):
        raise ValueError(f"Invalid relative path in artifact payload: {raw_path}")
    parts = [p for p in text.split("/") if p]
    if not parts:
        raise ValueError(f"Empty path in artifact payload: {raw_path}")
    clean_parts: List[str] = []
    for i, part in enumerate(parts):
        if part in (".", "..") or ".." in part:
            raise ValueError(f"Path traversal rejected in artifact payload: {raw_path}")
        if part.lower() in (".git", "__pycache__", ".venv"):
            raise ValueError(f"Disallowed path segment in artifact payload: {raw_path}")
        seg = re.sub(r"[^A-Za-z0-9._-]", "_", part)
        if not seg:
            raise ValueError(f"Invalid path segment in artifact payload: {raw_path}")
        if i == len(parts) - 1 and not seg.endswith(".py"):
            seg = fallback
        clean_parts.append(seg)
    root = target_dir.resolve()
    dest = (root.joinpath(*clean_parts)).resolve()
    if root not in dest.parents:
        raise ValueError(f"File path escapes artifact directory: {raw_path}")
    candidate = root
    for seg in clean_parts:
        candidate = candidate / seg
        if candidate.is_symlink():
            raise ValueError(f"Refusing to traverse or overwrite symlink: {raw_path}")
    return dest


def _resolve_confined_py(target_dir: Path, raw_name: Optional[str], fallback: str) -> Path:
    return _resolve_confined_relative_py(target_dir, raw_name, fallback)


def _clear_directory_py_files(target_dir: Path) -> None:
    if not target_dir.is_dir():
        return
    for entry in list(target_dir.rglob("*")):
        if entry.is_symlink() or entry.is_file():
            try:
                entry.unlink()
            except OSError:
                pass
    for dir_entry in sorted(target_dir.rglob("*"), reverse=True):
        if dir_entry.is_dir():
            try:
                dir_entry.rmdir()
            except OSError:
                pass


def _decode_b64_or_utf8(encoded: Any) -> bytes:
    raw_str = str(encoded)
    compact = re.sub(r"\s+", "", raw_str)
    if compact and len(compact) % 4 == 0:
        try:
            return base64.b64decode(compact, validate=True)
        except (binascii.Error, ValueError):
            pass
    return raw_str.encode("utf-8")


def _origin_of(url: str) -> Optional[str]:
    try:
        parsed = urllib.parse.urlparse(url.strip())
        if not parsed.scheme or not parsed.hostname:
            return None
        port = parsed.port
        if port is None:
            port = 443 if parsed.scheme.lower() == "https" else 80
        return f"{parsed.scheme.lower()}://{parsed.hostname.lower()}:{port}"
    except Exception:
        return None


_LOGPOINT_EXPR_RE = re.compile(r"\{([^{}]+)\}")


def _normalize_py_ws_path(raw_path: str) -> str:
    p = str(raw_path or "").replace("\\", "/").strip().lstrip("/")
    if not p:
        return ""
    if not p.startswith("python/"):
        p = "python/" + p
    return p


def _format_debug_value(val: Any, max_len: int = 200) -> Tuple[str, str, bool]:
    tname = type(val).__name__
    try:
        text = repr(val)
    except Exception as exc:
        text = f"<unrepresentable {tname}: {exc}>"
    if len(text) > max_len:
        text = text[: max_len - 1] + "…"
    expandable = False
    if isinstance(val, (dict, list, tuple, set, frozenset)):
        expandable = len(val) > 0
    elif hasattr(val, "__dict__") and not isinstance(val, (str, bytes, int, float, bool, type(None))):
        try:
            expandable = bool(vars(val))
        except Exception:
            expandable = False
    return tname, text, expandable


class _DebugStdoutTee:
    """Forwards stdout to original stream while emitting CONSOLE events for active debug threads."""

    def __init__(self, orig: Any, debugger: "WorkerDebugger"):
        self._orig = orig
        self._debugger = debugger
        self._buf = threading.local()

    def write(self, data: Any) -> int:
        res = self._orig.write(data)
        if data and getattr(self._debugger._trace_tls, "active", False):
            text = str(data)
            cur = getattr(self._buf, "text", "") + text
            if "\n" in cur:
                parts = cur.split("\n")
                for line in parts[:-1]:
                    if line != "":
                        self._debugger.emit_console("stdout", line, None, None)
                self._buf.text = parts[-1]
            else:
                self._buf.text = cur
        return res

    def flush_thread_buffer(self) -> None:
        rem = getattr(self._buf, "text", "")
        if rem:
            self._buf.text = ""
            self._debugger.emit_console("stdout", rem, None, None)

    def flush(self) -> None:
        try:
            self._orig.flush()
        except Exception:
            pass

    def __getattr__(self, name: str) -> Any:
        return getattr(self._orig, name)


class WorkerDebugger:
    """Inert-by-default stdlib sys.settrace debugger compatible with Python 3.9+."""

    def __init__(self):
        self.lock = threading.RLock()
        self.cond = threading.Condition(self.lock)
        self.enabled = False
        self.abs_to_ws: Dict[str, str] = {}
        self.artifact_prefixes: Dict[str, str] = {}
        self.file_cache: Dict[str, str] = {}
        self.breakpoints: Dict[Tuple[str, int], Dict[str, Any]] = {}
        self.bp_files: set = set()
        self.events: Any = collections.deque(maxlen=1000)
        self.event_seq = 0
        self.paused_threads: Dict[int, Dict[str, Any]] = {}
        self.pause_requested = False
        self.step_mode = "run"  # run | step_over | step_into | step_out
        self.step_thread_id: Optional[int] = None
        self.step_frame: Any = None
        self.step_depth = 0
        self.break_on_uncaught_exceptions = False
        self.run_to_cursor_target: Optional[Tuple[str, int, Optional[int]]] = None
        self._trace_tls = threading.local()
        self._orig_stdout: Any = None
        self._stdout_tee: Optional[_DebugStdoutTee] = None

    def register_artifact_files(self, artifact_key: str, target_dir: Path, file_map: Dict[str, str]) -> None:
        real_dir = os.path.realpath(str(target_dir))
        with self.lock:
            old_prefix = self.artifact_prefixes.get(artifact_key)
            if old_prefix:
                stale = [k for k in self.abs_to_ws if k.startswith(old_prefix + os.sep) or k == old_prefix]
                for k in stale:
                    del self.abs_to_ws[k]
            self.artifact_prefixes[artifact_key] = real_dir
            for rel_name, real_path in file_map.items():
                ws_rel = _normalize_py_ws_path(rel_name)
                if ws_rel:
                    self.abs_to_ws[os.path.realpath(real_path)] = ws_rel
            self.file_cache.clear()

    def enable(self) -> Dict[str, Any]:
        with self.lock:
            if not self.enabled:
                self.enabled = True
                self.pause_requested = False
                self.step_mode = "run"
                self.step_frame = None
                self.step_thread_id = None
                self._orig_stdout = sys.stdout
                self._stdout_tee = _DebugStdoutTee(self._orig_stdout, self)
                sys.stdout = self._stdout_tee
            return {"enabled": True, "eventSeq": self.event_seq}

    def disable(self) -> Dict[str, Any]:
        with self.lock:
            self.enabled = False
            self.pause_requested = False
            self.step_mode = "run"
            self.step_frame = None
            self.step_thread_id = None
            self.run_to_cursor_target = None
            for pstate in self.paused_threads.values():
                pstate["action"] = "continue"
            self.cond.notify_all()
            if self._orig_stdout is not None and sys.stdout is self._stdout_tee:
                sys.stdout = self._orig_stdout
            self._orig_stdout = None
            self._stdout_tee = None
            return {"enabled": False}

    def set_breakpoints(self, bp_list: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
        results: List[Dict[str, Any]] = []
        new_map: Dict[Tuple[str, int], Dict[str, Any]] = {}
        new_files: set = set()
        with self.lock:
            known_ws = set(self.abs_to_ws.values())
            for raw in bp_list or []:
                ws_file = _normalize_py_ws_path(str(raw.get("file") or ""))
                try:
                    line = int(raw.get("line") or 0)
                except (TypeError, ValueError):
                    continue
                if not ws_file or line <= 0:
                    continue
                bp_id = str(raw.get("id") or f"{ws_file}:{line}")
                enabled = bool(raw.get("enabled", True))
                condition = str(raw.get("condition") or "").strip() or None
                log_msg = str(raw.get("logMessage") or "").strip() or None
                verified = ws_file in known_ws
                bp = {
                    "id": bp_id,
                    "file": ws_file,
                    "line": line,
                    "enabled": enabled,
                    "condition": condition,
                    "logMessage": log_msg,
                    "verified": verified,
                }
                new_map[(ws_file, line)] = bp
                if enabled:
                    new_files.add(ws_file)
                results.append(dict(bp))
            self.breakpoints = new_map
            self.bp_files = new_files
        return results

    def _emit_locked(self, event_type: str, payload: Dict[str, Any]) -> None:
        self.event_seq += 1
        evt = dict(payload)
        evt["seq"] = self.event_seq
        evt["eventType"] = event_type
        evt["runtime"] = "python"
        self.events.append(evt)
        self.cond.notify_all()

    def emit_console(self, level: str, message: str, ws_file: Optional[str], line: Optional[int]) -> None:
        with self.lock:
            payload: Dict[str, Any] = {"level": level, "message": message}
            if ws_file:
                payload["file"] = ws_file
            if line is not None:
                payload["line"] = line
            self._emit_locked("CONSOLE", payload)

    def poll_events(self, since_seq: int, timeout_sec: float) -> Dict[str, Any]:
        deadline = time.monotonic() + max(0.0, min(timeout_sec, 30.0))
        with self.lock:
            while True:
                matched = [e for e in self.events if e["seq"] > since_seq]
                if matched or not self.enabled:
                    return {"events": matched, "lastSeq": self.event_seq, "enabled": self.enabled}
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return {"events": [], "lastSeq": self.event_seq, "enabled": self.enabled}
                self.cond.wait(timeout=remaining)

    def set_options(self, break_on_uncaught: Optional[bool] = None) -> Dict[str, Any]:
        with self.lock:
            if break_on_uncaught is not None:
                self.break_on_uncaught_exceptions = bool(break_on_uncaught)
            return {"ok": True, "breakOnUncaughtExceptions": self.break_on_uncaught_exceptions}

    def send_command(
        self,
        action: str,
        thread_id: Optional[int] = None,
        file: Optional[str] = None,
        line: Optional[int] = None,
    ) -> Dict[str, Any]:
        act = str(action or "continue").strip()
        with self.lock:
            if act == "pause":
                self.pause_requested = True
                return {"ok": True, "action": "pause"}
            target = None
            if thread_id is not None and thread_id in self.paused_threads:
                target = self.paused_threads[thread_id]
            elif self.paused_threads:
                target = next(iter(self.paused_threads.values()))
            if target is None:
                return {"ok": False, "error": "No paused Python thread"}
            if act == "runToCursor":
                ws_file = _normalize_py_ws_path(str(file or ""))
                try:
                    line_num = int(line or 0)
                except (TypeError, ValueError):
                    line_num = 0
                if not ws_file or line_num <= 0:
                    return {"ok": False, "error": "Valid file and line are required for runToCursor"}
                target["runToCursor"] = (ws_file, line_num)
            target["action"] = act
            self.cond.notify_all()
            return {"ok": True, "action": act, "threadId": target["threadId"]}

    def resolve_ws_file(self, co_filename: str) -> Optional[str]:
        if not co_filename:
            return None
        cached = self.file_cache.get(co_filename)
        if cached is not None:
            return cached if cached else None
        real = os.path.realpath(co_filename)
        ws = self.abs_to_ws.get(real)
        if ws is None:
            norm = real.replace("\\", "/")
            m = re.search(r"/artifacts/workspace_[^/]+/(.+)$", norm)
            if m:
                ws = _normalize_py_ws_path(m.group(1))
        self.file_cache[co_filename] = ws or ""
        return ws

    def _frame_depth(self, frame: Any) -> int:
        depth = 0
        cur = frame
        while cur is not None:
            if self.resolve_ws_file(cur.f_code.co_filename) is not None:
                depth += 1
            cur = cur.f_back
        return depth

    def _register_var_handle(self, pstate: Dict[str, Any], value: Any) -> int:
        pstate["next_var_ref"] += 1
        ref = pstate["next_var_ref"]
        pstate["var_handles"][ref] = value
        return ref

    def _make_var_dict(self, pstate: Dict[str, Any], name: str, value: Any) -> Dict[str, Any]:
        tname, preview, expandable = _format_debug_value(value)
        ref = self._register_var_handle(pstate, value) if expandable else 0
        return {
            "name": str(name),
            "type": tname,
            "value": preview,
            "variablesReference": ref,
        }

    def _collect_frame_locals(self, pstate: Dict[str, Any], frame: Any) -> List[Dict[str, Any]]:
        out: List[Dict[str, Any]] = []
        try:
            items = list(frame.f_locals.items())
        except Exception:
            return out
        for k, v in items:
            ks = str(k)
            if ks.startswith("__") and ks.endswith("__") and ks != "__name__":
                continue
            out.append(self._make_var_dict(pstate, ks, v))
        return out

    def get_variables(self, frame_id: Optional[str], variables_ref: int) -> List[Dict[str, Any]]:
        with self.lock:
            pstate = next(iter(self.paused_threads.values()), None)
            if pstate is None:
                return []
            if variables_ref and variables_ref > 0:
                target = pstate["var_handles"].get(variables_ref)
                if target is None:
                    return []
                out: List[Dict[str, Any]] = []
                if isinstance(target, dict):
                    for i, (k, v) in enumerate(target.items()):
                        if i >= 100:
                            break
                        out.append(self._make_var_dict(pstate, repr(k) if not isinstance(k, str) else k, v))
                elif isinstance(target, (list, tuple)):
                    for i, v in enumerate(target[:100]):
                        out.append(self._make_var_dict(pstate, f"[{i}]", v))
                elif isinstance(target, (set, frozenset)):
                    for i, v in enumerate(target):
                        if i >= 100:
                            break
                        out.append(self._make_var_dict(pstate, f"[{i}]", v))
                elif hasattr(target, "__dict__"):
                    try:
                        for i, (k, v) in enumerate(vars(target).items()):
                            if i >= 100:
                                break
                            out.append(self._make_var_dict(pstate, k, v))
                    except Exception:
                        pass
                return out
            if frame_id and frame_id in pstate["frame_map"]:
                return self._collect_frame_locals(pstate, pstate["frame_map"][frame_id])
            top = pstate.get("frame")
            if top is not None:
                return self._collect_frame_locals(pstate, top)
            return []

    def evaluate(self, frame_id: Optional[str], expression: str) -> Dict[str, Any]:
        expr = str(expression or "").strip()
        if not expr:
            return {"ok": False, "error": "Empty expression"}
        with self.lock:
            pstate = next(iter(self.paused_threads.values()), None)
            if pstate is None:
                return {"ok": False, "error": "No paused Python frame"}
            frame = pstate["frame_map"].get(frame_id) if frame_id else pstate.get("frame")
            if frame is None:
                return {"ok": False, "error": f"Frame not found: {frame_id}"}
            f_globals = frame.f_globals
            f_locals = frame.f_locals
        prev_trace = sys.gettrace()
        sys.settrace(None)
        try:
            try:
                val = eval(expr, f_globals, f_locals)
            except SyntaxError:
                exec(expr, f_globals, f_locals)
                return {"ok": True, "value": "None", "type": "NoneType", "variablesReference": 0}
            tname, preview, expandable = _format_debug_value(val, max_len=400)
            ref = 0
            if expandable:
                with self.lock:
                    cur = next(iter(self.paused_threads.values()), None)
                    if cur is pstate:
                        ref = self._register_var_handle(pstate, val)
            return {"ok": True, "value": preview, "type": tname, "variablesReference": ref}
        except Exception as exc:
            return {"ok": False, "error": f"{type(exc).__name__}: {exc}"}
        finally:
            sys.settrace(prev_trace)

    def _safe_eval_expr(self, expr: str, frame: Any) -> Tuple[bool, Any, Optional[str]]:
        prev_trace = sys.gettrace()
        sys.settrace(None)
        try:
            return True, eval(expr, frame.f_globals, frame.f_locals), None
        except Exception as exc:
            return False, None, f"{type(exc).__name__}: {exc}"
        finally:
            sys.settrace(prev_trace)

    def _pause_at(self, frame: Any, ws_file: str, reason: str, hit_bp_id: Optional[str]) -> None:
        tid = threading.get_ident()
        depth = self._frame_depth(frame)
        with self.lock:
            if not self.enabled:
                return
            pstate: Dict[str, Any] = {
                "threadId": tid,
                "frame": frame,
                "frame_map": {},
                "var_handles": {},
                "next_var_ref": 0,
                "action": None,
            }
            frames_payload: List[Dict[str, Any]] = []
            cur = frame
            idx = 0
            while cur is not None:
                c_ws = self.resolve_ws_file(cur.f_code.co_filename)
                if c_ws is not None:
                    fid = f"{tid}:{idx}"
                    pstate["frame_map"][fid] = cur
                    frames_payload.append({
                        "frameId": fid,
                        "name": cur.f_code.co_name,
                        "file": c_ws,
                        "line": int(cur.f_lineno),
                        "column": 1,
                        "inWorkspace": True,
                    })
                    idx += 1
                cur = cur.f_back
            top_vars = self._collect_frame_locals(pstate, frame)
            self.paused_threads[tid] = pstate
            self.pause_requested = False
            self.run_to_cursor_target = None
            payload: Dict[str, Any] = {
                "reason": reason,
                "threadId": tid,
                "file": ws_file,
                "line": int(frame.f_lineno),
                "column": 1,
                "frames": frames_payload,
                "variables": top_vars,
            }
            if hit_bp_id:
                payload["hitBreakpointId"] = hit_bp_id
            self._emit_locked("PAUSED", payload)

            while pstate["action"] is None and self.enabled:
                self.cond.wait(timeout=0.5)

            action = pstate["action"] or "continue"
            self.paused_threads.pop(tid, None)
            pstate["var_handles"].clear()
            pstate["frame_map"].clear()
            if action == "stepOver":
                self.step_mode = "step_over"
                self.step_thread_id = tid
                self.step_frame = frame
                self.step_depth = depth
            elif action == "stepInto":
                self.step_mode = "step_into"
                self.step_thread_id = tid
                self.step_frame = frame
                self.step_depth = depth
            elif action == "stepOut":
                self.step_mode = "step_out"
                self.step_thread_id = tid
                self.step_frame = frame
                self.step_depth = depth
                self.run_to_cursor_target = None
            elif action == "runToCursor" and pstate.get("runToCursor"):
                rtc_file, rtc_line = pstate["runToCursor"]
                self.step_mode = "run"
                self.step_thread_id = None
                self.step_frame = None
                self.step_depth = 0
                self.run_to_cursor_target = (rtc_file, rtc_line, tid)
            else:
                self.step_mode = "run"
                self.step_thread_id = None
                self.step_frame = None
                self.step_depth = 0
                self.run_to_cursor_target = None
            self._emit_locked("RESUMED", {"threadId": tid, "action": action})

    def run_traced(self, fn: Callable[[], Any]) -> Any:
        if not self.enabled:
            return fn()
        tid = threading.get_ident()
        dbg = self

        def trace_fn(frame: Any, event: str, arg: Any):
            if not dbg.enabled:
                return None
            if event == "call":
                ws_file = dbg.resolve_ws_file(frame.f_code.co_filename)
                if ws_file is None:
                    return None
                if (
                    dbg.step_mode != "run"
                    or dbg.pause_requested
                    or dbg.run_to_cursor_target is not None
                    or ws_file in dbg.bp_files
                ):
                    return trace_fn
                return None
            ws_file = dbg.resolve_ws_file(frame.f_code.co_filename)
            if ws_file is None:
                return None
            if event == "line":
                bp = dbg.breakpoints.get((ws_file, int(frame.f_lineno)))
                if bp is not None and bp.get("enabled"):
                    cond_expr = bp.get("condition")
                    cond_ok = True
                    if cond_expr:
                        ok, val, err = dbg._safe_eval_expr(cond_expr, frame)
                        if not ok:
                            dbg.emit_console("warn", f"Breakpoint condition error: {err}", ws_file, int(frame.f_lineno))
                            cond_ok = False
                        else:
                            cond_ok = bool(val)
                    if cond_ok:
                        log_msg = bp.get("logMessage")
                        if log_msg:
                            def _repl(match: Any) -> str:
                                expr_text = match.group(1).strip()
                                ok2, val2, err2 = dbg._safe_eval_expr(expr_text, frame)
                                return str(val2) if ok2 else f"<err: {err2}>"
                            rendered = _LOGPOINT_EXPR_RE.sub(_repl, log_msg)
                            dbg.emit_console("logpoint", rendered, ws_file, int(frame.f_lineno))
                        else:
                            dbg._pause_at(frame, ws_file, "breakpoint", bp.get("id"))
                            return trace_fn
                if dbg.pause_requested:
                    dbg._pause_at(frame, ws_file, "pause", None)
                    return trace_fn
                rtc = dbg.run_to_cursor_target
                if (
                    rtc is not None
                    and rtc[0] == ws_file
                    and rtc[1] == int(frame.f_lineno)
                    and (rtc[2] is None or rtc[2] == tid)
                ):
                    dbg.run_to_cursor_target = None
                    dbg._pause_at(frame, ws_file, "step", None)
                    return trace_fn
                if dbg.step_mode != "run" and (dbg.step_thread_id is None or dbg.step_thread_id == tid):
                    depth = dbg._frame_depth(frame)
                    if dbg.step_mode == "step_into":
                        dbg._pause_at(frame, ws_file, "step", None)
                    elif dbg.step_mode == "step_over" and (frame is dbg.step_frame or depth < dbg.step_depth):
                        dbg._pause_at(frame, ws_file, "step", None)
                    elif dbg.step_mode == "step_out" and depth < dbg.step_depth:
                        dbg._pause_at(frame, ws_file, "step", None)
            elif event == "return":
                if dbg.step_mode == "step_over" and frame is dbg.step_frame and (dbg.step_thread_id is None or dbg.step_thread_id == tid):
                    parent_ws = dbg.resolve_ws_file(frame.f_back.f_code.co_filename) if frame.f_back else None
                    if parent_ws is not None:
                        dbg.step_mode = "step_out"
                    else:
                        dbg.step_mode = "run"
                        dbg.step_frame = None
                        dbg.step_thread_id = None
            return trace_fn

        prev_active = getattr(self._trace_tls, "active", False)
        self._trace_tls.active = True
        prev_trace = sys.gettrace()
        sys.settrace(trace_fn)
        try:
            return fn()
        except Exception as exc:
            sys.settrace(prev_trace)
            if self.enabled and self.break_on_uncaught_exceptions:
                tb = exc.__traceback__
                deepest_frame = None
                deepest_ws = None
                while tb is not None:
                    ws = self.resolve_ws_file(tb.tb_frame.f_code.co_filename)
                    if ws is not None:
                        deepest_frame = tb.tb_frame
                        deepest_ws = ws
                    tb = tb.tb_next
                if deepest_frame is not None and deepest_ws is not None:
                    self.emit_console(
                        "error",
                        f"Uncaught {type(exc).__name__}: {exc}",
                        deepest_ws,
                        int(deepest_frame.f_lineno),
                    )
                    self._pause_at(deepest_frame, deepest_ws, "exception", None)
            raise
        finally:
            sys.settrace(prev_trace)
            if self._stdout_tee is not None:
                self._stdout_tee.flush_thread_buffer()
            self._trace_tls.active = prev_active


class WorkerState:
    def __init__(
        self,
        site_id: str,
        site_api_url: str,
        plugin_dir: Path,
        builtin_dir: Optional[Path],
        worker_secret: Optional[str] = None,
    ):
        self.site_id = site_id
        self.site_api_url = site_api_url
        self.configured_origin = _origin_of(site_api_url)
        self.worker_secret = worker_secret
        self.plugin_dir = plugin_dir.resolve()
        self.debugger = WorkerDebugger()
        self.default_plugins: Dict[str, PluginEntry] = {}
        if builtin_dir and builtin_dir.is_dir():
            self.default_plugins.update(_load_directory(builtin_dir, "builtin"))
        if self.plugin_dir.is_dir():
            self.default_plugins.update(_load_directory(self.plugin_dir, "plugins"))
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
                report_names = {k for k, v in state.default_plugins.items() if v.is_report}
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
                        if v.is_report:
                            report_names.add(k)
                self._send_json(
                    200,
                    {
                        "status": "UP",
                        "runtime": "python",
                        "workerProtocol": WORKER_PROTOCOL_VERSION,
                        "siteId": state.site_id,
                        "plugins": sorted(all_names),
                        "restEndpoints": sorted(rest_names),
                        "datasources": sorted(ds_names),
                        "typePlugins": sorted(type_names),
                        "formPlugins": sorted(form_names),
                        "reportPlugins": sorted(report_names),
                        "loadedArtifacts": sorted(state.artifact_plugins.keys()),
                    },
                )
                return
            if parsed.path == "/_debug/events":
                if not self._check_debug_allowed_and_secret():
                    return
                query = urllib.parse.parse_qs(parsed.query)
                try:
                    since = int((query.get("since") or ["0"])[0])
                except ValueError:
                    since = 0
                try:
                    timeout_sec = float((query.get("timeout") or ["15"])[0])
                except ValueError:
                    timeout_sec = 15.0
                self._send_json(200, state.debugger.poll_events(since, timeout_sec))
                return
            self._send_json(404, {"error": f"Not found: {parsed.path}"})

        def _check_debug_allowed_and_secret(self) -> bool:
            if os.environ.get("DATASHEET_WORKER_DEBUG_ALLOWED") != "true":
                self._send_json(403, {"error": "Local worker debugging is disabled"})
                return False
            if state.worker_secret:
                supplied = self.headers.get("X-Worker-Secret") or ""
                if not hmac.compare_digest(state.worker_secret, supplied):
                    self._send_json(401, {"error": "Unauthorized worker request"})
                    return False
            return True

        def do_POST(self) -> None:
            if state.worker_secret:
                supplied = self.headers.get("X-Worker-Secret") or ""
                if not hmac.compare_digest(state.worker_secret, supplied):
                    self._send_json(401, {"error": "Unauthorized worker request"})
                    return

            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path
            query = urllib.parse.parse_qs(parsed.query)
            try:
                body = self._read_json_body()
            except ValueError as err:
                status = 413 if "exceeds" in str(err) else 400
                self._send_json(status, {"error": f"Invalid request body: {err}"})
                return

            if path.startswith("/_debug/"):
                if os.environ.get("DATASHEET_WORKER_DEBUG_ALLOWED") != "true":
                    self._send_json(403, {"error": "Local worker debugging is disabled"})
                    return
                if path == "/_debug/enable":
                    self._send_json(200, state.debugger.enable())
                    return
                if path == "/_debug/disable":
                    self._send_json(200, state.debugger.disable())
                    return
                if path == "/_debug/breakpoints":
                    bps = body.get("breakpoints") if isinstance(body, dict) else []
                    self._send_json(200, {"breakpoints": state.debugger.set_breakpoints(bps if isinstance(bps, list) else [])})
                    return
                if path == "/_debug/options":
                    opt = body.get("breakOnUncaughtExceptions") if isinstance(body, dict) else None
                    self._send_json(200, state.debugger.set_options(opt))
                    return
                if path == "/_debug/command":
                    tid = body.get("threadId")
                    self._send_json(
                        200,
                        state.debugger.send_command(
                            str(body.get("action") or "continue"),
                            int(tid) if tid is not None else None,
                            file=body.get("file"),
                            line=body.get("line"),
                        ),
                    )
                    return
                if path == "/_debug/variables":
                    frame_id = body.get("frameId")
                    var_ref = int(body.get("variablesReference") or 0)
                    self._send_json(200, {"variables": state.debugger.get_variables(str(frame_id) if frame_id else None, var_ref)})
                    return
                if path == "/_debug/evaluate":
                    frame_id = body.get("frameId")
                    expr = str(body.get("expression") or "")
                    self._send_json(200, state.debugger.evaluate(str(frame_id) if frame_id else None, expr))
                    return
                self._send_json(404, {"error": f"Not found: {path}"})
                return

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

            if path.startswith("/report/"):
                plugin_name = urllib.parse.unquote(path[len("/report/") :])
                self._handle_report_event(plugin_name, artifact_key, body)
                return

            self._send_json(404, {"error": f"Not found: {path}"})

        def _handle_load_artifact(self, body: Dict[str, Any]) -> None:
            artifact_key = (body.get("artifactKey") or "").strip()
            if not artifact_key:
                self._send_json(400, {"error": "Missing artifactKey"})
                return
            try:
                safe_key = _sanitize_key(artifact_key)
                artifacts_root = (state.plugin_dir / "artifacts").resolve()
                target_dir = (artifacts_root / safe_key).resolve()
                if artifacts_root not in target_dir.parents:
                    raise ValueError(f"Invalid artifactKey path: {artifact_key}")
                target_dir.mkdir(parents=True, exist_ok=True)
                _clear_directory_py_files(target_dir)

                written: List[Path] = []
                file_map: Dict[str, str] = {}
                files_map = body.get("files")
                if isinstance(files_map, dict):
                    for rel_name, encoded in files_map.items():
                        norm_rel = str(rel_name).replace("\\", "/").strip()
                        if norm_rel.endswith(".py"):
                            dest = _resolve_confined_relative_py(target_dir, norm_rel, f"{safe_key}.py")
                            dest.parent.mkdir(parents=True, exist_ok=True)
                            dest.write_bytes(_decode_b64_or_utf8(encoded))
                            written.append(dest)
                            file_map[norm_rel.lstrip("/")] = os.path.realpath(str(dest))

                content_b64 = body.get("contentBase64")
                source_text = body.get("source")
                raw_file_name = body.get("fileName") or f"{safe_key}.py"
                if content_b64:
                    dest = _resolve_confined_relative_py(target_dir, raw_file_name, f"{safe_key}.py")
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    dest.write_bytes(base64.b64decode(content_b64, validate=True))
                    written.append(dest)
                    file_map[str(raw_file_name).replace("\\", "/").lstrip("/")] = os.path.realpath(str(dest))
                elif source_text is not None:
                    dest = _resolve_confined_relative_py(target_dir, raw_file_name, f"{safe_key}.py")
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    dest.write_text(str(source_text), encoding="utf-8")
                    written.append(dest)
                    file_map[str(raw_file_name).replace("\\", "/").lstrip("/")] = os.path.realpath(str(dest))

                if not written:
                    self._send_json(400, {"error": "No .py files provided in artifact payload"})
                    return

                state.debugger.register_artifact_files(artifact_key, target_dir, file_map)

                with _SYS_MODULES_LOCK:
                    sdk_dir = (os.environ.get("DATASHEET_SDK_PYTHON_DIR") or "").strip()
                    if sdk_dir and sdk_dir not in sys.path:
                        sys.path.insert(0, sdk_dir)
                    target_str = str(target_dir)
                    if target_str not in sys.path:
                        sys.path.insert(0, target_str)

                loaded: Dict[str, PluginEntry] = {}
                for p in sorted(written):
                    rel = p.relative_to(target_dir)
                    if _is_test_or_internal_py(rel):
                        continue
                    loaded.update(_discover_plugins_from_file(p, f"artifact_{safe_key}"))
                state.artifact_plugins[artifact_key] = loaded
                py_rev_idx = artifact_key.find(":python:r")
                if artifact_key.startswith("workspace:") and py_rev_idx > len("workspace:"):
                    prefix = artifact_key[: py_rev_idx + len(":python:r")]
                    for existing_key in list(state.artifact_plugins.keys()):
                        if existing_key != artifact_key and existing_key.startswith(prefix):
                            state.artifact_plugins.pop(existing_key, None)
                self._send_json(
                    200,
                    {
                        "status": "LOADED",
                        "artifactKey": artifact_key,
                        "plugins": sorted(loaded.keys()),
                        "fileMap": file_map,
                    },
                )
            except (ValueError, binascii.Error) as exc:
                self._send_json(400, {"error": f"Invalid artifact payload: {exc}"})
            except Exception as exc:
                self._send_json(500, {"error": f"Failed loading Python artifact: {exc}"})

        def _handle_invoke(self, plugin_name: str, artifact_key: Optional[str], event: Dict[str, Any]) -> None:
            entry = state.resolve(plugin_name, artifact_key)
            if entry is None:
                self._send_json(404, {"error": f"Plugin not loaded in Python worker: {plugin_name}"})
                return
            try:
                ctx = self._build_context(event.get("datasourceId"), event.get("transactionId"))
                target = entry.target
                fn = getattr(target, "handle_trigger", None) or getattr(target, "handleTrigger", None)
                if fn is None:
                    raise RuntimeError(f"Plugin '{plugin_name}' does not define handle_trigger")
                raw_res = entry.run_with_context(ctx, lambda scoped: _call_handler(fn, event, scoped), state.debugger)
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
                fn = getattr(target, "handle_request", None) or getattr(target, "handleRequest")
                raw_res = entry.run_with_context(ctx, lambda scoped: _call_handler(fn, request, scoped), state.debugger)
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
                fn = getattr(target, "handle_datasource", None) or getattr(target, "handleDatasource")
                raw_res = entry.run_with_context(ctx, lambda scoped: _call_handler(fn, request, scoped), state.debugger)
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
                fn = getattr(target, "handle_type", None) or getattr(target, "handleType")
                op_upper = str(request.get("operation") or "").upper()
                raw_res = entry.run_with_context(
                    ctx,
                    lambda scoped: _call_handler(fn, request, scoped),
                    None if op_upper == "DESCRIBE" else state.debugger,
                )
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
                fn = getattr(target, "handle_form_event", None) or getattr(target, "handleFormEvent", None)

                def invoke(scoped: Any) -> Any:
                    if callable(fn) and str(request.get("eventType") or "").upper() != "DESCRIBE":
                        return _call_handler(fn, request, scoped)
                    return _dispatch_python_form_event(target, request, scoped)

                is_desc = str(request.get("eventType") or "").upper() == "DESCRIBE"
                raw_res = entry.run_with_context(ctx, invoke, None if is_desc else state.debugger)
                self._send_json(200, _normalize_form_event_response(raw_res))
            except Exception as exc:
                self._send_json(500, {"statusCode": 500, "cancel": True, "error": f"Python form error: {exc}"})

        def _handle_report_event(self, plugin_name: str, artifact_key: Optional[str], request: Dict[str, Any]) -> None:
            entry = state.resolve(plugin_name, artifact_key)
            if entry is None:
                self._send_json(404, {"statusCode": 404, "cancel": True, "error": f"Plugin not loaded in Python worker: {plugin_name}"})
                return
            if not entry.is_report:
                self._send_json(400, {"statusCode": 400, "cancel": True, "error": f"Plugin is not a report code-behind plugin: {plugin_name}"})
                return
            try:
                ctx = self._build_context(request.get("datasourceId"), request.get("transactionId"))
                target = entry.target
                fn = getattr(target, "handle_report_event", None) or getattr(target, "handleReportEvent", None)

                def invoke(scoped: Any) -> Any:
                    if callable(fn) and str(request.get("eventType") or "").upper() != "DESCRIBE":
                        return _call_handler(fn, request, scoped)
                    return _dispatch_python_report_event(target, request, scoped)

                is_desc = str(request.get("eventType") or "").upper() == "DESCRIBE"
                raw_res = entry.run_with_context(ctx, invoke, None if is_desc else state.debugger)
                self._send_json(200, _normalize_report_event_response(raw_res))
            except Exception as exc:
                self._send_json(500, {"statusCode": 500, "cancel": True, "error": f"Python report error: {exc}"})

        def _build_context(self, datasource_id: Optional[str], tx_id: Optional[str]) -> RestSiteContext:
            auth = self.headers.get("X-Site-Auth") or self.headers.get("X-Cell-Auth") or self.headers.get("Authorization")
            if auth and auth.lower().startswith("bearer "):
                auth = auth[7:].strip()
            api_url = self.headers.get("X-Site-Api-Url") or self.headers.get("X-Cell-Api-Url") or state.site_api_url
            if not auth:
                if state.configured_origin and _origin_of(api_url) == state.configured_origin:
                    auth = os.environ.get("DATASHEET_AUTH_TOKEN")
                else:
                    auth = None
            dry_run = (self.headers.get("X-Datasheet-Dry-Run") or "").strip().lower() == "true"
            ctx = RestSiteContext(state.site_id, api_url, datasource_id, auth, dry_run=dry_run)
            if tx_id:
                ctx.join_transaction(tx_id)
            return ctx

        def _read_json_body(self) -> Dict[str, Any]:
            raw_len = self.headers.get("Content-Length", "0") or "0"
            length = int(raw_len)
            if length < 0:
                raise ValueError("Negative Content-Length")
            if length > MAX_BODY_BYTES:
                raise ValueError(f"Request body exceeds {MAX_BODY_BYTES} byte limit")
            if length == 0:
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
    host = os.environ.get("DATASHEET_WORKER_HOST", "127.0.0.1")
    port = int(os.environ.get("DATASHEET_WORKER_PORT", "9091"))
    site_id = os.environ.get("DATASHEET_SITE_ID") or os.environ.get("DATASHEET_CELL_ID") or "local-site"
    site_api_url = os.environ.get("DATASHEET_SITE_API_URL") or os.environ.get("DATASHEET_CELL_API_URL") or "http://host.docker.internal:8080"
    worker_secret = (os.environ.get("DATASHEET_WORKER_SECRET") or "").strip() or None
    plugin_dir = Path(os.environ.get("DATASHEET_PLUGIN_DIR", str(Path(__file__).parent / "plugins")))
    builtin_env = os.environ.get("DATASHEET_BUILTIN_PLUGIN_DIR", str(Path(__file__).parent / "plugins"))
    builtin_dir = Path(builtin_env) if builtin_env else None

    state = WorkerState(site_id, site_api_url, plugin_dir, builtin_dir, worker_secret=worker_secret)
    server = ThreadingHTTPServer((host, port), make_handler(state))
    server.daemon_threads = True

    def _shutdown(signum: int, frame: Any) -> None:
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, _shutdown)
    signal.signal(signal.SIGINT, _shutdown)

    actual_port = server.server_address[1]
    print(
        f"Datasheet Python Worker listening on {host}:{actual_port} "
        f"(siteId={site_id}, plugins={sorted(state.default_plugins.keys())})",
        flush=True,
    )
    server.serve_forever()


if __name__ == "__main__":
    main()
