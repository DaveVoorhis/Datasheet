package org.reldb.datasheet.execution;

import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.sdk.DatasourceRequest;
import org.reldb.datasheet.sdk.DatasourceResponse;
import org.reldb.datasheet.sdk.EndpointRequest;
import org.reldb.datasheet.sdk.EndpointResponse;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.sdk.LookupOption;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;
import org.reldb.datasheet.sdk.TriggerEvent;

import java.util.List;
import java.util.Map;

/**
 * Strategy interface for invoking Datasheet Logic plugins—either in-process or inside an
 * isolated container/polyglot worker pool over REST/HTTP.
 */
public interface LogicExecutor {

    ActionResponse execute(String pluginName, TriggerEvent event, SiteContext context);

    EndpointResponse executeEndpoint(String pluginName, EndpointRequest request, SiteContext context);

    List<String> listAvailablePlugins();

    default ActionResponse executeHook(PluginHook hook, TriggerEvent event, SiteContext context) {
        return execute(hook.pluginName(), event, context);
    }

    default EndpointResponse executeEndpoint(
            EndpointDefinition definition,
            EndpointRequest request,
            SiteContext context) {
        return executeEndpoint(definition.pluginName(), request, context);
    }

    default DatasourceResponse executeDatasource(
            String pluginName,
            DatasourceRequest request,
            SiteContext context) {
        return DatasourceResponse.error(501, "Programmatic datasources not supported by this LogicExecutor");
    }

    default DatasourceResponse executeDatasource(
            ProgrammaticDatasourceConfig config,
            DatasourceRequest request,
            SiteContext context) {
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
            SiteContext context) {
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
            SiteContext context) {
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
            SiteContext context) {
        return FormEventResponse.error(501, "Form code-behind not supported by this LogicExecutor");
    }

    /** Lists discovered form code-behind plugins as maps with {@code pluginName}, {@code runtime}, {@code description}, etc. */
    default List<Map<String, Object>> listDiscoveredFormPlugins() {
        return List.of();
    }

    default ReportEventResponse executeReportEvent(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            ReportEventRequest request,
            SiteContext context) {
        return ReportEventResponse.error(501, "Report code-behind not supported by this LogicExecutor");
    }

    /** Lists discovered report code-behind plugins as maps with {@code pluginName}, {@code runtime}, {@code description}, etc. */
    default List<Map<String, Object>> listDiscoveredReportPlugins() {
        return List.of();
    }
}

