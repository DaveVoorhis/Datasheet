package org.reldb.datasheet.cell.engine.mcp;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Provides reusable MCP prompt workflows for designing, analyzing, and exposing Datasheets.
 */
public class McpPromptProvider {

    public List<Map<String, Object>> listPrompts() {
        return List.of(
                promptSpec(
                        "design-datasheet",
                        "Design and Create a Datasheet",
                        "Guide the AI through inspecting existing datasources, creating a normalized SQLite/SQL table with typed columns, and optionally exposing it via REST or ds://.",
                        List.of(
                                arg("purpose", "What domain/data the new datasheet should store", true),
                                arg("datasourceId", "Target datasource ID (or leave blank to create a new SQLite datasource)", false)
                        )),
                promptSpec(
                        "analyze-datasheet",
                        "Analyze Datasheet Contents",
                        "Inspect a datasheet's schema, attached hooks, and rows, then summarize insights or answer analytical questions.",
                        List.of(
                                arg("datasourceId", "Datasource ID (e.g. inventory, rest:partner, ds:feed)", true),
                                arg("tableName", "Table or virtual resource name", true),
                                arg("question", "Specific question or analysis goal", false)
                        )),
                promptSpec(
                        "expose-datasheet-api",
                        "Create Hosted REST Endpoints for a Datasheet",
                        "Inspect a datasheet table and create hook-guarded TABLE_RESOURCE and/or parameterized SQL endpoints under /endpoints/*.",
                        List.of(
                                arg("datasourceId", "Datasource ID", true),
                                arg("tableName", "Table name", true),
                                arg("basePath", "Base route path under /endpoints (e.g. /orders)", true)
                        ))
        );
    }

    public Map<String, Object> getPrompt(String name, JsonNode arguments) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Missing prompt name");
        }
        String dsId = argStr(arguments, "datasourceId");

        return switch (name) {
            case "design-datasheet" -> {
                String purpose = requireArg(arguments, "purpose");
                String targetHint = (dsId == null || dsId.isBlank())
                        ? "First call `list_datasheets` and `list_datasources` to inspect existing workspaces and datasources; create a blank workspace with `create_datasheet` or a local SQLite datasource with `create_sqlite_datasource`."
                        : "Use datasource `" + dsId + "` (inspect it first with `list_tables`, or create it via `create_sqlite_datasource` if missing).";
                String text = """
                        Create a new Datasheet for the following purpose: %s

                        Steps:
                        1. %s
                        2. Design a clean table schema using DatasheetType values (STRING, TEXT, INTEGER, DECIMAL, BOOLEAN, DATE, TIMESTAMP, UUID, JSON) and an auto-increment INTEGER or auto-generated UUID primary key column (e.g. `id`), OR combine existing datasources with `create_derived_datasource` (kind=`SQL_QUERY` or `CROSS_SOURCE_SQL`, materialized/editable if needed).
                        3. Call `create_table` (and `manage_table_schema` / `edit_datasource` to evolve schemas/settings) or `create_derived_datasource`.
                        4. Optionally seed starter rows via `insert_row` and expose CRUD routes via `manage_endpoint` (TABLE_RESOURCE) or share via `expose_resource`.
                        """.formatted(purpose, targetHint);
                yield promptResponse("Design and create a new datasheet for: " + purpose, text);
            }
            case "analyze-datasheet" -> {
                String ds = requireArg(arguments, "datasourceId");
                String tbl = requireArg(arguments, "tableName");
                String question = argStr(arguments, "question");
                String qPart = (question == null || question.isBlank())
                        ? "Provide a concise overview of the schema, row count, key distributions, and notable anomalies."
                        : "Answer the following question: " + question;
                String text = """
                        Analyze datasheet `%s` / `%s`.

                        Steps:
                        1. Call `get_table_schema` for datasourceId=`%s`, tableName=`%s` to inspect columns, types, and attached plugins.
                        2. Use `list_rows` (with sorting/filtering) and/or `query_sql` (if SQL/queryable) to gather the relevant data.
                        3. %s
                        """.formatted(ds, tbl, ds, tbl, qPart);
                yield promptResponse("Analyze datasheet " + ds + " / " + tbl, text);
            }
            case "expose-datasheet-api" -> {
                String ds = requireArg(arguments, "datasourceId");
                String tbl = requireArg(arguments, "tableName");
                String rawBasePath = requireArg(arguments, "basePath");
                String basePath = rawBasePath.startsWith("/") ? rawBasePath : "/" + rawBasePath;
                if (basePath.length() > 1 && basePath.endsWith("/")) {
                    basePath = basePath.substring(0, basePath.length() - 1);
                }
                String text = """
                        Create hosted REST endpoints under `/endpoints%s` for `%s` / `%s`.

                        Steps:
                        1. Call `get_table_schema` for datasourceId=`%s`, tableName=`%s` to inspect primary keys and columns.
                        2. Register hook-guarded `TABLE_RESOURCE` endpoints using `manage_endpoint` (action=`register`) for GET collection (`%s`), GET item (`%s/:id`), POST (`%s`), PUT/PATCH (`%s/:id`), and DELETE (`%s/:id`).
                        3. Verify the generated OpenAPI 3.1.0 spec with `list_endpoints` (`includeOpenApi=true`) and test an endpoint with `invoke_endpoint`.
                        """.formatted(basePath, ds, tbl, ds, tbl, basePath, basePath, basePath, basePath, basePath);
                yield promptResponse("Expose REST API for " + ds + " / " + tbl, text);
            }
            default -> throw new IllegalArgumentException("Unknown prompt: " + name);
        };
    }

    private static Map<String, Object> promptResponse(String description, String userText) {
        return Map.of(
                "description", description,
                "messages", List.of(
                        Map.of(
                                "role", "user",
                                "content", Map.of("type", "text", "text", userText)
                        )
                ));
    }

    private static Map<String, Object> promptSpec(
            String name,
            String title,
            String description,
            List<Map<String, Object>> arguments) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("title", title);
        m.put("description", description);
        m.put("arguments", arguments);
        return m;
    }

    private static Map<String, Object> arg(String name, String description, boolean required) {
        return Map.of("name", name, "description", description, "required", required);
    }

    private static String argStr(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) {
            return null;
        }
        String s = args.get(field).asText();
        return s.isBlank() ? null : s.trim();
    }

    private static String requireArg(JsonNode args, String field) {
        String s = argStr(args, field);
        if (s == null) {
            throw new IllegalArgumentException("Missing required prompt argument: '" + field + "'");
        }
        return s;
    }
}
