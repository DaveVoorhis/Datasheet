/**
 * Shared controller instances (`FormsController`, `TxtEditorController`)
 * populated at startup by `app.js` via `setControllers`.
 */

/**
 * @type {{
 *   formsController: import('../forms-ui.js').FormsController | null,
 *   txtEditor: import('../txt-editor-tools.js').TxtEditorController | null,
 *   textCellEditor: import('../txt-editor-tools.js').TxtEditorController | null
 * }}
 */
export const controllers = {
    formsController: null,
    txtEditor: null,
    textCellEditor: null
};

/**
 * @param {typeof controllers} instances
 */
export function setControllers(instances) {
    Object.assign(controllers, instances);
}
