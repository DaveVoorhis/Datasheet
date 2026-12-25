export const COL_DRAG_MIME = "application/x-datasheet-col";

const COL_DRAG_GRIP_SVG = `<svg width="8" height="12" viewBox="0 0 8 12" fill="currentColor" aria-hidden="true"><circle cx="2" cy="2" r="1.1"/><circle cx="6" cy="2" r="1.1"/><circle cx="2" cy="6" r="1.1"/><circle cx="6" cy="6" r="1.1"/><circle cx="2" cy="10" r="1.1"/><circle cx="6" cy="10" r="1.1"/></svg>`;

const AUTO_SCROLL_EDGE_PX = 44;
const AUTO_SCROLL_MAX_STEP = 16;

/**
 * Resolves whether a dragged column dropped onto `targetIdx` should land
 * "before" or "after" the target column.
 * Adjacent targets always resolve to the side that actually moves the column,
 * eliminating dead-half UX; exact-center drops break ties by drag direction.
 */
export function resolveDropPosition(clientCoord, rect, fromIdx, targetIdx, axis = "horizontal") {
    if (fromIdx < 0 || targetIdx < 0 || fromIdx === targetIdx || !rect) {
        return null;
    }
    if (targetIdx === fromIdx - 1) {
        return "before";
    }
    if (targetIdx === fromIdx + 1) {
        return "after";
    }
    const mid = axis === "vertical"
        ? (rect.top + rect.height / 2)
        : (rect.left + rect.width / 2);
    if (Math.abs(clientCoord - mid) <= 1) {
        return fromIdx < targetIdx ? "after" : "before";
    }
    return clientCoord < mid ? "before" : "after";
}

/**
 * Computes a new column name ordering after moving `sourceCol` before or after
 * `targetCol`. Returns null if inputs are invalid or the order is unchanged.
 */
export function computeReorderedColumnNames(currentNames, sourceCol, targetCol, position) {
    if (!Array.isArray(currentNames) || !sourceCol || !targetCol || sourceCol === targetCol) {
        return null;
    }
    if (!currentNames.includes(sourceCol) || !currentNames.includes(targetCol)) {
        return null;
    }
    const next = currentNames.filter(n => n !== sourceCol);
    const nextTargetIdx = next.indexOf(targetCol);
    if (nextTargetIdx < 0) {
        return null;
    }
    const insertIdx = position === "after" ? nextTargetIdx + 1 : nextTargetIdx;
    next.splice(insertIdx, 0, sourceCol);
    if (next.length === currentNames.length && next.every((n, i) => n === currentNames[i])) {
        return null;
    }
    return next;
}

/**
 * Creates a visual grip handle element placed inside reorderable column headers.
 */
export function createColumnDragHandle(colName) {
    const handle = document.createElement("span");
    handle.className = "col-drag-handle";
    handle.setAttribute("aria-hidden", "true");
    handle.title = `Drag to reorder column '${colName}'`;
    handle.innerHTML = COL_DRAG_GRIP_SVG;
    return handle;
}

/**
 * Reusable HTML5 drag-and-drop controller for table column headers and
 * optional matching filter row cells.
 */
