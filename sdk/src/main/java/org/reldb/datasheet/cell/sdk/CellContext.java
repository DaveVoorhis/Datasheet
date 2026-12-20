package org.reldb.datasheet.cell.sdk;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;

/**
 * The "Membrane" API exposed to a {@link CellPlugin}.
 *
 * <p>This is a plugin's sole interface to the outside world—local or remote databases
 * accessed via JDBC/ODBC, external REST datasources, schema metadata, distributed
 * transactions, and peer Cells. Because the same contract is backed by REST/HTTP when
 * running in a container, plugin code remains location-transparent.</p>
 */
public interface CellContext {

    /**
     * Unique identifier of the Cell hosting this execution.
     */
    String getCellId();

    /**
     * Semantic version of the Datasheet Cell SDK loaded in this runtime.
     */
    default SemanticVersion getSdkVersion() {
        return SdkVersion.current();
    }

    /**
     * Semantic version of the host Datasheet Cell Engine, if available.
     */
    default Optional<SemanticVersion> getEngineVersion() {
        return Optional.empty();
    }

    /**
     * Executes a parameterized SQL query against the active (triggering) datasource.
     */
    QueryResult executeQuery(String sql, Object... params);

    /**
     * Executes a parameterized SQL query against a named datasource registered on the Cell.
     */
    QueryResult executeQuery(String datasourceId, String sql, Object... params);

    /**
     * Retrieves unified Datasheet metadata for a table in the active datasource.
     */
    TableMetadata getTableMetadata(String tableName);

    /**
     * Retrieves unified Datasheet metadata for a table in a specific datasource.
     */
    TableMetadata getTableMetadata(String datasourceId, String tableName);

    /**
     * Inserts a row into a table in the active datasource through the Cell's hook-guarded write pipeline.
     */
    default ActionResponse insertRow(String tableName, Map<String, Object> values) {
        throw new UnsupportedOperationException("insertRow not supported by this CellContext");
    }

    /**
     * Inserts a row into a table in a named datasource (SQL or external REST) through the hook-guarded write pipeline.
     */
    default ActionResponse insertRow(String datasourceId, String tableName, Map<String, Object> values) {
        throw new UnsupportedOperationException("insertRow not supported by this CellContext");
    }

    /**
     * Updates a row by primary key in the active datasource through the Cell's hook-guarded write pipeline.
     */
    default ActionResponse updateRow(String tableName, String rowKey, Map<String, Object> updates) {
        throw new UnsupportedOperationException("updateRow not supported by this CellContext");
    }

    /**
     * Updates a row by primary key in a named datasource (SQL or external REST) through the hook-guarded write pipeline.
     */
    default ActionResponse updateRow(String datasourceId, String tableName, String rowKey, Map<String, Object> updates) {
        throw new UnsupportedOperationException("updateRow not supported by this CellContext");
    }

    /**
     * Deletes a row by primary key in the active datasource through the Cell's hook-guarded write pipeline.
     */
    default ActionResponse deleteRow(String tableName, String rowKey) {
        throw new UnsupportedOperationException("deleteRow not supported by this CellContext");
    }

    /**
     * Deletes a row by primary key in a named datasource (SQL or external REST) through the hook-guarded write pipeline.
     */
    default ActionResponse deleteRow(String datasourceId, String tableName, String rowKey) {
        throw new UnsupportedOperationException("deleteRow not supported by this CellContext");
    }

    /**
     * Invokes a function or endpoint on a peer Cell addressed by a {@code ds://} URI.
     *
     * @param cellUri  target Cell URI, e.g. {@code ds://central-cell/TaxCalculator}
     * @param function function or action name to invoke
     * @param payload  JSON-serializable request payload
     */
    CellResponse callRemoteCell(String cellUri, String function, Object payload);

    /**
     * Invokes a RESTful endpoint on a local or peer Cell (or linked external REST connector)
     * addressed by a {@code ds://} URI with explicit HTTP verb semantics.
     *
     * @param method      HTTP verb ({@code GET}, {@code POST}, {@code PUT}, {@code PATCH}, {@code DELETE})
     * @param cellUri     target {@code ds://} URI, e.g. {@code ds://pricing-cell/endpoints/quotes/SKU-1001}
     *                    or {@code ds://local-cell/rest:partner/items}
     * @param queryParams optional query parameters
     * @param payload     optional JSON-serializable request body
     */
    default CellResponse callEndpoint(String method, String cellUri, Map<String, String> queryParams, Object payload) {
        throw new UnsupportedOperationException("callEndpoint not supported by this CellContext");
    }

    default CellResponse callEndpoint(
            String method,
            String cellUri,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload) {
        return callEndpoint(method, cellUri, queryParams, payload);
    }

    default CellResponse callEndpoint(String method, String cellUri, Object payload) {
        return callEndpoint(method, cellUri, Collections.emptyMap(), payload);
    }

    default CellResponse getEndpoint(String cellUri, Map<String, String> queryParams) {
        return callEndpoint("GET", cellUri, queryParams, null);
    }

    /**
     * Enlists subsequent operations in a distributed Two-Phase Commit (2PC) transaction.
     */
    void joinTransaction(String txId);

    /**
     * Returns the currently active distributed transaction ID, if enlisted.
     */
    Optional<String> getActiveTransactionId();
}
