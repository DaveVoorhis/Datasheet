package org.reldb.datasheet.cell.engine.code;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Build status snapshot for one language subproject ({@code java}, {@code python}, or {@code js}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CodeProjectStatus(
        String language,
        String projectDir,
        String buildTool,
        String status,
        long revision,
        String lastBuiltAt,
        List<String> plugins,
        List<CodeDiagnostic> diagnostics,
        String builtArtifactPath) {

    public CodeProjectStatus {
        plugins = plugins == null ? List.of() : List.copyOf(plugins);
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }
}