export function createColumnDragController({
    getOrderedColNames,
    onReorder,
    axis = "horizontal",
    getScrollContainer = null,
    getLeftStickyWidth = () => 0,
    getTopStickyHeight = () => 0,
    dropBeforeClass = null,
    dropAfterClass = null,
    isResizeActive = () => false,
    onDragStart = null
}) {
    const isVertical = axis === "vertical";
    const beforeCls = dropBeforeClass || (isVertical ? "row-drop-before" : "col-drop-before");
    const afterCls = dropAfterClass || (isVertical ? "row-drop-after" : "col-drop-after");
    let sourceCol = null;
    let sourceTh = null;
    let dropTarget = null; // { colName, position, headerTh, extraEls }
    let suppressClickUntil = 0;
    let autoScrollRaf = null;
    let autoScrollVelocity = 0;
    const headerThByCol = new Map();
    const extraElsByCol = new Map();

    function addExtraEl(colName, el) {
        if (!colName || !el) return;
        let list = extraElsByCol.get(colName);
        if (!list) {
            list = new Set();
            extraElsByCol.set(colName, list);
        }
        list.add(el);
    }

    function stopAutoScroll() {
        autoScrollVelocity = 0;
        if (autoScrollRaf !== null) {
            window.cancelAnimationFrame(autoScrollRaf);
            autoScrollRaf = null;
        }
    }

    function stepAutoScroll() {
        autoScrollRaf = null;
        if (!sourceCol || autoScrollVelocity === 0) {
            autoScrollVelocity = 0;
            return;
        }
        const container = typeof getScrollContainer === "function" ? getScrollContainer() : null;
        if (!container) {
            autoScrollVelocity = 0;
            return;
        }
        if (isVertical) {
            const prev = container.scrollTop;
            container.scrollTop += autoScrollVelocity;
            if (container.scrollTop !== prev) {
                autoScrollRaf = window.requestAnimationFrame(stepAutoScroll);
            } else {
                autoScrollVelocity = 0;
            }
        } else {
            const prev = container.scrollLeft;
            container.scrollLeft += autoScrollVelocity;
            if (container.scrollLeft !== prev) {
                autoScrollRaf = window.requestAnimationFrame(stepAutoScroll);
            } else {
                autoScrollVelocity = 0;
            }
        }
    }

    function updateAutoScroll(clientX, clientY) {
        const container = typeof getScrollContainer === "function" ? getScrollContainer() : null;
        if (!container) {
            stopAutoScroll();
            return;
        }
        if (isVertical) {
            if (container.scrollHeight <= container.clientHeight) {
                stopAutoScroll();
                return;
            }
            const rect = container.getBoundingClientRect();
            const stickyHeight = Math.max(0, Number(getTopStickyHeight?.() || 0));
            const topEdge = rect.top + stickyHeight;
            const bottomEdge = rect.bottom;
            let nextVelocity = 0;
            if (clientY > bottomEdge - AUTO_SCROLL_EDGE_PX && clientY <= bottomEdge + AUTO_SCROLL_EDGE_PX) {
                const ratio = Math.max(0.2, Math.min(1.2, (clientY - (bottomEdge - AUTO_SCROLL_EDGE_PX)) / AUTO_SCROLL_EDGE_PX));
                nextVelocity = Math.min(AUTO_SCROLL_MAX_STEP, Math.max(4, Math.round(ratio * 12)));
            } else if (clientY < topEdge + AUTO_SCROLL_EDGE_PX && clientY >= rect.top - AUTO_SCROLL_EDGE_PX) {
                const ratio = Math.max(0.2, Math.min(1.2, ((topEdge + AUTO_SCROLL_EDGE_PX) - clientY) / AUTO_SCROLL_EDGE_PX));
                nextVelocity = -Math.min(AUTO_SCROLL_MAX_STEP, Math.max(4, Math.round(ratio * 12)));
            }
            if (nextVelocity === 0) {
                stopAutoScroll();
                return;
            }
            autoScrollVelocity = nextVelocity;
            if (autoScrollRaf === null) {
                autoScrollRaf = window.requestAnimationFrame(stepAutoScroll);
            }
            return;
        }
        if (container.scrollWidth <= container.clientWidth) {
            stopAutoScroll();
            return;
        }
        const rect = container.getBoundingClientRect();
        const stickyWidth = Math.max(0, Number(getLeftStickyWidth?.() || 0));
        const leftEdge = rect.left + stickyWidth;
        const rightEdge = rect.right;
        let nextVelocity = 0;
        if (clientX > rightEdge - AUTO_SCROLL_EDGE_PX && clientX <= rightEdge + AUTO_SCROLL_EDGE_PX) {
            const ratio = Math.max(0.2, Math.min(1.2, (clientX - (rightEdge - AUTO_SCROLL_EDGE_PX)) / AUTO_SCROLL_EDGE_PX));
            nextVelocity = Math.min(AUTO_SCROLL_MAX_STEP, Math.max(4, Math.round(ratio * 12)));
        } else if (clientX < leftEdge + AUTO_SCROLL_EDGE_PX && clientX >= rect.left - AUTO_SCROLL_EDGE_PX) {
            const ratio = Math.max(0.2, Math.min(1.2, ((leftEdge + AUTO_SCROLL_EDGE_PX) - clientX) / AUTO_SCROLL_EDGE_PX));
            nextVelocity = -Math.min(AUTO_SCROLL_MAX_STEP, Math.max(4, Math.round(ratio * 12)));
        }
        if (nextVelocity === 0) {
            stopAutoScroll();
            return;
        }
        autoScrollVelocity = nextVelocity;
        if (autoScrollRaf === null) {
            autoScrollRaf = window.requestAnimationFrame(stepAutoScroll);
        }
    }

    function clearDropIndicator() {
        if (!dropTarget) return;
        dropTarget.headerTh?.classList.remove(beforeCls, afterCls);
        if (dropTarget.extraEls) {
            for (const el of dropTarget.extraEls) {
                el.classList.remove(beforeCls, afterCls);
            }
        }
        dropTarget = null;
    }

    function setDropIndicator(colName, position) {
        if (dropTarget && dropTarget.colName === colName && dropTarget.position === position) {
            return;
        }
        clearDropIndicator();
        const headerTh = headerThByCol.get(colName) || null;
        const extraEls = extraElsByCol.get(colName) ? Array.from(extraElsByCol.get(colName)) : [];
        const cls = position === "after" ? afterCls : beforeCls;
        headerTh?.classList.add(cls);
        for (const el of extraEls) {
            el.classList.add(cls);
        }
        dropTarget = { colName, position, headerTh, extraEls };
    }

    function isTargetInsideCurrentDrop(relatedTarget) {
        if (!dropTarget || !relatedTarget) return false;
        if (dropTarget.headerTh?.contains?.(relatedTarget)) return true;
        if (dropTarget.extraEls) {
            for (const el of dropTarget.extraEls) {
                if (el.contains?.(relatedTarget)) return true;
            }
        }
        return false;
    }

    function suppressClickBriefly(ms = 200) {
        suppressClickUntil = Math.max(suppressClickUntil, Date.now() + ms);
    }

    function shouldSuppressClick() {
        return Date.now() < suppressClickUntil;
    }

    function reset() {
        stopAutoScroll();
        if (sourceTh) {
            sourceTh.classList.remove("is-col-dragging");
        }
        clearDropIndicator();
        sourceCol = null;
        sourceTh = null;
        headerThByCol.clear();
        extraElsByCol.clear();
    }

    function handleDropTargetDragOver(e, targetCol, rectEl) {
        if (!sourceCol) return;
        updateAutoScroll(e.clientX, e.clientY);
        if (targetCol === sourceCol) {
            clearDropIndicator();
            return;
        }
        const orderedNames = getOrderedColNames() || [];
        const fromIdx = orderedNames.indexOf(sourceCol);
        const targetIdx = orderedNames.indexOf(targetCol);
        const coord = isVertical ? e.clientY : e.clientX;
        const pos = resolveDropPosition(coord, rectEl.getBoundingClientRect(), fromIdx, targetIdx, axis);
        if (!pos) {
            clearDropIndicator();
            return;
        }
        e.preventDefault();
        if (e.dataTransfer) {
            e.dataTransfer.dropEffect = "move";
        }
        setDropIndicator(targetCol, pos);
    }

    function handleDropTargetDrop(e, targetCol, rectEl) {
        let draggedCol = sourceCol;
        if (!draggedCol && e.dataTransfer) {
            try {
                draggedCol = e.dataTransfer.getData(COL_DRAG_MIME) || null;
            } catch {
                draggedCol = null;
            }
        }
        if (!draggedCol) return;
        e.preventDefault();
        e.stopPropagation();
        stopAutoScroll();

        const orderedNames = getOrderedColNames() || [];
        const fromIdx = orderedNames.indexOf(draggedCol);
        const targetIdx = orderedNames.indexOf(targetCol);
        let pos = null;
        if (e.clientX === 0 && e.clientY === 0 && dropTarget?.colName === targetCol) {
            pos = dropTarget.position;
        } else {
            const coord = isVertical ? e.clientY : e.clientX;
            pos = resolveDropPosition(coord, rectEl.getBoundingClientRect(), fromIdx, targetIdx, axis);
        }

        if (sourceTh) {
            sourceTh.classList.remove("is-col-dragging");
        }
        clearDropIndicator();
        sourceCol = null;
        sourceTh = null;
        suppressClickBriefly(250);

        if (pos && draggedCol !== targetCol) {
            const nextOrder = computeReorderedColumnNames(orderedNames, draggedCol, targetCol, pos);
            if (nextOrder) {
                onReorder(nextOrder, { sourceCol: draggedCol, targetCol, position: pos });
            }
        }
    }

    function attachHeaderCell(th, colName, { canReorder = true } = {}) {
        th.dataset.colName = colName;
        headerThByCol.set(colName, th);
        if (!canReorder) {
            th.draggable = false;
            return;
        }
        th.draggable = true;
        th.classList.add("draggable-col");

        th.addEventListener("dragstart", (e) => {
            if (isResizeActive() || e.target?.closest?.(".col-resizer")) {
                e.preventDefault();
                return;
            }
            clearDropIndicator();
            sourceCol = colName;
            sourceTh = th;
            suppressClickBriefly(400);
            onDragStart?.(colName);
            if (e.dataTransfer) {
                e.dataTransfer.effectAllowed = "move";
                try {
                    e.dataTransfer.setData(COL_DRAG_MIME, colName);
                    e.dataTransfer.setData("text/plain", colName);
                } catch {
                    // Ignore restricted dataTransfer writes
                }
            }
            window.requestAnimationFrame(() => {
                if (sourceTh === th) {
                    th.classList.add("is-col-dragging");
                }
            });
        });

        th.addEventListener("dragover", (e) => handleDropTargetDragOver(e, colName, th));
        th.addEventListener("dragleave", (e) => {
            if (dropTarget?.colName === colName && !isTargetInsideCurrentDrop(e.relatedTarget)) {
                clearDropIndicator();
            }
        });
        th.addEventListener("drop", (e) => handleDropTargetDrop(e, colName, th));
        th.addEventListener("dragend", () => {
            suppressClickBriefly(200);
            stopAutoScroll();
            if (sourceTh) {
                sourceTh.classList.remove("is-col-dragging");
            }
            th.classList.remove("is-col-dragging");
            clearDropIndicator();
            sourceCol = null;
            sourceTh = null;
        });
    }

    function attachDropCell(el, colName, { canReorder = true } = {}) {
        el.dataset.colName = colName;
        addExtraEl(colName, el);
        if (!canReorder) return;

        el.addEventListener("dragover", (e) => {
            handleDropTargetDragOver(e, colName, headerThByCol.get(colName) || el);
        });
        el.addEventListener("dragleave", (e) => {
            if (dropTarget?.colName === colName && !isTargetInsideCurrentDrop(e.relatedTarget)) {
                clearDropIndicator();
            }
        });
        el.addEventListener("drop", (e) => {
            handleDropTargetDrop(e, colName, headerThByCol.get(colName) || el);
        });
    }

    function attachFilterCell(thF, colName, { canReorder = true } = {}) {
        attachDropCell(thF, colName, { canReorder });
    }

    function attachRowDropTarget(rowEl, colName, { canReorder = true } = {}) {
        attachDropCell(rowEl, colName, { canReorder });
    }

    const onWindowBlur = () => {
        if (!sourceCol) return;
        stopAutoScroll();
        if (sourceTh) {
            sourceTh.classList.remove("is-col-dragging");
        }
        clearDropIndicator();
        sourceCol = null;
        sourceTh = null;
    };
    window.addEventListener("blur", onWindowBlur);

    return {
        reset,
        attachHeaderCell,
        attachDropCell,
        attachFilterCell,
        attachRowDropTarget,
        shouldSuppressClick,
        suppressClickBriefly
    };
}
