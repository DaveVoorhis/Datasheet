package org.reldb.datasheet.cell.engine.execution;

import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.util.List;

/**
 * Strategy interface for invoking Cell Logic plugins—either in-process or inside an
 * isolated container worker over REST/HTTP.
 */
public interface LogicExecutor {

    ActionResponse execute(String pluginName, TriggerEvent event, CellContext context);

    List<String> listAvailablePlugins();
}
