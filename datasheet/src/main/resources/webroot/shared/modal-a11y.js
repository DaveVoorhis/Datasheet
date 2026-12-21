/**
 * Lightweight accessibility helpers for modal dialogs (focus save/restore,
 * Tab focus trapping, and ARIA visibility sync).
 */

const FOCUSABLE_SELECTOR = [
    "a[href]",
    "button:not([disabled])",
    "input:not([disabled]):not([type='hidden'])",
    "select:not([disabled])",
    "textarea:not([disabled])",
    "[tabindex]:not([tabindex='-1'])"
].join(", ");

/** @type {WeakMap<HTMLElement, HTMLElement | null>} */
const previousFocusMap = new WeakMap();

/**
 * Saves the currently focused element and moves focus inside `modalEl`.
 * @param {HTMLElement | null | undefined} modalEl
 * @param {HTMLElement | null} [preferredEl=null]
 */
export function focusModal(modalEl, preferredEl = null) {
    if (!modalEl) return;
    const active = document.activeElement;
    previousFocusMap.set(modalEl, active instanceof HTMLElement ? active : null);
    const target = preferredEl || modalEl.querySelector(FOCUSABLE_SELECTOR);
    if (target instanceof HTMLElement) {
        target.focus({ preventScroll: true });
    }
}

/**
 * Restores focus to the element that was active before `modalEl` opened.
 * @param {HTMLElement | null | undefined} modalEl
 */
export function restoreModalFocus(modalEl) {
    if (!modalEl) return;
    const prev = previousFocusMap.get(modalEl);
    previousFocusMap.delete(modalEl);
    if (prev && prev.isConnected && typeof prev.focus === "function") {
        prev.focus({ preventScroll: true });
    }
}

/**
 * Traps Tab/Shift+Tab cycling within an open modal element.
 * Returns true if the event was handled.
 * @param {KeyboardEvent} event
 * @param {HTMLElement | null | undefined} modalEl
 * @returns {boolean}
 */
export function trapModalFocus(event, modalEl) {
    if (!modalEl || event.key !== "Tab" || modalEl.classList.contains("hidden")) {
        return false;
    }
    const items = Array.from(modalEl.querySelectorAll(FOCUSABLE_SELECTOR))
        .filter(el => el instanceof HTMLElement && el.offsetParent !== null);
    if (items.length === 0) return false;
    const first = items[0];
    const last = items[items.length - 1];
    const active = document.activeElement;
    if (event.shiftKey) {
        if (active === first || !modalEl.contains(active)) {
            event.preventDefault();
            last.focus();
            return true;
        }
    } else if (active === last || !modalEl.contains(active)) {
        event.preventDefault();
        first.focus();
        return true;
    }
    return false;
}
