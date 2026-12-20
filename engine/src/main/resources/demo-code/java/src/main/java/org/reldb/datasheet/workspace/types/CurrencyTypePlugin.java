package org.reldb.datasheet.workspace.types;

import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.cell.sdk.DatasheetTypePlugin;
import org.reldb.datasheet.cell.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Sample programmatic {@link DatasheetTypePlugin} defining a {@code CURRENCY} fundamental type
 * backed by {@link DatasheetType#DECIMAL} with non-negative numeric validation, rounding,
 * and configurable currency symbol formatting.
 */
public class CurrencyTypePlugin implements DatasheetTypePlugin {

    private static final DatasheetTypeDefinition DEFINITION = new DatasheetTypeDefinition(
            "CURRENCY",
            DatasheetType.DECIMAL,
            "Monetary amount rounded to configured decimal places (default 2) with currency formatting",
            "DECIMAL(19,4)",
            null,
            "0.00",
            "^-?\\d+(\\.\\d{1,4})?$",
            "0.00",
            "decimal",
            "right");

    @Override
    public String getName() {
        return "CurrencyTypePlugin";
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
        String str = String.valueOf(raw).trim();
        if (str.isEmpty()) {
            return DatasheetTypeResponse.valid(null);
        }
        String symbol = request.configString("symbol", "$");
        if (!symbol.isEmpty() && str.startsWith(symbol)) {
            str = str.substring(symbol.length()).trim();
        }
        str = str.replace(",", "");
        int scale = Math.clamp(request.configInt("scale", 2), 0, 6);
        boolean allowNegative = Boolean.parseBoolean(request.configString("allowNegative", "false"));
        try {
            BigDecimal bd = new BigDecimal(str).setScale(scale, RoundingMode.HALF_UP);
            if (!allowNegative && bd.compareTo(BigDecimal.ZERO) < 0) {
                return DatasheetTypeResponse.invalid("CURRENCY value cannot be negative: " + bd);
            }
            return DatasheetTypeResponse.valid(bd);
        } catch (NumberFormatException | ArithmeticException e) {
            return DatasheetTypeResponse.invalid("Invalid CURRENCY value: '" + raw + "'");
        }
    }

    @Override
    public DatasheetTypeResponse format(DatasheetTypeRequest request) {
        Object raw = request == null ? null : request.getValue();
        if (raw == null || String.valueOf(raw).isBlank()) {
            return DatasheetTypeResponse.formatted("");
        }
        String symbol = request.configString("symbol", "$");
        int scale = Math.clamp(request.configInt("scale", 2), 0, 6);
        try {
            BigDecimal bd = new BigDecimal(String.valueOf(raw).trim()).setScale(scale, RoundingMode.HALF_UP);
            return DatasheetTypeResponse.formatted(symbol + bd.toPlainString());
        } catch (NumberFormatException | ArithmeticException e) {
            return DatasheetTypeResponse.formatted(String.valueOf(raw));
        }
    }
}
