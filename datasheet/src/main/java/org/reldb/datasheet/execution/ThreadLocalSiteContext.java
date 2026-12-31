package org.reldb.datasheet.execution;

import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.SdkVersion;
import org.reldb.datasheet.sdk.SemanticVersion;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.SiteResponse;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.Map;
import java.util.Optional;

/**
 * Thread-scoped delegating {@link SiteContext} attached once to shared singleton
 * {@link org.reldb.datasheet.sdk.SitePlugin} instances so concurrent requests
 * never overwrite each other's active transaction, principal, or default datasource.
 */
final class ThreadLocalSiteContext implements SiteContext {

    private final ThreadLocal<SiteContext> current = new ThreadLocal<>();

    SiteContext push(SiteContext ctx) {
        SiteContext prev = current.get();
        if (ctx == null) {
            current.remove();
        } else {
            current.set(ctx);
        }
        return prev;
    }

    void pop(SiteContext prev) {
        if (prev == null) {
            current.remove();
        } else {
            current.set(prev);
        }
    }

    private SiteContext delegate() {
        SiteContext ctx = current.get();
        if (ctx == null) {
            throw new IllegalStateException("No active SiteContext bound to current plugin invocation thread");
        }
        return ctx;
    }

    @Override
    public String getSiteId() {
        return delegate().getSiteId();
    }

    @Override
    public SemanticVersion getSdkVersion() {
        SiteContext ctx = current.get();
        return ctx != null ? ctx.getSdkVersion() : SdkVersion.current();
    }

    @Override
    public Optional<SemanticVersion> getEngineVersion() {
        SiteContext ctx = current.get();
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
    public SiteResponse callRemoteSite(String siteUri, String function, Object payload) {
        return delegate().callRemoteSite(siteUri, function, payload);
    }

    @Override
    public SiteResponse callEndpoint(String method, String siteUri, Map<String, String> queryParams, Object payload) {
        return delegate().callEndpoint(method, siteUri, queryParams, payload);
    }

    @Override
    public SiteResponse callEndpoint(String method, String siteUri, Object payload) {
        return delegate().callEndpoint(method, siteUri, payload);
    }

    @Override
    public SiteResponse getEndpoint(String siteUri, Map<String, String> queryParams) {
        return delegate().getEndpoint(siteUri, queryParams);
    }

    @Override
    public boolean isDryRun() {
        SiteContext ctx = current.get();
        return ctx != null && ctx.isDryRun();
    }

    @Override
    public void joinTransaction(String txId) {
        delegate().joinTransaction(txId);
    }

    @Override
    public Optional<String> getActiveTransactionId() {
        SiteContext ctx = current.get();
        return ctx != null ? ctx.getActiveTransactionId() : Optional.empty();
    }
}
