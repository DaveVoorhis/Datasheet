/**
 * Shared DOM, URL safety, and async button utilities for both the Workbench
 * and the standalone Application Player.
 */

/**
 * Escapes untrusted text for safe insertion into HTML element content or
 * double/single-quoted HTML attributes.
 * @param {unknown} text
 * @returns {string}
 */
export function escapeHtml(text) {
    return String(text ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;")
        .replace(/'/g, "&#39;");
}

/**
 * Returns true when `url` resolves to the same origin as `window.location`.
 * Relative URLs resolve against `window.location.href` and are same-origin.
 * @param {string} url
 * @returns {boolean}
 */
export function isSameOriginUrl(url) {
    if (!url || typeof url !== "string") return false;
    try {
        const parsed = new URL(url, window.location.href);
        return parsed.origin === window.location.origin;
    } catch {
        return false;
    }
}

/**
 * Allows only safe image URLs: relative paths, same-origin http(s) URLs,
 * https/http URLs, or base64 data URIs for safe raster/vector image types.
 * Returns `fallback` for anything else (such as `javascript:` or `data:text/html`).
 * @param {unknown} rawUrl
 * @param {string} [fallback="/logo.svg"]
 * @returns {string}
 */
export function sanitizeImageUrl(rawUrl, fallback = "/logo.svg") {
    const val = String(rawUrl ?? "").trim();
    if (!val) return fallback;
    if (/^data:image\/(?:png|jpeg|jpg|gif|webp|bmp|x-icon|vnd\.microsoft\.icon|svg\+xml);base64,/i.test(val)) {
        return val;
    }
    if (val.startsWith("/") && !val.startsWith("//")) {
        return val;
    }
    try {
        const parsed = new URL(val, window.location.href);
        if (parsed.protocol === "https:" || parsed.protocol === "http:") {
            return val;
        }
    } catch {
        // invalid URL
    }
    return fallback;
}

/**
 * Runs an async button handler while disabling the button to prevent
 * duplicate submissions and optionally showing a temporary busy label.
 * @template T
 * @param {HTMLButtonElement | null | undefined} btn
 * @param {() => Promise<T>} fn
 * @param {string | null} [busyText=null]
 * @returns {Promise<T | undefined>}
 */
export async function withBusyButton(btn, fn, busyText = null) {
    if (!btn) return await fn();
    if (btn.disabled) return undefined;
    const prevDisabled = btn.disabled;
    const prevText = btn.textContent;
    btn.disabled = true;
    btn.setAttribute("aria-busy", "true");
    if (busyText !== null) {
        btn.textContent = busyText;
    }
    try {
        return await fn();
    } finally {
        btn.disabled = prevDisabled;
        btn.removeAttribute("aria-busy");
        if (busyText !== null) {
            btn.textContent = prevText;
        }
    }
}
