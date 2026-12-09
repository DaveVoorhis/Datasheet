package org.reldb.datasheet.cell.engine.execution;

import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellPlugin;
import org.reldb.datasheet.cell.sdk.TriggerEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs {@link CellPlugin} implementations in-process via Java's {@link ServiceLoader}
 * (plus programmatic registration). Ideal for local development and fast integration tests.
 */
public class InProcessLogicExecutor implements LogicExecutor {

    private static final Logger log = LoggerFactory.getLogger(InProcessLogicExecutor.class);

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
    public List<String> listAvailablePlugins() {
        return plugins.keySet().stream().sorted(String::compareToIgnoreCase).toList();
    }
}
