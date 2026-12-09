package org.reldb.datasheet.cell.sdk;

import java.util.Optional;

/**
 * The "Membrane" API exposed to a {@link CellPlugin}.
 *
 * <p>This is a plugin's sole interface to the outside world—local or remote databases
 * accessed via JDBC/ODBC, schema metadata, distributed transactions, and peer Cells.
 * Because the same contract is backed by REST/HTTP when running in a container, plugin
 * code remains location-transparent.</p>
 */
public interface CellContext {

    /**
     * Unique identifier of the Cell hosting this execution.
     */
    String getCellId();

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
     * Invokes a function or endpoint on a peer Cell addressed by a {@code ds://} URI.
     *
     * @param cellUri  target Cell URI, e.g. {@code ds://central-cell/TaxCalculator}
     * @param function function or action name to invoke
     * @param payload  JSON-serializable request payload
     */
    CellResponse callRemoteCell(String cellUri, String function, Object payload);

    /**
     * Enlists subsequent operations in a distributed Two-Phase Commit (2PC) transaction.
     */
    void joinTransaction(String txId);

    /**
     * Returns the currently active distributed transaction ID, if enlisted.
     */
    Optional<String> getActiveTransactionId();
}
