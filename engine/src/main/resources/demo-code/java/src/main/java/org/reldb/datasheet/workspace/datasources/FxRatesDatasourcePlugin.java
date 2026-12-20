package org.reldb.datasheet.workspace.datasources;

import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.DatasourcePlugin;
import org.reldb.datasheet.cell.sdk.DatasourceRequest;
import org.reldb.datasheet.cell.sdk.DatasourceResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Sample read-only {@link DatasourcePlugin} projecting computed foreign exchange rates
 * as a virtual {@code ExchangeRates} grid.
 */
public class FxRatesDatasourcePlugin implements DatasourcePlugin {

    private static final String TABLE_NAME = "ExchangeRates";
    private static final List<String> COLUMNS = List.of("pair", "base_currency", "quote_currency", "rate", "inverse_rate");
    private static final Map<String, Double> USD_RATES = Map.of(
            "USD", 1.0000,
            "EUR", 0.9215,
            "GBP", 0.7890,
            "JPY", 154.35,
            "CAD", 1.3870,
            "CHF", 0.8810);

    @Override
    public String getName() {
        return "FxRatesDatasourcePlugin";
    }

    @Override
    public boolean isReadOnly() {
        return true;
    }

    @Override
    public boolean supportsQuery() {
        return true;
    }

    @Override
    public void onAttach(CellContext context) {
        // Configuration is passed per request via DatasourceRequest.getConfig()
    }

    @Override
    public DatasourceResponse handleDatasource(DatasourceRequest request) {
        return switch (request.getOperation()) {
            case LIST_TABLES -> DatasourceResponse.tables(List.of(TABLE_NAME), true, true);
            case INSPECT_TABLE -> inspectTable(request);
            case LIST_ROWS -> listRows(request);
            case GET_ROW -> getRow(request);
            case QUERY -> executeQuery(request);
            case INSERT_ROW, UPDATE_ROW, DELETE_ROW ->
                    DatasourceResponse.readOnly("FxRatesDatasourcePlugin is read-only");
        };
    }

    private DatasourceResponse inspectTable(DatasourceRequest request) {
        if (!TABLE_NAME.equalsIgnoreCase(request.getTableName())) {
            return DatasourceResponse.notFound("Unknown table: " + request.getTableName());
        }
        String dsId = request.getDatasourceId() != null ? request.getDatasourceId() : "prog:fx-rates";
        TableMetadata meta = new TableMetadata(
                dsId,
                TABLE_NAME,
                "PROGRAMMATIC_VIRTUAL",
                List.of("pair"),
                List.of(
                        new ColumnMetadata("pair", "STRING", DatasheetType.STRING, false, true, false, 16, null),
                        new ColumnMetadata("base_currency", "STRING", DatasheetType.STRING, false, false, false, 8, null),
                        new ColumnMetadata("quote_currency", "STRING", DatasheetType.STRING, false, false, false, 8, null),
                        new ColumnMetadata("rate", "DECIMAL", DatasheetType.DECIMAL, false, false, false, null, null),
                        new ColumnMetadata("inverse_rate", "DECIMAL", DatasheetType.DECIMAL, false, false, false, null, null)),
                List.of(),
                false);
        return DatasourceResponse.schema(meta, true);
    }

    private List<Map<String, Object>> computeRateRows(DatasourceRequest request) {
        String base = request.queryParam("base", request.configString("baseCurrency", "USD"))
                .toUpperCase(Locale.ROOT);
        double baseUsd = USD_RATES.getOrDefault(base, 1.0);
        if (!USD_RATES.containsKey(base)) {
            base = "USD";
        }
        String effectiveBase = base;
        return USD_RATES.entrySet().stream()
                .filter(e -> !e.getKey().equals(effectiveBase))
                .sorted(Map.Entry.comparingByKey())
                .map(e -> {
                    double rate = round4(e.getValue() / baseUsd);
                    double inv = rate == 0.0 ? 0.0 : round4(1.0 / rate);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("pair", effectiveBase + "/" + e.getKey());
                    row.put("base_currency", effectiveBase);
                    row.put("quote_currency", e.getKey());
                    row.put("rate", rate);
                    row.put("inverse_rate", inv);
                    return row;
                })
                .toList();
    }

    private DatasourceResponse listRows(DatasourceRequest request) {
        if (!TABLE_NAME.equalsIgnoreCase(request.getTableName())) {
            return DatasourceResponse.notFound("Unknown table: " + request.getTableName());
        }
        return DatasourceResponse.rows(new QueryResult(COLUMNS, computeRateRows(request)));
    }

    private DatasourceResponse getRow(DatasourceRequest request) {
        DatasourceResponse all = listRows(request);
        if (!all.isSuccess()) {
            return all;
        }
        String pk = request.getPrimaryKey();
        return all.getQueryResult().getRows().stream()
                .filter(r -> pk != null && pk.equalsIgnoreCase(String.valueOf(r.get("pair"))))
                .findFirst()
                .map(DatasourceResponse::row)
                .orElseGet(() -> DatasourceResponse.notFound("Currency pair not found: " + pk));
    }

    private DatasourceResponse executeQuery(DatasourceRequest request) {
        String sql = request.getSql() == null ? "" : request.getSql().trim();
        String currencyFilter = null;
        if (!request.getParams().isEmpty() && request.getParams().getFirst() != null) {
            currencyFilter = String.valueOf(request.getParams().getFirst()).trim().toUpperCase(Locale.ROOT);
        } else {
            String upperSql = sql.toUpperCase(Locale.ROOT);
            for (String code : USD_RATES.keySet()) {
                if (upperSql.contains("'" + code + "'") || upperSql.contains("=" + code)) {
                    currencyFilter = code;
                    break;
                }
            }
        }
        List<Map<String, Object>> rows = computeRateRows(request);
        if (currencyFilter != null && !currencyFilter.isBlank()) {
            String target = currencyFilter;
            rows = rows.stream()
                    .filter(r -> target.equalsIgnoreCase(String.valueOf(r.get("quote_currency")))
                            || target.equalsIgnoreCase(String.valueOf(r.get("pair"))))
                    .toList();
        }
        return DatasourceResponse.rows(new QueryResult(COLUMNS, rows));
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
