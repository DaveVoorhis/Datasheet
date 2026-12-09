package org.reldb.datasheet.cell.engine.execution;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellPlugin;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.RestEndpointPlugin;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs {@link CellPlugin} and {@link RestEndpointPlugin} implementations in-process via
 * Java's {@link ServiceLoader} (plus programmatic registration). Ideal for local development
 * and fast integration tests.
 */
@Slf4j
public class InProcessLogicExecutor implements LogicExecutor {

    private final Map<String, CellPlugin> plugins = new ConcurrentHashMap<>();

    public InProcessLogicExecutor() {
        reloadFromServiceLoader();
    }

    public final void reloadFromServiceLoader() {
        for (CellPlugin plugin : ServiceLoader.load(CellPlugin.class)) {
            register(plugin);
        }
    }

    public void register(CellPlugin plugin) {
        plugins.put(plugin.getName(), plugin);
        log.info("Registered in-process CellPlugin: {} ({})", plugin.getName(), plugin.getClass().getName());
    }

    @Override
    public ActionResponse execute(String pluginName, TriggerEvent event, CellContext context) {
        CellPlugin plugin = plugins.get(pluginName);
        if (plugin == null) {
            return ActionResponse.reject("CellPlugin not found: " + pluginName);
        }
        plugin.onAttach(context);
        return plugin.handleTrigger(event);
    }

    @Override
    public EndpointResponse executeEndpoint(String pluginName, EndpointRequest request, CellContext context) {
        CellPlugin plugin = plugins.get(pluginName);
        if (plugin == null) {
            return EndpointResponse.error(404, "CellPlugin not found: " + pluginName);
        }
        if (!(plugin instanceof RestEndpointPlugin restPlugin)) {
            return EndpointResponse.error(400, "Plugin does not implement RestEndpointPlugin: " + pluginName);
        }
        restPlugin.onAttach(context);
        return restPlugin.handleRequest(request);
    }

    @Override
    public List<String> listAvailablePlugins() {
        return plugins.keySet().stream().sorted(String::compareToIgnoreCase).toList();
    }
}
