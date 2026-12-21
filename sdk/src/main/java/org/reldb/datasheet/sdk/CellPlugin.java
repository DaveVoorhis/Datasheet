package org.reldb.datasheet.sdk;

import java.util.List;
import java.util.Map;

/**
 * The entry point for application logic ("Cell Logic") hosted within a Datasheet Cell.
 *
 * <p>Implementations may be packaged in a JAR, versioned in a Cell's Git repository,
 * and executed either in-process or inside an isolated runtime container.</p>
 */
public interface CellPlugin {

    /**
     * Human-readable unique identifier for this plugin. Defaults to the simple class name.
     */
    default String getName() {
        return getClass().getSimpleName();
    }

    /**
     * Optional minimum Datasheet SDK version required by this plugin (checked via SemVer compatibility).
     * Returning {@code null} indicates no explicit version constraint.
     */
    default SemanticVersion getRequiredSdkVersion() {
        return null;
    }

    /**
     * Called when the Cell Engine (or containerized worker) initializes the plugin.
     *
     * @param context membrane API providing access to data sources, metadata,
     *                distributed transactions, and remote Cells
     */
    void onAttach(CellContext context);

    /**
     * Triggered when a grid or data operation occurs (e.g., cell update, row insert, delete).
     *
     * @param event details of the operation and the affected cell/row
     * @return approval, rejection with reason, or a modified value
     */
    ActionResponse handleTrigger(TriggerEvent event);

    /**
     * Optional hook for code-populated column lookups in Grid/UI/API.
     *
     * @param datasourceId active datasource identifier
     * @param tableName target table or resource name
     * @param columnName target column name
     * @param params optional query/row context parameters
     * @return selectable lookup options produced by code
     */
    @SuppressWarnings("unused")
    default List<LookupOption> provideLookupOptions(
            String datasourceId,
            String tableName,
            String columnName,
            Map<String, Object> params) {
        return List.of();
    }

    /**
     * Called before the plugin is unloaded or the worker shuts down.
     */
    default void onDetach() {
        // Optional lifecycle hook
    }
}
