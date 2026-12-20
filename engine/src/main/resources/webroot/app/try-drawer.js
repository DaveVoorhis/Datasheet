import { els } from "./dom.js";
import { state } from "./state.js";
import { apiJson } from "./api.js";
import { actions as appActions } from "./actions.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";

/** @type {any} */
let tryBodyEditor = null;

function ensureTryBodyEditor() {
    if (tryBodyEditor) return tryBodyEditor;
    if (!els.tryRequestBody) return null;
    tryBodyEditor = upgradeTextareaToCodeEditor(els.tryRequestBody, {
        language: "json",
        compact: true,
        onOpenWorkbench: (ed) => {
            void appActions.openCodeBufferInWorkbench?.({
                title: `Request JSON Body · ${state.tryTarget?.method || ""} ${els.tryUrlInput?.value || ""}`.trim(),
                content: ed.getValue(),
                language: "json",
                saveLabel: "Apply Request Body",
                returnPanelEl: els.tryDrawer,
                onSave: (next) => {
                    setTryBodyValue(next);
                    return true;
                }
            });
        }
    });
    return tryBodyEditor;
}

function getTryBodyValue() {
    const ed = ensureTryBodyEditor();
    return ed ? ed.getValue() : (els.tryRequestBody?.value || "");
}

function setTryBodyValue(val) {
    const ed = ensureTryBodyEditor();
    if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
    else if (els.tryRequestBody) els.tryRequestBody.value = String(val ?? "");
}

export function openHostedTryDrawer(endpointRow) {
    const method = (endpointRow.method || "GET").toUpperCase();
    state.tryTarget = { mode: "hosted", method, row: endpointRow };
    els.tryMethodBadge.textContent = method;
    els.tryMethodBadge.className = `method-badge ${method}`;

    let samplePath = endpointRow.pathTemplate || "/";
    samplePath = samplePath.replace(/:sku\b|\{sku}/g, "SKU-1001")
        .replace(/:id\b|\{id}/g, "1");
    let qs = "";
    if (endpointRow.defaultParams && typeof endpointRow.defaultParams === "object") {
        const sp = new URLSearchParams();
        for (const [k, v] of Object.entries(endpointRow.defaultParams)) {
            sp.set(k, String(v));
        }
        if (sp.toString()) qs = "?" + sp.toString();
    }
    els.tryUrlInput.value = `/endpoints${samplePath}${qs}`;

    if (method === "POST" || method === "PUT" || method === "PATCH") {
        setTryBodyValue(JSON.stringify(endpointRow.sampleBody ?? {}, null, 2));
    } else {
        setTryBodyValue("");
    }
    els.tryStatusBadge.textContent = "Ready";
    els.tryStatusBadge.className = "status-badge";
    els.tryResponseBody.textContent = "Click \"Send Request\" to invoke this hosted Cell endpoint.";
    els.tryDrawer.classList.remove("hidden");
}

export function openRestProxyTryDrawer(restId, operation) {
    const method = (operation.method || "POST").toUpperCase();
    state.tryTarget = { mode: "rest-proxy", restId, method, operation };
    els.tryMethodBadge.textContent = method;
    els.tryMethodBadge.className = `method-badge ${method}`;

    let path = operation.pathTemplate || "/";
    let qs = "";
    if (Array.isArray(operation.queryParams) && operation.queryParams.length > 0) {
        const sp = new URLSearchParams();
        for (const qp of operation.queryParams) {
            if (qp.defaultValue != null) {
                sp.set(qp.name, String(qp.defaultValue));
            }
        }
        if (sp.toString()) qs = "?" + sp.toString();
    }
    els.tryUrlInput.value = `${path}${qs}`;
    if (operation.sampleBody != null) {
        setTryBodyValue(JSON.stringify(operation.sampleBody, null, 2));
    } else if (method === "POST" || method === "PUT" || method === "PATCH") {
        setTryBodyValue("{}");
    } else {
        setTryBodyValue("");
    }
    els.tryStatusBadge.textContent = `Proxy via rest:${restId}`;
    els.tryStatusBadge.className = "status-badge";
    els.tryResponseBody.textContent = `Click "Send Request" to proxy ${method} via rest:${restId} (server-side auth applied automatically).`;
    els.tryDrawer.classList.remove("hidden");
}

export async function sendTryRequest() {
    if (!state.tryTarget) return;
    const method = state.tryTarget.method;
    const rawInput = els.tryUrlInput.value.trim();

    if (state.tryTarget.mode === "rest-proxy") {
        const [pathPart, queryPart] = rawInput.split("?", 2);
        const queryParams = {};
        if (queryPart) {
            for (const [k, v] of new URLSearchParams(queryPart).entries()) {
                queryParams[k] = v;
            }
        }
        let bodyPayload = null;
        if (method !== "GET" && method !== "HEAD" && getTryBodyValue().trim()) {
            try {
                bodyPayload = JSON.parse(getTryBodyValue());
            } catch (err) {
                els.tryStatusBadge.textContent = "Invalid JSON";
                els.tryStatusBadge.className = "status-badge err";
                els.tryResponseBody.textContent = err.message;
                return;
            }
        }
        els.tryStatusBadge.textContent = "Sending…";
        els.tryStatusBadge.className = "status-badge";
        const res = await apiJson(`/api/v1/rest/${encodeURIComponent(state.tryTarget.restId)}/proxy`, {
            method: "POST",
            body: JSON.stringify({
                method,
                path: pathPart || "/",
                queryParams,
                body: bodyPayload
            }),
            actionLabel: `Proxy ${method} ${pathPart || "/"}`,
            retryFn: () => sendTryRequest(),
            isMutation: method !== "GET" && method !== "HEAD"
        });
        if (res.networkError) {
            els.tryStatusBadge.textContent = "Disconnected";
            els.tryStatusBadge.className = "status-badge err";
            els.tryResponseBody.textContent = res.data?.error || "Unable to reach Cell Engine server.";
            return;
        }
        const upstreamStatus = res.data?.statusCode ?? res.status;
        const ok = res.data?.success ?? res.ok;
        els.tryStatusBadge.textContent = `HTTP ${upstreamStatus}`;
        els.tryStatusBadge.className = `status-badge ${ok ? "ok" : "err"}`;
        els.tryResponseBody.textContent = JSON.stringify(res.data?.body ?? res.data, null, 2);
        return;
    }

    const opts = {
        method,
        actionLabel: `Invoke ${method} ${rawInput}`,
        retryFn: () => sendTryRequest(),
        isMutation: method !== "GET" && method !== "HEAD"
    };
    if (method !== "GET" && method !== "HEAD" && getTryBodyValue().trim()) {
        opts.body = getTryBodyValue();
    }
    const res = await apiJson(rawInput, opts);
    if (res.networkError) {
        els.tryStatusBadge.textContent = "Disconnected";
        els.tryStatusBadge.className = "status-badge err";
        els.tryResponseBody.textContent = res.data?.error || "Unable to reach Cell Engine server.";
        return;
    }
    els.tryStatusBadge.textContent = `HTTP ${res.status}`;
    els.tryStatusBadge.className = `status-badge ${res.ok ? "ok" : "err"}`;
    els.tryResponseBody.textContent = JSON.stringify(res.data, null, 2);
}

export function wireTryDrawerEvents() {
    ensureTryBodyEditor();
    // Try drawer events
    els.tryCloseBtn.addEventListener("click", () => els.tryDrawer.classList.add("hidden"));
    els.trySendBtn.addEventListener("click", sendTryRequest);
}
