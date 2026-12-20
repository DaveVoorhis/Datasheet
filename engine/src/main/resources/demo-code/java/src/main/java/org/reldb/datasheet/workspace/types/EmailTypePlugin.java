package org.reldb.datasheet.workspace.types;

import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.cell.sdk.DatasheetTypePlugin;
import org.reldb.datasheet.cell.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Sample programmatic {@link DatasheetTypePlugin} defining an {@code EMAIL} fundamental type
 * backed by {@link DatasheetType#STRING} with validation, normalization, and UI input metadata.
 */
public class EmailTypePlugin implements DatasheetTypePlugin {

    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private static final DatasheetTypeDefinition DEFINITION = new DatasheetTypeDefinition(
            "EMAIL",
            DatasheetType.STRING,
            "Validated, normalized email address (lowercase, trimmed)",
            "VARCHAR(320)",
            320,
            null,
            EMAIL_PATTERN.pattern(),
            "user@example.com",
            "email",
            "left");

    @Override
    public String getName() {
        return "EmailTypePlugin";
    }

    @Override
    public void onAttach(CellContext context) {
        // Stateless validator/formatter
    }

    @Override
    public DatasheetTypeDefinition getTypeDefinition() {
        return DEFINITION;
    }

    @Override
    public DatasheetTypeResponse validate(DatasheetTypeRequest request) {
        Object raw = request == null ? null : request.getValue();
        if (raw == null) {
            return DatasheetTypeResponse.valid(null);
        }
        String normalized = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return DatasheetTypeResponse.valid(null);
        }
        if (normalized.length() > 320 || !EMAIL_PATTERN.matcher(normalized).matches()) {
            return DatasheetTypeResponse.invalid("Invalid EMAIL value: '" + raw + "'");
        }
        return DatasheetTypeResponse.valid(normalized);
    }

    @Override
    public DatasheetTypeResponse format(DatasheetTypeRequest request) {
        Object raw = request == null ? null : request.getValue();
        return DatasheetTypeResponse.formatted(raw == null ? "" : String.valueOf(raw).trim().toLowerCase(Locale.ROOT));
    }
}
