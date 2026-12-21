/**
 * Pure helpers shared by the Workbench Grid UI and Standalone Application Player
 * for coarse, lightweight row-level editing indicators (no cell-level cursors).
 */

/**
 * Filters out the current client's own editing entry.
 * @param {any[]} editors
 * @param {string} selfClientId
 * @returns {Array<{clientId: string, subject: string, authenticated?: boolean, surface?: string, since?: string}>}
 */
export function filterRemoteEditors(editors, selfClientId) {
    if (!Array.isArray(editors) || editors.length === 0) {
        return [];
    }
    const self = String(selfClientId || "").trim();
    return editors.filter(e => e && typeof e === "object" && (!self || String(e.clientId || "").trim() !== self));
}

/**
 * Formats a single editor entry for display.
 * @param {{subject?: string, authenticated?: boolean}} editor
 * @returns {string}
 */
export function formatEditorLabel(editor) {
    if (!editor || typeof editor !== "object") {
        return "Another session";
    }
    const subj = String(editor.subject || "").trim();
    if (editor.authenticated && subj) {
        return subj;
    }
    return "Another session";
}

/**
 * Formats a concise human-readable summary of remote editors on a row or table.
 * @param {any[]} editors
 * @param {string} selfClientId
 * @returns {string}
 */
export function formatEditorsSummary(editors, selfClientId = "") {
    const remote = filterRemoteEditors(editors, selfClientId);
    if (remote.length === 0) {
        return "";
    }
    const seenClients = new Set();
    const unique = [];
    for (const e of remote) {
        const key = String(e.clientId || "");
        if (key && seenClients.has(key)) continue;
        if (key) seenClients.add(key);
        unique.push(e);
    }
    const authNames = [];
    const seenNames = new Set();
    let anonCount = 0;
    for (const e of unique) {
        if (e.authenticated && String(e.subject || "").trim()) {
            const name = String(e.subject).trim();
            if (!seenNames.has(name)) {
                seenNames.add(name);
                authNames.push(name);
            }
        } else {
            anonCount += 1;
        }
    }
    if (authNames.length === 0) {
        return anonCount === 1 ? "Another session" : `${anonCount} other sessions`;
    }
    if (anonCount === 0) {
        if (authNames.length <= 2) {
            return authNames.join(", ");
        }
        return `${authNames[0]}, ${authNames[1]} +${authNames.length - 2}`;
    }
    const tail = anonCount === 1 ? "1 other session" : `${anonCount} other sessions`;
    return `${authNames.slice(0, 2).join(", ")} + ${tail}`;
}

/**
 * Converts a server `editingRows` object into a `Map<string, Editor[]>` excluding self.
 * @param {Record<string, any[]>|null|undefined} editingRowsObj
 * @param {string} selfClientId
 * @returns {Map<string, Array<{clientId: string, subject: string, authenticated?: boolean, surface?: string, since?: string}>>}
 */
export function buildEditingMapFromPayload(editingRowsObj, selfClientId) {
    /** @type {Map<string, Array<{clientId: string, subject: string, authenticated?: boolean, surface?: string, since?: string}>>} */
    const map = new Map();
    if (!editingRowsObj || typeof editingRowsObj !== "object") {
        return map;
    }
    for (const [pkKey, editors] of Object.entries(editingRowsObj)) {
        const remote = filterRemoteEditors(editors, selfClientId);
        if (remote.length > 0) {
            map.set(String(pkKey), remote);
        }
    }
    return map;
}
