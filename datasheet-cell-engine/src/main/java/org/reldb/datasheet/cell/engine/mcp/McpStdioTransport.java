package org.reldb.datasheet.cell.engine.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Newline-delimited JSON-RPC 2.0 stdio transport for local MCP clients
 * (Claude Desktop, Cursor, IDE MCP runners, etc.).
 */
@Slf4j
@RequiredArgsConstructor
public class McpStdioTransport {

    private final McpServerService mcpService;
    private final InputStream in;
    private final PrintStream out;

    public void run() throws IOException {
        log.info("Datasheet MCP stdio transport ready");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                McpServerService.DispatchResult result = mcpService.handleJsonRpc(trimmed);
                if (!result.notificationOnly() && result.responseJson() != null) {
                    synchronized (out) {
                        out.println(result.responseJson());
                        out.flush();
                    }
                }
            }
        }
        log.info("Datasheet MCP stdio transport closed (EOF)");
    }
}
