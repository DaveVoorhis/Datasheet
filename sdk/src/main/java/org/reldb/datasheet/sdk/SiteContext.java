package org.reldb.datasheet.sdk;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;

/**
 * The "Membrane" API exposed to a {@link SitePlugin}.
 *
 * <p>This is a plugin's sole interface to the outside world—local or remote databases
 * accessed via JDBC/ODBC, external REST datasources, schema metadata, distributed
 * transactions, and peer Sites. Because the same contract is backed by REST/HTTP when
 * running in a container, plugin code remains location-transparent.</p>
 */
public interface SiteContext {

    /**
     * Unique identifier of the Site hosting this execution.
     */
    String getSiteId();

    /**
     * Semantic version of the Datasheet SDK loaded in this runtime.
     */
    default SemanticVersion getSdkVersion() {
        return SdkVersion.current();
    }

    /**
     * Semantic version of the host Datasheet Site Engine, if available.
     */
    default Optional<SemanticVersion> getEngineVersion() {
        return Optional.empty();
    }

    /**
     * Executes a parameterized SQL query against the active (triggering) datasource.
     */
    QueryResult executeQuery(String sql, Object... params);

    /**
     * Executes a parameterized SQL query against a named datasource registered on the Site.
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
     * Inserts a row into a table in the active datasource through the Site's hook-guarded write pipeline.
     */
    default ActionResponse insertRow(String tableName, Map<String, Object> values) {
        throw new UnsupportedOperationException("insertRow not supported by this SiteContext");
    }

    /**
     * Inserts a row into a table in a named datasource (SQL or external REST) through the hook-guarded write pipeline.
     */
    default ActionResponse insertRow(String datasourceId, String tableName, Map<String, Object> values) {
        throw new UnsupportedOperationException("insertRow not supported by this SiteContext");
    }

    /**
     * Updates a row by primary key in the active datasource through the Site's hook-guarded write pipeline.
     */
    default ActionResponse updateRow(String tableName, String rowKey, Map<String, Object> updates) {
        throw new UnsupportedOperationException("updateRow not supported by this SiteContext");
    }

    /**
     * Updates a row by primary key in a named datasource (SQL or external REST) through the hook-guarded write pipeline.
     */
    default ActionResponse updateRow(String datasourceId, String tableName, String rowKey, Map<String, Object> updates) {
        throw new UnsupportedOperationException("updateRow not supported by this SiteContext");
    }

    /**
     * Deletes a row by primary key in the active datasource through the Site's hook-guarded write pipeline.
     */
    default ActionResponse deleteRow(String tableName, String rowKey) {
        throw new UnsupportedOperationException("deleteRow not supported by this SiteContext");
    }

    /**
     * Deletes a row by primary key in a named datasource (SQL or external REST) through the hook-guarded write pipeline.
     */
    default ActionResponse deleteRow(String datasourceId, String tableName, String rowKey) {
        throw new UnsupportedOperationException("deleteRow not supported by this SiteContext");
    }

    /**
     * Invokes a function or endpoint on a peer Site addressed by a {@code ds://} URI.
     *
     * @param siteUri  target {@code ds://} URI, e.g. {@code ds://central-site/datasheets/default/TaxCalculator}
     * @param function function or action name to invoke
     * @param payload  JSON-serializable request payload
     */
    SiteResponse callRemoteSite(String siteUri, String function, Object payload);

    /**
     * Invokes a RESTful endpoint on a local or peer Site (or linked external REST connector)
     * addressed by a {@code ds://} URI with explicit HTTP verb semantics.
     *
     * @param method      HTTP verb ({@code GET}, {@code POST}, {@code PUT}, {@code PATCH}, {@code DELETE})
     * @param siteUri     target {@code ds://} URI, e.g. {@code ds://pricing-site/datasheets/default/endpoints/quotes/SKU-1001}
     *                    or {@code ds://local-site/datasheets/default/rest:partner/items}
     * @param queryParams optional query parameters
     * @param payload     optional JSON-serializable request body
     */
    default SiteResponse callEndpoint(String method, String siteUri, Map<String, String> queryParams, Object payload) {
        throw new UnsupportedOperationException("callEndpoint not supported by this SiteContext");
    }

    default SiteResponse callEndpoint(
            String method,
            String siteUri,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload) {
        return callEndpoint(method, siteUri, queryParams, payload);
    }

    default SiteResponse callEndpoint(String method, String siteUri, Object payload) {
        return callEndpoint(method, siteUri, Collections.emptyMap(), payload);
    }

    default SiteResponse getEndpoint(String siteUri, Map<String, String> queryParams) {
        return callEndpoint("GET", siteUri, queryParams, null);
    }

    /**
     * Returns true when executing inside a dry-run validation/hook preview where
     * side-effect mutations are prohibited.
     */
    default boolean isDryRun() {
        return false;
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
