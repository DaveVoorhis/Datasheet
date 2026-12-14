package org.reldb.datasheet.cell.sdk;

/**
 * Capability interface for a {@link CellPlugin} that provides a programmatic virtual datasource
 * (either update-able or read-only) hosted by a Cell.
 *
 * <p>Because {@code DatasourcePlugin} extends {@link CellPlugin}, implementations are discovered
 * via the same {@code ServiceLoader<CellPlugin>} mechanism, versioned in Git, and executed either
 * in-process ({@code jvm-inprocess}) or inside isolated worker containers ({@code jvm-container},
 * {@code python}, {@code js}) with the exact same {@link CellContext} membrane.</p>
 */
public interface DatasourcePlugin extends CellPlugin {

    /**
     * Whether this programmatic datasource is read-only by default.
     * Callers may also mount an update-able plugin as read-only via datasource configuration.
     */
    default boolean isReadOnly() {
        return false;
    }

    /**
     * Whether this programmatic datasource supports {@link DatasourceRequest.Operation#QUERY}
     * execution.
     */
    default boolean supportsQuery() {
        return false;
    }

    /**
     * Handles a datasource operation ({@code LIST_TABLES}, {@code INSPECT_TABLE}, {@code LIST_ROWS},
     * {@code GET_ROW}, {@code INSERT_ROW}, {@code UPDATE_ROW}, {@code DELETE_ROW}, {@code QUERY}).
     *
     * @param request datasource operation and parameters
     * @return structured datasource response
     */
    DatasourceResponse handleDatasource(DatasourceRequest request);

    @Override
    default ActionResponse handleTrigger(TriggerEvent event) {
        return ActionResponse.approve();
    }
}
