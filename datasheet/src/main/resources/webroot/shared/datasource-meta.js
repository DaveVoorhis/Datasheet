/**
 * Shared datasource catalog builder for dropdowns across the Workbench
 * (Report Designer, Schema Lookups, ds:// Sharing, and View Designer).
 */

/**
 * @typedef {{
 *   id: string,
 *   label: string,
 *   kind: string,
 *   tables: string[],
 *   queryable: boolean
 * }} DatasourceCatalogEntry
 */

/**
 * Collects a normalized, deduplicated list of available datasources from `siteInfo`.
 * Derived views are consolidated under the single `"views"` datasource entry so
 * selectors never collapse multiple views into a single mislabeled option.
 *
 * @param {any} siteInfo
 * @param {{
 *   includeGit?: boolean,
 *   includeSystemChildren?: boolean,
 *   excludeDerivedId?: string | null,
 *   includeCountsInViewsLabel?: boolean
 * }} [options]
 * @returns {DatasourceCatalogEntry[]}
 */
export function collectAllDatasources(siteInfo, options = {}) {
    const {
        includeGit = false,
        includeSystemChildren = true,
        excludeDerivedId = null,
        includeCountsInViewsLabel = false
    } = options;
    const info = siteInfo || {};
    /** @type {DatasourceCatalogEntry[]} */
    const out = [];
    const seen = new Set();

    const push = (entry) => {
        if (!entry || !entry.id) return;
        const key = String(entry.id).toLowerCase();
        if (seen.has(key)) return;
        seen.add(key);
        out.push(entry);
    };

    for (const ds of info.datasources || []) {
        push({
            id: ds.id,
            label: `${ds.id} (SQL${ds.databaseProduct ? ` · ${ds.databaseProduct}` : ""})`,
            kind: "SQL",
            tables: ds.tables || [],
            queryable: true
        });
    }
    for (const rs of info.restDatasources || []) {
        push({
            id: `rest:${rs.id}`,
            label: `rest:${rs.id} (REST)`,
            kind: "REST",
            tables: (rs.resources || []).map(res => res.name),
            queryable: false
        });
    }
    for (const ext of info.dsDatasources || info.externalDatasources || []) {
        const id = ext.datasourceId || `ds:${ext.id}`;
        push({
            id,
            label: `${id} (ds://${(ext.siteId || ext.cellId) ? ` · ${ext.siteId || ext.cellId}` : ""})`,
            kind: "DS",
            tables: ext.tables || [],
            queryable: Boolean(ext.allowQuery)
        });
    }
    for (const prog of info.programmaticDatasources || []) {
        const id = prog.datasourceId || `prog:${prog.id}`;
        push({
            id,
            label: `${id} (Programmatic${prog.pluginName ? ` · ${prog.pluginName}` : ""})`,
            kind: "PROGRAMMATIC",
            tables: prog.tables || [],
            queryable: Boolean(prog.supportsQuery)
        });
    }
    for (const f of info.fileDatasources || []) {
        const id = f.datasourceId || `file:${f.id}`;
        push({
            id,
            label: `${id} (${f.format || "FILE"})`,
            kind: "FILE",
            tables: f.tables || [],
            queryable: false
        });
    }

    const derivedList = (info.derivedDatasources || []).filter(
        d => !excludeDerivedId || String(d.id || "").toLowerCase() !== String(excludeDerivedId).toLowerCase()
    );
    if (derivedList.length > 0) {
        push({
            id: "views",
            label: includeCountsInViewsLabel ? `views (Views · ${derivedList.length})` : "views (Views)",
            kind: "VIEW",
            tables: derivedList.map(d => d.id),
            queryable: true
        });
    }

    if (includeGit) {
        for (const repo of info.gitRepos || []) {
            const name = typeof repo === "string" ? repo : repo?.name;
            if (!name) continue;
            push({
                id: `git:${name}`,
                label: `git:${name} (Git)`,
                kind: "GIT",
                tables: ["Commits", "Branches", "Source_Files"],
                queryable: false
            });
        }
    }

    if (info.systemDatasource) {
        const sysId = info.systemDatasource.id || "site:system";
        push({
            id: sysId,
            label: `${sysId} (System)`,
            kind: "SYSTEM",
            tables: (info.systemDatasource.tables || []).map(t => t.name),
            queryable: true
        });
    }
    for (const sysDs of info.systemDatasources || []) {
        if (!sysDs?.id || sysDs.id === "site:system" || sysDs.id === "cell:system") continue;
        push({
            id: sysDs.id,
            label: `${sysDs.id} (System)`,
            kind: sysDs.kind || "SYSTEM",
            tables: (sysDs.tables || []).map(t => t.name),
            queryable: false
        });
        if (includeSystemChildren) {
            for (const child of sysDs.children || []) {
                if (!child?.id) continue;
                push({
                    id: child.id,
                    label: `${child.id} (System)`,
                    kind: child.kind || sysDs.kind || "SYSTEM",
                    tables: (child.tables || []).map(t => t.name),
                    queryable: false
                });
            }
        }
    }
    return out;
}
