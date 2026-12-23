package org.reldb.datasheet.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Newline-delimited JSON-RPC 2.0 stdio transport for local MCP clients
 * (Claude Desktop, Cursor, IDE MCP runners, etc.).
 */
@Slf4j
@RequiredArgsConstructor
public class McpStdioTransport {

    private static final int MAX_LINE_CHARS = 16 * 1024 * 1024;

    private final McpServerService mcpService;
    private final InputStream in;
    private final PrintStream out;
    private final AtomicReference<String> selectedDatasheetId = new AtomicReference<>();

    public void run() throws IOException {
        log.info("Datasheet MCP stdio transport ready");
        McpServerContext.SessionState sessionState = new McpServerContext.SessionState(selectedDatasheetId, false);
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        while (true) {
            BoundedLine next = readLineBounded(reader);
            if (next == null) {
                break;
            }
            if (next.overflow()) {
                writeLine("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,\"message\":\"MCP message exceeds maximum line length\"}}");
                continue;
            }
            String trimmed = next.line().trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            McpServerService.DispatchResult result = mcpService.handleJsonRpc(trimmed, sessionState);
            if (!result.notificationOnly() && result.responseJson() != null) {
                if (!writeLine(result.responseJson())) {
                    log.warn("MCP stdio output stream reported write error; stopping transport");
                    break;
                }
            }
        }
        log.info("Datasheet MCP stdio transport closed (EOF)");
    }

    private boolean writeLine(String json) throws IOException {
        synchronized (out) {
            out.write((json + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return !out.checkError();
        }
    }

    private record BoundedLine(String line, boolean overflow) {
    }

    private static BoundedLine readLineBounded(BufferedReader reader) throws IOException {
        StringBuilder sb = new StringBuilder();
        boolean overflow = false;
        boolean readAny = false;
        int ch;
        while ((ch = reader.read()) != -1) {
            readAny = true;
            if (ch == '\n') {
                break;
            }
            if (ch == '\r') {
                reader.mark(1);
                int next = reader.read();
                if (next != '\n' && next != -1) {
                    reader.reset();
                }
                break;
            }
            if (!overflow) {
                if (sb.length() >= MAX_LINE_CHARS) {
                    overflow = true;
                    sb.setLength(0);
                } else {
                    sb.append((char) ch);
                }
            }
        }
        if (!readAny) {
            return null;
        }
        return new BoundedLine(sb.toString(), overflow);
    }
}
