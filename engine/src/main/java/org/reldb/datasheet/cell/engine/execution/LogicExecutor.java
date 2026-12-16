package org.reldb.datasheet.cell.engine.execution;

import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.cell.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.cell.sdk.DatasourceRequest;
import org.reldb.datasheet.cell.sdk.DatasourceResponse;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.FormEventRequest;
import org.reldb.datasheet.cell.sdk.FormEventResponse;
import org.reldb.datasheet.cell.sdk.LookupOption;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.util.List;
import java.util.Map;

/**
 * Strategy interface for invoking Cell Logic plugins—either in-process or inside an
 * isolated container/polyglot worker pool over REST/HTTP.
 */
public interface LogicExecutor {

    ActionResponse execute(String pluginName, TriggerEvent event, CellContext context);

    EndpointResponse executeEndpoint(String pluginName, EndpointRequest request, CellContext context);

    List<String> listAvailablePlugins();

    default ActionResponse executeHook(PluginHook hook, TriggerEvent event, CellContext context) {
        return execute(hook.pluginName(), event, context);
    }

    default EndpointResponse executeEndpoint(
            EndpointDefinition definition,
            EndpointRequest request,
            CellContext context) {
        return executeEndpoint(definition.pluginName(), request, context);
    }

    default DatasourceResponse executeDatasource(
            String pluginName,
            DatasourceRequest request,
            CellContext context) {
        return DatasourceResponse.error(501, "Programmatic datasources not supported by this LogicExecutor");
    }

    default DatasourceResponse executeDatasource(
            ProgrammaticDatasourceConfig config,
            DatasourceRequest request,
            CellContext context) {
        return executeDatasource(config.pluginName(), request, context);
    }

    default List<LookupOption> executeLookup(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            String datasourceId,
            String tableName,
            String columnName,
            Map<String, Object> params,
            CellContext context) {
        return List.of();
    }

    default List<Map<String, Object>> listPluginDescriptors() {
        return listAvailablePlugins().stream()
                .map(name -> Map.<String, Object>of("pluginName", name, "runtime", "jvm-inprocess"))
                .toList();
    }

    default DatasheetTypeResponse executeType(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            DatasheetTypeRequest request,
            CellContext context) {
        return DatasheetTypeResponse.error(501, "Extensible datasheet types not supported by this LogicExecutor");
    }

    default List<DatasheetTypeDefinition> listDiscoveredTypeDefinitions() {
        return List.of();
    }

    default FormEventResponse executeFormEvent(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            FormEventRequest request,
            CellContext context) {
        return FormEventResponse.error(501, "Form code-behind not supported by this LogicExecutor");
    }

    /** Lists discovered form code-behind plugins as maps with {@code pluginName}, {@code runtime}, {@code description}, etc. */
    default List<Map<String, Object>> listDiscoveredFormPlugins() {
        return List.of();
    }
}

