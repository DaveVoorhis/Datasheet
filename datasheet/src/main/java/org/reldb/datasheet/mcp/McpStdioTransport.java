package org.reldb.datasheet.mcp;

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
public class McpStdioTransport {

    private static final int MAX_LINE_CHARS = 16 * 1024 * 1024;

    private final McpServerService mcpService;
    private final InputStream in;
    private final PrintStream out;
    private final PrintStream err;
    private final AtomicReference<String> selectedDatasheetId = new AtomicReference<>();
    private final AtomicReference<String> clientName = new AtomicReference<>();

    public McpStdioTransport(McpServerService mcpService, InputStream in, PrintStream out) {
        this(mcpService, in, out, System.err);
    }

    public McpStdioTransport(McpServerService mcpService, InputStream in, PrintStream out, PrintStream err) {
        this.mcpService = mcpService;
        this.in = in;
        this.out = out;
        this.err = err == null ? System.err : err;
    }

    public void run() throws IOException {
        McpServerContext.SessionState sessionState = new McpServerContext.SessionState(
                selectedDatasheetId, false, McpServerContext.TransportKind.STDIO, clientName);
        McpProfile activeProfile = mcpService.resolveStartupProfile(McpServerContext.TransportKind.STDIO, sessionState);
        synchronized (err) {
            err.println("Datasheet MCP stdio ready: active profile '" + activeProfile.wireName()
                    + "' (override with --mcp-profile readonly | analyst | operator | admin or DATASHEET_MCP_PROFILE)");
            err.flush();
        }
        log.info("Datasheet MCP stdio transport ready (profile={})", activeProfile.wireName());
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
