/**
 * Typed late-bound action registry used to keep module dependencies strictly
 * acyclic (lower layers call higher-layer actions without circular imports).
 * All properties are populated once at startup in `app.js` via `registerActions`.
 */

/** @type {import('./types.js').AppActions} */
export const actions = /** @type {any} */ ({});

/**
 * @param {Partial<import('./types.js').AppActions>} impl
 */
export function registerActions(impl) {
    Object.assign(actions, impl);
}
