package org.reldb.datasheet.cell.engine.execution;

import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.SdkVersion;
import org.reldb.datasheet.cell.sdk.SemanticVersion;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.Map;
import java.util.Optional;

/**
 * Thread-scoped delegating {@link CellContext} attached once to shared singleton
 * {@link org.reldb.datasheet.cell.sdk.CellPlugin} instances so concurrent requests
 * never overwrite each other's active transaction, principal, or default datasource.
 */
final class ThreadLocalCellContext implements CellContext {

    private final ThreadLocal<CellContext> current = new ThreadLocal<>();

    CellContext push(CellContext ctx) {
        CellContext prev = current.get();
        if (ctx == null) {
            current.remove();
        } else {
            current.set(ctx);
        }
        return prev;
    }

    void pop(CellContext prev) {
        if (prev == null) {
            current.remove();
        } else {
            current.set(prev);
        }
    }

    private CellContext delegate() {
        CellContext ctx = current.get();
        if (ctx == null) {
            throw new IllegalStateException("No active CellContext bound to current plugin invocation thread");
        }
        return ctx;
    }

    @Override
    public String getCellId() {
        return delegate().getCellId();
    }

    @Override
    public SemanticVersion getSdkVersion() {
        CellContext ctx = current.get();
        return ctx != null ? ctx.getSdkVersion() : SdkVersion.current();
    }

    @Override
    public Optional<SemanticVersion> getEngineVersion() {
        CellContext ctx = current.get();
        return ctx != null ? ctx.getEngineVersion() : Optional.empty();
    }

    @Override
    public QueryResult executeQuery(String sql, Object... params) {
        return delegate().executeQuery(sql, params);
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
        return delegate().executeQuery(datasourceId, sql, params);
    }

    @Override
    public TableMetadata getTableMetadata(String tableName) {
        return delegate().getTableMetadata(tableName);
    }

    @Override
    public TableMetadata getTableMetadata(String datasourceId, String tableName) {
        return delegate().getTableMetadata(datasourceId, tableName);
    }

    @Override
    public ActionResponse insertRow(String tableName, Map<String, Object> values) {
        return delegate().insertRow(tableName, values);
    }

    @Override
    public ActionResponse insertRow(String datasourceId, String tableName, Map<String, Object> values) {
        return delegate().insertRow(datasourceId, tableName, values);
    }

    @Override
    public ActionResponse updateRow(String tableName, String rowKey, Map<String, Object> updates) {
        return delegate().updateRow(tableName, rowKey, updates);
    }

    @Override
    public ActionResponse updateRow(String datasourceId, String tableName, String rowKey, Map<String, Object> updates) {
        return delegate().updateRow(datasourceId, tableName, rowKey, updates);
    }

    @Override
    public ActionResponse deleteRow(String tableName, String rowKey) {
        return delegate().deleteRow(tableName, rowKey);
    }

    @Override
    public ActionResponse deleteRow(String datasourceId, String tableName, String rowKey) {
        return delegate().deleteRow(datasourceId, tableName, rowKey);
    }

    @Override
    public CellResponse callRemoteCell(String cellUri, String function, Object payload) {
        return delegate().callRemoteCell(cellUri, function, payload);
    }

    @Override
    public CellResponse callEndpoint(String method, String cellUri, Map<String, String> queryParams, Object payload) {
        return delegate().callEndpoint(method, cellUri, queryParams, payload);
    }

    @Override
    public CellResponse callEndpoint(String method, String cellUri, Object payload) {
        return delegate().callEndpoint(method, cellUri, payload);
    }

    @Override
    public CellResponse getEndpoint(String cellUri, Map<String, String> queryParams) {
        return delegate().getEndpoint(cellUri, queryParams);
    }

    @Override
    public void joinTransaction(String txId) {
        delegate().joinTransaction(txId);
    }

    @Override
    public Optional<String> getActiveTransactionId() {
        CellContext ctx = current.get();
        return ctx != null ? ctx.getActiveTransactionId() : Optional.empty();
    }
}
