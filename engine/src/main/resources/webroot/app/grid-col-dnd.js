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
export function resolveDropPosition(clientX, rect, fromIdx, targetIdx) {
    if (fromIdx < 0 || targetIdx < 0 || fromIdx === targetIdx || !rect) {
        return null;
    }
    if (targetIdx === fromIdx - 1) {
        return "before";
    }
    if (targetIdx === fromIdx + 1) {
        return "after";
    }
    const mid = rect.left + rect.width / 2;
    if (Math.abs(clientX - mid) <= 1) {
        return fromIdx < targetIdx ? "after" : "before";
    }
    return clientX < mid ? "before" : "after";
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
    getScrollContainer = null,
    getLeftStickyWidth = () => 0,
    isResizeActive = () => false,
    onDragStart = null
}) {
    let sourceCol = null;
    let sourceTh = null;
    let dropTarget = null; // { colName, position, headerTh, filterTh }
    let suppressClickUntil = 0;
    let autoScrollRaf = null;
    let autoScrollVelocity = 0;
    const headerThByCol = new Map();
    const filterThByCol = new Map();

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
        const prev = container.scrollLeft;
        container.scrollLeft += autoScrollVelocity;
        if (container.scrollLeft !== prev) {
            autoScrollRaf = window.requestAnimationFrame(stepAutoScroll);
        } else {
            autoScrollVelocity = 0;
        }
    }

    function updateAutoScroll(clientX) {
        const container = typeof getScrollContainer === "function" ? getScrollContainer() : null;
        if (!container || container.scrollWidth <= container.clientWidth) {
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
        dropTarget.headerTh?.classList.remove("col-drop-before", "col-drop-after");
        dropTarget.filterTh?.classList.remove("col-drop-before", "col-drop-after");
        dropTarget = null;
    }

    function setDropIndicator(colName, position) {
        if (dropTarget && dropTarget.colName === colName && dropTarget.position === position) {
            return;
        }
        clearDropIndicator();
        const headerTh = headerThByCol.get(colName) || null;
        const filterTh = filterThByCol.get(colName) || null;
        const cls = position === "after" ? "col-drop-after" : "col-drop-before";
        headerTh?.classList.add(cls);
        filterTh?.classList.add(cls);
        dropTarget = { colName, position, headerTh, filterTh };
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
        filterThByCol.clear();
    }

    function handleDropTargetDragOver(e, targetCol, rectEl) {
        if (!sourceCol) return;
        updateAutoScroll(e.clientX);
        if (targetCol === sourceCol) {
            clearDropIndicator();
            return;
        }
        const orderedNames = getOrderedColNames() || [];
        const fromIdx = orderedNames.indexOf(sourceCol);
        const targetIdx = orderedNames.indexOf(targetCol);
        const pos = resolveDropPosition(e.clientX, rectEl.getBoundingClientRect(), fromIdx, targetIdx);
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
            pos = resolveDropPosition(e.clientX, rectEl.getBoundingClientRect(), fromIdx, targetIdx);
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
            if (
                dropTarget?.colName === colName &&
                !th.contains(e.relatedTarget) &&
                !dropTarget.filterTh?.contains?.(e.relatedTarget)
            ) {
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

    function attachFilterCell(thF, colName, { canReorder = true } = {}) {
        thF.dataset.colName = colName;
        filterThByCol.set(colName, thF);
        if (!canReorder) return;

        thF.addEventListener("dragover", (e) => {
            handleDropTargetDragOver(e, colName, headerThByCol.get(colName) || thF);
        });
        thF.addEventListener("dragleave", (e) => {
            if (
                dropTarget?.colName === colName &&
                !thF.contains(e.relatedTarget) &&
                !dropTarget.headerTh?.contains?.(e.relatedTarget)
            ) {
                clearDropIndicator();
            }
        });
        thF.addEventListener("drop", (e) => {
            handleDropTargetDrop(e, colName, headerThByCol.get(colName) || thF);
        });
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
        attachFilterCell,
        shouldSuppressClick,
        suppressClickBriefly
    };
}
