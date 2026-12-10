"use strict";

/**
 * Datasheet JavaScript/Node.js Worker (ds-runtime-js).
 *
 * Implements the Uniform Cell Worker HTTP contract:
 *   - GET  /health
 *   - POST /artifacts/load
 *   - POST /invoke/{plugin}
 *   - POST /endpoint/{plugin}
 */

const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");
const { RestCellContext } = require("./cell-context");

function registerExportedPlugin(targetMap, fallbackName, candidate) {
    if (!candidate) {
        return;
    }
    let inst = candidate;
    if (typeof candidate === "function") {
        // Class constructor or factory
        if (candidate.prototype && (candidate.prototype.handleTrigger || candidate.prototype.handleRequest)) {
            inst = new candidate();
        } else {
            return;
        }
    }
    if (typeof inst !== "object") {
        return;
    }
    const hasTrigger = typeof inst.handleTrigger === "function" || typeof inst.handle_trigger === "function";
    const hasRequest = typeof inst.handleRequest === "function" || typeof inst.handle_request === "function";
    if (!hasTrigger && !hasRequest) {
        return;
    }
    const name = typeof inst.getName === "function"
        ? inst.getName()
        : (inst.name || fallbackName || inst.constructor?.name || "UnnamedPlugin");
    targetMap.set(String(name), { name: String(name), target: inst, isEndpoint: hasRequest });
}

function loadJsFile(filePath, targetMap) {
    const resolved = path.resolve(filePath);
    delete require.cache[resolved];
    const mod = require(resolved);
    const stem = path.basename(filePath, path.extname(filePath));
    if (mod && typeof mod === "object") {
        if (mod.plugins && typeof mod.plugins === "object") {
            for (const [k, v] of Object.entries(mod.plugins)) {
                registerExportedPlugin(targetMap, k, v);
            }
        }
        if (typeof mod.handleTrigger === "function" || typeof mod.handleRequest === "function") {
            registerExportedPlugin(targetMap, mod.pluginName || stem, mod);
        }
        for (const [k, v] of Object.entries(mod)) {
            if (k !== "plugins") {
                registerExportedPlugin(targetMap, k, v);
            }
        }
    } else if (typeof mod === "function") {
        registerExportedPlugin(targetMap, stem, mod);
    }
}

function loadDirectory(dirPath) {
    const map = new Map();
    if (!dirPath || !fs.existsSync(dirPath) || !fs.statSync(dirPath).isDirectory()) {
        return map;
    }
    for (const entry of fs.readdirSync(dirPath).sort()) {
        if (entry.endsWith(".js") && !entry.startsWith("_")) {
            loadJsFile(path.join(dirPath, entry), map);
        }
    }
    return map;
}

function normalizeActionResponse(result) {
    if (!result) {
        return { status: "APPROVED" };
    }
    if (typeof result === "object") {
        let status = String(result.status || "APPROVED").toUpperCase();
        if (status === "APPROVE") status = "APPROVED";
        if (status === "REJECT") status = "REJECTED";
        if (status === "MODIFY") status = "MODIFIED";
        const out = { status };
        if (result.reason !== undefined && result.reason !== null) {
            out.reason = String(result.reason);
        }
        if (result.modifiedValue !== undefined) {
            out.modifiedValue = result.modifiedValue;
        }
        if (result.metadata !== undefined && result.metadata !== null) {
            out.metadata = result.metadata;
        }
        return out;
    }
    return { status: "APPROVED", metadata: { result } };
}

function normalizeEndpointResponse(result) {
    if (result && typeof result === "object" && (result.statusCode !== undefined || result.status_code !== undefined)) {
        return {
            statusCode: Number(result.statusCode ?? result.status_code ?? 200),
            headers: result.headers || {},
            body: result.body ?? null
        };
    }
    return { statusCode: 200, headers: {}, body: result ?? null };
}

function readJsonBody(req) {
    return new Promise((resolve, reject) => {
        const chunks = [];
        req.on("data", (chunk) => chunks.push(chunk));
        req.on("end", () => {
            const raw = Buffer.concat(chunks).toString("utf8").trim();
            if (!raw) {
                resolve({});
                return;
            }
            try {
                resolve(JSON.parse(raw));
            } catch (err) {
                reject(err);
            }
        });
        req.on("error", reject);
    });
}

