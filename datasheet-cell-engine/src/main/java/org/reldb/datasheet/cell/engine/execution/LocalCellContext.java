package org.reldb.datasheet.cell.engine.execution;

import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.sql.SQLException;
import java.util.Optional;

/**
 * In-process {@link CellContext} implementation backed directly by the host Cell's services.
 */
public class LocalCellContext implements CellContext {

    private final String cellId;
    private final String defaultDatasourceId;
    private final JdbcDataService dataService;
    private final SchemaIntrospector introspector;
    private final PeerCellClient peerClient;
    private volatile String activeTransactionId;

    public LocalCellContext(
            String cellId,
            String defaultDatasourceId,
            JdbcDataService dataService,
            SchemaIntrospector introspector,
            PeerCellClient peerClient) {
        this.cellId = cellId;
        this.defaultDatasourceId = defaultDatasourceId;
        this.dataService = dataService;
        this.introspector = introspector;
        this.peerClient = peerClient;
    }

    @Override
    public String getCellId() {
        return cellId;
    }

    @Override
    public QueryResult executeQuery(String sql, Object... params) {
        return executeQuery(defaultDatasourceId, sql, params);
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
        try {
            return dataService.executeQuery(datasourceId, sql, params);
        } catch (SQLException e) {
            throw new RuntimeException("Query execution failed on datasource " + datasourceId, e);
        }
    }

    @Override
    public TableMetadata getTableMetadata(String tableName) {
        return getTableMetadata(defaultDatasourceId, tableName);
    }

    @Override
    public TableMetadata getTableMetadata(String datasourceId, String tableName) {
        try {
            return introspector.inspectTable(datasourceId, tableName);
        } catch (SQLException e) {
            throw new RuntimeException("Schema lookup failed for " + datasourceId + "." + tableName, e);
        }
    }

    @Override
    public CellResponse callRemoteCell(String cellUri, String function, Object payload) {
        return peerClient.invokeFunction(cellUri, function, payload);
    }

    @Override
    public void joinTransaction(String txId) {
        this.activeTransactionId = txId;
    }

    @Override
    public Optional<String> getActiveTransactionId() {
        return Optional.ofNullable(activeTransactionId);
    }
}
