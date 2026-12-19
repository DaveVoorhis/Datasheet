package org.reldb.datasheet.cell.engine.mcp;

import java.util.function.Consumer;

/**
 * Contract for a cohesive domain group of MCP tools registered into {@link McpToolRegistry}.
 */
@FunctionalInterface
public interface McpToolModule {

    void register(Consumer<McpToolRegistry.ToolSpec> registrar);
}