function sendJson(res, status, payload) {
    const body = Buffer.from(JSON.stringify(payload), "utf8");
    res.writeHead(status, {
        "Content-Type": "application/json; charset=utf-8",
        "Content-Length": String(body.length)
    });
    res.end(body);
}

function startWorker() {
    const port = Number(process.env.DATASHEET_WORKER_PORT || "9092");
    const cellId = process.env.DATASHEET_CELL_ID || "local-cell";
    const cellApiUrl = process.env.DATASHEET_CELL_API_URL || "http://host.docker.internal:8080";
    const pluginDir = path.resolve(process.env.DATASHEET_PLUGIN_DIR || path.join(__dirname, "plugins"));
    const builtinDir = process.env.DATASHEET_BUILTIN_PLUGIN_DIR
        ? path.resolve(process.env.DATASHEET_BUILTIN_PLUGIN_DIR)
        : path.join(__dirname, "plugins");

    const defaultPlugins = new Map();
    for (const [k, v] of loadDirectory(builtinDir)) {
        defaultPlugins.set(k, v);
    }
    for (const [k, v] of loadDirectory(pluginDir)) {
        defaultPlugins.set(k, v);
    }
    const artifactPlugins = new Map();

    function resolvePlugin(pluginName, artifactKey) {
        if (artifactKey && artifactPlugins.has(artifactKey)) {
            const scoped = artifactPlugins.get(artifactKey);
            if (scoped.has(pluginName)) {
                return scoped.get(pluginName);
            }
        }
        return defaultPlugins.get(pluginName) || null;
    }

    function buildContext(req, datasourceId, txId) {
        let auth = req.headers["x-cell-auth"] || req.headers.authorization || null;
        if (auth && /^bearer /i.test(auth)) {
            auth = auth.slice(7).trim();
        }
        const apiUrl = req.headers["x-cell-api-url"] || cellApiUrl;
        const ctx = new RestCellContext(cellId, apiUrl, datasourceId, auth);
        if (txId) {
            ctx.joinTransaction(txId);
        }
        return ctx;
    }

    const server = http.createServer(async (req, res) => {
        const parsedUrl = new URL(req.url, "http://localhost");
        const pathname = parsedUrl.pathname;

        if (req.method === "GET" && pathname === "/health") {
            const allPlugins = new Set(defaultPlugins.keys());
            const restEndpoints = new Set();
            for (const [k, v] of defaultPlugins) {
                if (v.isEndpoint) restEndpoints.add(k);
            }
            for (const scoped of artifactPlugins.values()) {
                for (const [k, v] of scoped) {
                    allPlugins.add(k);
                    if (v.isEndpoint) restEndpoints.add(k);
                }
            }
            sendJson(res, 200, {
                status: "UP",
                runtime: "js",
                cellId,
                plugins: [...allPlugins].sort(),
                restEndpoints: [...restEndpoints].sort(),
                loadedArtifacts: [...artifactPlugins.keys()].sort()
            });
            return;
        }

        if (req.method !== "POST") {
            sendJson(res, 405, { error: "Method Not Allowed" });
            return;
        }

        let body;
        try {
            body = await readJsonBody(req);
        } catch (err) {
            sendJson(res, 400, { error: `Invalid JSON body: ${err.message}` });
            return;
        }

        if (pathname === "/artifacts/load") {
            const artifactKey = String(body.artifactKey || "").trim();
            if (!artifactKey) {
                sendJson(res, 400, { error: "Missing artifactKey" });
                return;
            }
            const safeKey = artifactKey.replace(/[^A-Za-z0-9._-]/g, "_");
            const targetDir = path.join(pluginDir, "artifacts", safeKey);
            fs.mkdirSync(targetDir, { recursive: true });
            const written = [];

            if (body.files && typeof body.files === "object") {
                for (const [relName, encoded] of Object.entries(body.files)) {
                    const base = path.basename(relName);
                    if (base.endsWith(".js") || base.endsWith(".cjs")) {
                        const dest = path.join(targetDir, base);
                        let buf;
                        try {
                            buf = Buffer.from(String(encoded), "base64");
                            // If not valid base64 text or looks like plain JS, keep raw if decode mangled
                            if (buf.length === 0 && String(encoded).length > 0) {
                                buf = Buffer.from(String(encoded), "utf8");
                            }
                        } catch {
                            buf = Buffer.from(String(encoded), "utf8");
                        }
                        fs.writeFileSync(dest, buf);
                        written.push(dest);
                    }
                }
            }
            if (body.contentBase64) {
                const fileName = path.basename(body.fileName || `${safeKey}.js`);
                const dest = path.join(targetDir, fileName);
                fs.writeFileSync(dest, Buffer.from(String(body.contentBase64), "base64"));
                written.push(dest);
            } else if (body.source !== undefined) {
                const fileName = path.basename(body.fileName || `${safeKey}.js`);
                const dest = path.join(targetDir, fileName);
                fs.writeFileSync(dest, String(body.source), "utf8");
                written.push(dest);
            }

            if (written.length === 0) {
                sendJson(res, 400, { error: "No .js files provided in artifact payload" });
                return;
            }

            const scoped = new Map();
            try {
                for (const f of written) {
                    loadJsFile(f, scoped);
                }
            } catch (err) {
                sendJson(res, 500, { error: `Failed loading JS artifact: ${err.message}` });
                return;
            }
            artifactPlugins.set(artifactKey, scoped);
            sendJson(res, 200, {
                status: "LOADED",
                artifactKey,
                plugins: [...scoped.keys()].sort()
            });
            return;
        }

        const artifactKey = req.headers["x-plugin-artifact"] || parsedUrl.searchParams.get("artifactKey") || null;

        if (pathname.startsWith("/invoke/")) {
            const pluginName = decodeURIComponent(pathname.slice("/invoke/".length));
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, { error: `Plugin not loaded in JS worker: ${pluginName}` });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, body.transactionId || null);
                const target = entry.target;
                if (typeof target.onAttach === "function") await target.onAttach(ctx);
                else if (typeof target.on_attach === "function") await target.on_attach(ctx);

                const fn = target.handleTrigger || target.handle_trigger;
                if (typeof fn !== "function") {
                    sendJson(res, 500, {
                        status: "REJECTED",
                        reason: `JS worker error: Plugin '${pluginName}' does not define handleTrigger`
                    });
                    return;
                }
                const raw = await fn.call(target, body, ctx);
                sendJson(res, 200, normalizeActionResponse(raw));
            } catch (err) {
                sendJson(res, 500, { status: "REJECTED", reason: `JS worker error: ${err.message}` });
            }
            return;
        }

        if (pathname.startsWith("/endpoint/")) {
            const pluginName = decodeURIComponent(pathname.slice("/endpoint/".length));
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, {
                    statusCode: 404,
                    headers: {},
                    body: { error: `Plugin not loaded in JS worker: ${pluginName}` }
                });
                return;
            }
            if (!entry.isEndpoint) {
                sendJson(res, 400, {
                    statusCode: 400,
                    headers: {},
                    body: { error: `Plugin does not implement handleRequest: ${pluginName}` }
                });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, body.transactionId || null);
                const target = entry.target;
                if (typeof target.onAttach === "function") await target.onAttach(ctx);
                else if (typeof target.on_attach === "function") await target.on_attach(ctx);

                const fn = target.handleRequest || target.handle_request;
                const raw = await fn.call(target, body, ctx);
                sendJson(res, 200, normalizeEndpointResponse(raw));
            } catch (err) {
                sendJson(res, 500, {
                    statusCode: 500,
                    headers: {},
                    body: { error: `JS endpoint error: ${err.message}` }
                });
            }
            return;
        }

        sendJson(res, 404, { error: `Not found: ${pathname}` });
    });

    server.listen(port, "0.0.0.0", () => {
        const addr = server.address();
        console.log(
            `Datasheet JS Worker listening on port ${addr.port} (cellId=${cellId}, plugins=${JSON.stringify([...defaultPlugins.keys()])})`
        );
    });
}

startWorker();
