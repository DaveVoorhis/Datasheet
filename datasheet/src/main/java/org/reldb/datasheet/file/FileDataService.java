package org.reldb.datasheet.file;

import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;
import com.opencsv.CSVWriterBuilder;
import com.opencsv.ICSVWriter;
import com.opencsv.RFC4180Parser;
import com.opencsv.RFC4180ParserBuilder;
import lombok.RequiredArgsConstructor;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.NumberToTextConverter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.util.FileTreeSupport;
import org.reldb.datasheet.util.InMemoryGridQueryEngine;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.PluginMetadata;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Pattern;

/**
 * Reads and updates {@code .csv}, {@code .txt}, {@code .xls}, and {@code .xlsx} file datasources
 * in both read-only and update-able modes with per-file locking and atomic writes.
 */
@RequiredArgsConstructor
public class FileDataService {

    public static final String TXT_COLUMN_NAME = "line";

    private static final Pattern INTEGER_LITERAL = Pattern.compile("-?(0|[1-9][0-9]*)");
    private static final Pattern DECIMAL_LITERAL = Pattern.compile("-?(0|[1-9][0-9]*)\\.[0-9]+");
    private record LoadedTable(
            String tableName,
            List<String> columns,
            List<Map<String, Object>> rows,
            List<Integer> physicalRowIndices,
            Map<String, DatasheetType> columnTypes,
            String primaryKeyColumn,
            String physicalSheetName,
            int startRowIdx,
            int startColIdx,
            boolean hasHeader) {
    }

    public record FileRowPage(QueryResult result, List<String> rowKeys) {
    }

    public record TableExportData(
            String tableName,
            List<String> columns,
            List<Map<String, Object>> rows) {
    }

    private static final int MAX_CACHED_TABLES = 32;

    private record CacheKey(
            Path path,
            String tableName,
            FileDatasourceFormat format,
            String delimiter,
            String charset,
            Boolean hasHeader,
            String pkCol,
            String sheetName,
            String customTableName,
            Integer startRow,
            Integer startColumn,
            Map<String, FileDatasourceConfig.SheetOffset> sheetOffsets,
            String txtMode) {
    }

    private record CachedTable(long lastModifiedMillis, long sizeBytes, LoadedTable table) {
    }

    private final FileDatasourceCatalog catalog;
    private final HookRegistry hookRegistry;
    private final Map<Path, ReentrantReadWriteLock> fileLocks = new ConcurrentHashMap<>();
    private final Map<CacheKey, CachedTable> tableCache = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<CacheKey, CachedTable> eldest) {
                    return size() > MAX_CACHED_TABLES;
                }
            });

    private void invalidateCacheForPath(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        synchronized (tableCache) {
            tableCache.keySet().removeIf(k -> k.path().equals(normalized));
        }
    }

    public List<String> listTables(String dsId) throws Exception {
        FileDatasourceConfig cfg = catalog.get(dsId);
        Path path = requireExistingFile(cfg);
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);
        if (fmt == FileDatasourceFormat.CSV) {
            return List.of(resolveSingleTableName(cfg, path, "data.csv"));
        }
        if (fmt == FileDatasourceFormat.TXT) {
            return List.of(resolveSingleTableName(cfg, path, "data.txt"));
        }
        ReentrantReadWriteLock lock = lockFor(path);
        lock.readLock().lock();
        try (InputStream in = Files.newInputStream(path);
             Workbook wb = WorkbookFactory.create(in)) {
            if (cfg.sheetName() != null) {
                Sheet sheet = resolveSheet(wb, cfg.sheetName(), cfg.fullDatasourceId());
                String table = cfg.tableName() != null ? cfg.tableName() : sheet.getSheetName();
                return List.of(table);
            }
            int count = wb.getNumberOfSheets();
            List<String> names = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                names.add(wb.getSheetName(i));
            }
            return names;
        } finally {
            lock.readLock().unlock();
        }
    }

    public List<String> listWorkbookSheets(Path path) throws IOException {
        if (path == null || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException("Spreadsheet file not found: " + path);
        }
        ReentrantReadWriteLock lock = lockFor(path);
        lock.readLock().lock();
        try (InputStream in = Files.newInputStream(path);
             Workbook wb = WorkbookFactory.create(in)) {
            int count = wb.getNumberOfSheets();
            List<String> names = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                names.add(wb.getSheetName(i));
            }
            return names;
        } finally {
            lock.readLock().unlock();
        }
    }

    public Map<String, Object> probeFile(
            String rawFilePath,
            FileDatasourceFormat configuredFormat,
            String contentBase64,
            String uploadedName) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        FileDatasourceFormat effFmt = configuredFormat == null ? FileDatasourceFormat.AUTO : configuredFormat;
        if (contentBase64 != null && !contentBase64.isBlank()) {
            String stripped = contentBase64.trim();
            int commaIdx = stripped.indexOf(',');
            if (stripped.startsWith("data:") && commaIdx >= 0) {
                stripped = stripped.substring(commaIdx + 1);
            }
            byte[] bytes = Base64.getDecoder().decode(stripped);
            Path fakeName = Path.of(uploadedName != null && !uploadedName.isBlank() ? uploadedName : "upload.csv");
            FileDatasourceFormat fmt = FileDatasourceFormat.resolve(effFmt, fakeName);
            out.put("format", fmt.name());
            if (!fmt.isExcel()) {
                out.put("sheets", List.of());
            } else {
                try (InputStream in = new java.io.ByteArrayInputStream(bytes);
                     Workbook wb = WorkbookFactory.create(in)) {
                    List<String> sheets = new ArrayList<>(wb.getNumberOfSheets());
                    for (int i = 0; i < wb.getNumberOfSheets(); i++) {
                        sheets.add(wb.getSheetName(i));
                    }
                    out.put("sheets", sheets);
                }
            }
            return out;
        }
        if (rawFilePath == null || rawFilePath.isBlank()) {
            throw new IllegalArgumentException("filePath is required");
        }
        String resolvedRaw = org.reldb.datasheet.config.EnvPlaceholderResolver.resolve(rawFilePath.trim());
        Path p = Path.of(resolvedRaw);
        Path base = catalog.getBaseDir().toAbsolutePath().normalize();
        Path abs = (p.isAbsolute() ? p : base.resolve(p)).normalize();
        if (!Files.isRegularFile(abs)) {
            out.put("exists", false);
            out.put("format", FileDatasourceFormat.resolve(effFmt, abs).name());
            out.put("sheets", List.of());
            return out;
        }
        FileDatasourceFormat fmt = FileDatasourceFormat.resolve(effFmt, abs);
        out.put("exists", true);
        out.put("format", fmt.name());
        out.put("sheets", !fmt.isExcel() ? List.of() : listWorkbookSheets(abs));
        return out;
    }

    public boolean isReadOnly(String dsId) {
        FileDatasourceConfig cfg = catalog.get(dsId);
        if (cfg.readOnly()) {
            return true;
        }
        Path path = catalog.resolveFilePath(cfg);
        return Files.exists(path) && !Files.isWritable(path);
    }

    public TableMetadata inspectTable(String dsId, String tableName) throws Exception {
        FileDatasourceConfig cfg = catalog.get(dsId);
        LoadedTable loaded = loadTable(cfg, tableName);
        boolean readOnly = isReadOnly(dsId);

        List<ColumnMetadata> colMeta = new ArrayList<>();
        for (String col : loaded.columns()) {
            boolean isPk = loaded.primaryKeyColumn() != null
                    && col.equalsIgnoreCase(loaded.primaryKeyColumn());
            DatasheetType dsType = loaded.columnTypes().getOrDefault(col, DatasheetType.STRING);
            boolean editable = !readOnly && !isPk;
            colMeta.add(new ColumnMetadata(
                    col,
                    dsType.name(),
                    dsType,
                    !isPk,
                    isPk,
                    editable,
                    null,
                    null,
                    null,
                    false));
        }

        List<PluginMetadata> plugins = hookRegistry.findForTable(cfg.fullDatasourceId(), loaded.tableName()).stream()
                .map(h -> new PluginMetadata(
                        h.pluginName(), h.className(), h.gitRepo(), h.gitCommitHash(), h.runtime(), h.columnName()))
                .toList();

        List<String> pks = loaded.primaryKeyColumn() == null ? List.of() : List.of(loaded.primaryKeyColumn());
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);
        String tableType = switch (fmt) {
            case CSV -> "CSV_FILE";
            case TXT -> "TXT_FILE";
            default -> "EXCEL_SHEET";
        };
        boolean canAddColumns = !readOnly && loaded.hasHeader() && fmt != FileDatasourceFormat.TXT;
        return new TableMetadata(
                cfg.fullDatasourceId(),
                loaded.tableName(),
                tableType,
                pks,
                colMeta,
                plugins,
                canAddColumns);
    }

    public QueryResult listRows(
            String dsId,
            String tableName,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws Exception {
        return listRowsWithKeys(
                dsId, tableName, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal).result();
    }

    public FileRowPage listRowsWithKeys(
            String dsId,
            String tableName,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws Exception {
        FileDatasourceConfig cfg = catalog.get(dsId);
        LoadedTable loaded = loadTable(cfg, tableName);
        List<String> columns = loaded.columns();

        record IndexedRow(Map<String, Object> row, String key) {}
        List<IndexedRow> indexed = new ArrayList<>(loaded.rows().size());
        for (int i = 0; i < loaded.rows().size(); i++) {
            Map<String, Object> row = loaded.rows().get(i);
            String key;
            if (loaded.primaryKeyColumn() != null) {
                Object pkVal = row.get(loaded.primaryKeyColumn());
                key = pkVal == null ? ("__row_" + (i + 1)) : String.valueOf(pkVal);
            } else {
                key = String.valueOf(i + 1);
            }
            indexed.add(new IndexedRow(row, key));
        }

        int boundedLimit = Math.clamp(limit <= 0 ? 100 : limit, 1, 1000);
        InMemoryGridQueryEngine.PagedResult<IndexedRow> paged = InMemoryGridQueryEngine.query(
                columns,
                indexed,
                IndexedRow::row,
                boundedLimit,
                offset,
                rawCursor,
                sortBy,
                sortDir,
                filter,
                filterColumn,
                includeTotal);
        List<String> rowKeys = paged.pageItems().stream().map(IndexedRow::key).toList();
        return new FileRowPage(paged.result(), rowKeys);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(String dsId, String tableName, String primaryKey) throws Exception {
        if (primaryKey == null) {
            return Optional.empty();
        }
        FileDatasourceConfig cfg = catalog.get(dsId);
        LoadedTable loaded = loadTable(cfg, tableName);
        int idx = findRowIndex(loaded, primaryKey);
        return idx < 0 ? Optional.empty() : Optional.of(loaded.rows().get(idx));
    }

    public Map<String, Object> insertRow(String dsId, String tableName, Map<String, Object> values) throws Exception {
        FileDatasourceConfig cfg = catalog.get(dsId);
        assertWritable(cfg);
        Path path = requireExistingFile(cfg);
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);

        ReentrantReadWriteLock lock = lockFor(path);
        lock.writeLock().lock();
        try {
            LoadedTable loaded = loadTableUnlocked(cfg, path, fmt, tableName, true);
            Map<String, Object> rawValues = values == null ? Map.of() : values;

            List<String> targetColumns = new ArrayList<>(loaded.columns());
            boolean initializeHeaders = targetColumns.isEmpty();
            if (initializeHeaders) {
                for (String key : rawValues.keySet()) {
                    if (key != null && !key.isBlank()) {
                        targetColumns.add(key.trim());
                    }
                }
                if (targetColumns.isEmpty()) {
                    throw new IllegalArgumentException("Insert payload must contain at least one column");
                }
            }
            String pkCol = loaded.primaryKeyColumn();
            if (initializeHeaders && cfg.primaryKeyColumn() != null) {
                pkCol = findCaseInsensitive(targetColumns, cfg.primaryKeyColumn());
                if (pkCol == null) {
                    throw new IllegalArgumentException("Configured primaryKeyColumn '" + cfg.primaryKeyColumn()
                            + "' must be included when initializing an empty file");
                }
            }

            Map<String, Object> normalizedRow = new LinkedHashMap<>();
            for (String col : targetColumns) {
                normalizedRow.put(col, null);
            }
            for (Map.Entry<String, Object> entry : rawValues.entrySet()) {
                String key = entry.getKey();
                if (key == null || key.isBlank()) {
                    continue;
                }
                String matchedCol = findCaseInsensitive(targetColumns, key);
                if (matchedCol == null) {
                    throw new IllegalArgumentException("Unknown column: " + key);
                }
                DatasheetType colType = loaded.columnTypes().getOrDefault(matchedCol, DatasheetType.STRING);
                normalizedRow.put(
                        matchedCol,
                        fmt == FileDatasourceFormat.TXT
                                ? coerceTxtLine(entry.getValue())
                                : coerceValue(colType, entry.getValue()));
            }
            if (fmt == FileDatasourceFormat.TXT && normalizedRow.get(TXT_COLUMN_NAME) == null) {
                normalizedRow.put(TXT_COLUMN_NAME, "");
            }

            if (pkCol != null) {
                Object pkVal = normalizedRow.get(pkCol);
                if (pkVal == null || String.valueOf(pkVal).isBlank()) {
                    throw new IllegalArgumentException("Missing primary key column '" + pkCol + "'");
                }
                String pkStr = String.valueOf(pkVal);
                for (Map<String, Object> existing : loaded.rows()) {
                    Object existingPk = existing.get(pkCol);
                    if (existingPk != null && pkStr.equals(String.valueOf(existingPk))) {
                        throw new IllegalArgumentException(
                                "Duplicate primary key value '" + pkStr + "' for column '" + pkCol + "'");
                    }
                }
            }

            if (fmt == FileDatasourceFormat.CSV) {
                writeCsvAfterInsert(cfg, path, targetColumns, loaded.rows(), normalizedRow);
            } else if (fmt == FileDatasourceFormat.TXT) {
                writeTxtAfterInsert(cfg, path, loaded.rows(), normalizedRow);
            } else {
                writeExcelAfterInsert(path, fmt, loaded.physicalSheetName(), loaded.hasHeader(),
                        loaded.startRowIdx(), loaded.startColIdx(), targetColumns,
                        loaded.physicalRowIndices(), normalizedRow, initializeHeaders);
            }
            invalidateCacheForPath(path);

            return new LinkedHashMap<>(normalizedRow);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public int updateRow(String dsId, String tableName, String primaryKey, Map<String, Object> updates) throws Exception {
        FileDatasourceConfig cfg = catalog.get(dsId);
        assertWritable(cfg);
        if (updates == null || updates.isEmpty()) {
            return 0;
        }
        Path path = requireExistingFile(cfg);
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);

        ReentrantReadWriteLock lock = lockFor(path);
        lock.writeLock().lock();
        try {
            LoadedTable loaded = loadTableUnlocked(cfg, path, fmt, tableName, false);
            int matchIdx = findRowIndex(loaded, primaryKey);
            if (matchIdx < 0) {
                return 0;
            }

            Map<String, Object> coercedUpdates = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : updates.entrySet()) {
                String key = entry.getKey();
                String matchedCol = findCaseInsensitive(loaded.columns(), key);
                if (matchedCol == null) {
                    throw new IllegalArgumentException("Unknown column: " + key);
                }
                DatasheetType colType = loaded.columnTypes().getOrDefault(matchedCol, DatasheetType.STRING);
                coercedUpdates.put(
                        matchedCol,
                        fmt == FileDatasourceFormat.TXT
                                ? coerceTxtLine(entry.getValue())
                                : coerceValue(colType, entry.getValue()));
            }

            if (loaded.primaryKeyColumn() != null
                    && coercedUpdates.containsKey(loaded.primaryKeyColumn())) {
                Object newPk = coercedUpdates.get(loaded.primaryKeyColumn());
                if (newPk == null || String.valueOf(newPk).isBlank()) {
                    throw new IllegalArgumentException("Primary key column '" + loaded.primaryKeyColumn() + "' cannot be blank");
                }
                String newPkStr = String.valueOf(newPk);
                for (int i = 0; i < loaded.rows().size(); i++) {
                    if (i == matchIdx) continue;
                    Object otherPk = loaded.rows().get(i).get(loaded.primaryKeyColumn());
                    if (otherPk != null && newPkStr.equals(String.valueOf(otherPk))) {
                        throw new IllegalArgumentException(
                                "Duplicate primary key value '" + newPkStr + "' for column '" + loaded.primaryKeyColumn() + "'");
                    }
                }
            }

            if (!fmt.isExcel()) {
                List<Map<String, Object>> nextRows = new ArrayList<>(loaded.rows().size());
                for (int i = 0; i < loaded.rows().size(); i++) {
                    Map<String, Object> rowCopy = new LinkedHashMap<>(loaded.rows().get(i));
                    if (i == matchIdx) {
                        rowCopy.putAll(coercedUpdates);
                    }
                    nextRows.add(rowCopy);
                }
                writeFlatAllRows(fmt, cfg, path, loaded.columns(), nextRows);
            } else {
                int physicalRowIdx = loaded.physicalRowIndices().get(matchIdx);
                writeExcelAfterUpdate(path, fmt, loaded.physicalSheetName(), loaded.columns(),
                        loaded.startColIdx(), physicalRowIdx, coercedUpdates);
            }
            invalidateCacheForPath(path);
            return 1;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public int deleteRow(String dsId, String tableName, String primaryKey) throws Exception {
        FileDatasourceConfig cfg = catalog.get(dsId);
        assertWritable(cfg);
        Path path = requireExistingFile(cfg);
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);

        ReentrantReadWriteLock lock = lockFor(path);
        lock.writeLock().lock();
        try {
            LoadedTable loaded = loadTableUnlocked(cfg, path, fmt, tableName, false);
            int matchIdx = findRowIndex(loaded, primaryKey);
            if (matchIdx < 0) {
                return 0;
            }

            if (!fmt.isExcel()) {
                List<Map<String, Object>> nextRows = new ArrayList<>(loaded.rows().size() - 1);
                for (int i = 0; i < loaded.rows().size(); i++) {
                    if (i != matchIdx) {
                        nextRows.add(loaded.rows().get(i));
                    }
                }
                writeFlatAllRows(fmt, cfg, path, loaded.columns(), nextRows);
            } else {
                writeExcelAfterDelete(path, fmt, loaded.physicalSheetName(),
                        loaded.startColIdx(), loaded.columns().size(), loaded.physicalRowIndices(), matchIdx);
            }
            invalidateCacheForPath(path);
            return 1;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void writeNewFileFromTables(
            FileDatasourceConfig cfg,
            List<TableExportData> tables) throws IOException {
        if (cfg == null) {
            throw new IllegalArgumentException("File datasource config must not be null");
        }
        if (tables == null || tables.isEmpty()) {
            throw new IllegalArgumentException("At least one table is required to write a file datasource");
        }
        Path path = catalog.resolveFilePath(cfg);
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);
        if (!fmt.isExcel() && tables.size() > 1) {
            throw new IllegalArgumentException(
                    "CSV/TXT file target supports only a single table; choose XLSX/XLS for multi-table export");
        }

        ReentrantReadWriteLock lock = lockFor(path);
        lock.writeLock().lock();
        try {
            if (fmt == FileDatasourceFormat.CSV) {
                TableExportData t = tables.getFirst();
                writeCsvAllRows(cfg, path, t.columns(), t.rows());
            } else if (fmt == FileDatasourceFormat.TXT) {
                TableExportData t = tables.getFirst();
                List<Map<String, Object>> lineRows = new ArrayList<>(t.rows().size());
                String sep = cfg.delimiter() != null && !cfg.delimiter().isEmpty() ? cfg.delimiter() : "\t";
                boolean hasLineCol = t.columns().stream().anyMatch(TXT_COLUMN_NAME::equalsIgnoreCase);
                for (Map<String, Object> row : t.rows()) {
                    String line;
                    if (hasLineCol) {
                        Object v = row.get(TXT_COLUMN_NAME);
                        line = v == null ? "" : String.valueOf(v).replace("\r", " ").replace("\n", " ");
                    } else if (t.columns().size() == 1) {
                        Object v = row.get(t.columns().getFirst());
                        line = v == null ? "" : String.valueOf(v).replace("\r", " ").replace("\n", " ");
                    } else {
                        List<String> parts = new ArrayList<>(t.columns().size());
                        for (String col : t.columns()) {
                            Object v = row.get(col);
                            parts.add(v == null ? "" : String.valueOf(v).replace("\r", " ").replace("\n", " "));
                        }
                        line = String.join(sep, parts);
                    }
                    lineRows.add(Map.of(TXT_COLUMN_NAME, line));
                }
                writeTxtAllRows(cfg, path, lineRows);
            } else {
                try (Workbook wb = fmt == FileDatasourceFormat.XLS ? new HSSFWorkbook() : new XSSFWorkbook()) {
                    Set<String> usedLower = new HashSet<>();
                    CellStyle[] dateStyles = new CellStyle[2];
                    for (TableExportData t : tables) {
                        String sheetName = sanitizeExcelSheetName(t.tableName(), usedLower);
                        Sheet sheet = wb.createSheet(sheetName);
                        int rowIdx = 0;
                        if (cfg.effectiveHasHeader() && !t.columns().isEmpty()) {
                            Row headerRow = sheet.createRow(rowIdx++);
                            for (int c = 0; c < t.columns().size(); c++) {
                                headerRow.createCell(c).setCellValue(t.columns().get(c));
                            }
                        }
                        for (Map<String, Object> rowData : t.rows()) {
                            Row row = sheet.createRow(rowIdx++);
                            for (int c = 0; c < t.columns().size(); c++) {
                                Object val = rowData.get(t.columns().get(c));
                                Cell cell = row.createCell(c);
                                writeExcelCellValue(wb, cell, val, dateStyles);
                            }
                        }
                    }
                    wb.setForceFormulaRecalculation(true);
                    writeWorkbookAtomically(path, wb, fmt);
                }
            }
            invalidateCacheForPath(path);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private static String sanitizeExcelSheetName(String raw, Set<String> usedLower) {
        String base = (raw == null || raw.isBlank()) ? "Sheet" : raw.trim();
        base = base.replaceAll("[\\\\/?*\\[\\]:]", "_");
        if (base.isEmpty()) {
            base = "Sheet";
        }
        if (base.length() > 31) {
            base = base.substring(0, 31);
        }
        String candidate = base;
        int suffix = 2;
        while (!usedLower.add(candidate.toLowerCase(Locale.ROOT))) {
            String tag = "_" + (suffix++);
            int maxBase = Math.max(1, 31 - tag.length());
            candidate = (base.length() > maxBase ? base.substring(0, maxBase) : base) + tag;
        }
        return candidate;
    }

    /**
     * Creates a blank CSV, TXT, XLS, or XLSX file at {@code targetPath} if it does not already exist.
     */
    public void createFileIfMissing(
            FileDatasourceConfig cfg,
            List<String> columns,
            String sheetName) throws Exception {
        Path path = catalog.resolveFilePath(cfg);
        if (Files.exists(path)) {
            return;
        }
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);
        List<String> cleanCols = columns == null ? List.of() : columns.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .toList();

        ReentrantReadWriteLock lock = lockFor(path);
        lock.writeLock().lock();
        try {
            if (Files.exists(path)) {
                return;
            }
            if (fmt == FileDatasourceFormat.TXT) {
                Files.writeString(path, "", cfg.effectiveCharset());
            } else if (fmt == FileDatasourceFormat.CSV) {
                if (cleanCols.isEmpty()) {
                    Files.writeString(path, "", cfg.effectiveCharset());
                } else {
                    writeCsvAllRows(cfg, path, cleanCols, List.of());
                }
            } else {
                String resolvedSheet = (sheetName == null || sheetName.isBlank())
                        ? (cfg.tableName() != null ? cfg.tableName() : "Sheet1")
                        : sheetName.trim();
                FileDatasourceConfig.SheetOffset offset = cfg.effectiveOffsetForSheet(resolvedSheet);
                int startRowIdx = offset.startRow() != null ? offset.startRow() - 1 : 0;
                int startColIdx = offset.startColumn() != null ? offset.startColumn() - 1 : 0;
                boolean resolvedHasHeader = offset.hasHeader() == null || offset.hasHeader();
                try (Workbook wb = fmt == FileDatasourceFormat.XLS ? new HSSFWorkbook() : new XSSFWorkbook()) {
                    Sheet sheet = wb.createSheet(resolvedSheet);
                    if (!cleanCols.isEmpty() && resolvedHasHeader) {
                        Row header = sheet.createRow(startRowIdx);
                        for (int i = 0; i < cleanCols.size(); i++) {
                            header.createCell(startColIdx + i).setCellValue(cleanCols.get(i));
                        }
                    }
                    writeWorkbookAtomically(path, wb, fmt);
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    public TableMetadata addColumn(
            String dsId,
            String tableName,
            String columnName,
            String defaultValue) throws Exception {
        FileDatasourceConfig cfg = catalog.get(dsId);
        assertWritable(cfg);
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);
        if (fmt == FileDatasourceFormat.TXT) {
            throw new IllegalArgumentException(
                    "Cannot add columns to plain text (.txt) file datasource '" + cfg.fullDatasourceId() + "'");
        }
        if (!fmt.isExcel() && !cfg.effectiveHasHeader()) {
            throw new IllegalArgumentException(
                    "Cannot add named columns to headerless file datasource '" + cfg.fullDatasourceId() + "'");
        }
        if (columnName == null || columnName.isBlank()) {
            throw new IllegalArgumentException("Column name must not be blank");
        }
        String cleanCol = columnName.trim();

        Path path = requireExistingFile(cfg);

        ReentrantReadWriteLock lock = lockFor(path);
        lock.writeLock().lock();
        try {
            LoadedTable loaded = loadTableUnlocked(cfg, path, fmt, tableName, false);
            if (!loaded.hasHeader()) {
                throw new IllegalArgumentException(
                        "Cannot add named columns to headerless sheet '" + loaded.tableName()
                                + "' in '" + cfg.fullDatasourceId() + "'");
            }
            if (findCaseInsensitive(loaded.columns(), cleanCol) != null) {
                throw new IllegalArgumentException("Column already exists: " + cleanCol);
            }

            List<String> nextColumns = new ArrayList<>(loaded.columns().size() + 1);
            nextColumns.addAll(loaded.columns());
            nextColumns.add(cleanCol);

            Object parsedDefault = (defaultValue == null || defaultValue.isBlank())
                    ? null
                    : parseCsvCell(defaultValue.trim(), classifyCsvLiteral(defaultValue.trim()));

            if (fmt == FileDatasourceFormat.CSV) {
                List<Map<String, Object>> nextRows = new ArrayList<>(loaded.rows().size());
                for (Map<String, Object> row : loaded.rows()) {
                    Map<String, Object> copy = new LinkedHashMap<>(row);
                    copy.put(cleanCol, parsedDefault);
                    nextRows.add(copy);
                }
                writeCsvAllRows(cfg, path, nextColumns, nextRows);
            } else {
                writeExcelAfterAddColumn(
                        path,
                        fmt,
                        loaded.physicalSheetName(),
                        loaded.startRowIdx(),
                        loaded.startColIdx(),
                        loaded.columns().size(),
                        cleanCol,
                        loaded.physicalRowIndices(),
                        parsedDefault);
            }
            invalidateCacheForPath(path);
            return inspectTable(dsId, loaded.tableName());
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Saves Base64-encoded uploaded file content under {@code <baseDir>/files/<sanitizedName>}
     * and returns its portable relative path {@code files/<sanitizedName>}.
     */
    public String saveUploadedFile(String fileName, String contentBase64) throws IOException {
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("Uploaded fileName must not be blank");
        }
        if (contentBase64 == null || contentBase64.isBlank()) {
            throw new IllegalArgumentException("Uploaded contentBase64 must not be blank");
        }
        String cleanName = Path.of(fileName.trim()).getFileName().toString().replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleanName.isBlank()) {
            throw new IllegalArgumentException("Invalid fileName: " + fileName);
        }
        String lower = cleanName.toLowerCase(Locale.ROOT);
        if (isUnsupportedFileExtension(lower)) {
            throw new IllegalArgumentException("Uploaded file must end with .csv, .txt, .xls, .xlsx, or .xlsm");
        }
        String stripped = contentBase64.trim();
        int commaIdx = stripped.indexOf(',');
        if (stripped.startsWith("data:") && commaIdx >= 0) {
            stripped = stripped.substring(commaIdx + 1);
        }
        byte[] bytes = Base64.getDecoder().decode(stripped);
        Path base = catalog.getBaseDir().toAbsolutePath().normalize();
        Path filesDir = base.resolve("files");
        Files.createDirectories(filesDir);
        Path dest = filesDir.resolve(cleanName).normalize();
        if (!dest.startsWith(filesDir)) {
            throw new IllegalArgumentException("Invalid upload path");
        }
        ReentrantReadWriteLock lock = lockFor(dest);
        lock.writeLock().lock();
        try {
            FileTreeSupport.writeBytesAtomically(dest, bytes);
            invalidateCacheForPath(dest);
        } finally {
            lock.writeLock().unlock();
        }
        return "files/" + cleanName;
    }

    /**
     * Lists subdirectories and {@code .csv}/{@code .txt}/{@code .xls}/{@code .xlsx} files under the requested directory
     * so UI callers can browse and select an existing file path.
     */
    public Map<String, Object> browseDirectory(String rawDir) throws IOException {
        Path baseDir = catalog.getBaseDir().toAbsolutePath().normalize();
        Path homeDir = Path.of(System.getProperty("user.home", baseDir.toString())).toAbsolutePath().normalize();
        Path resolved;
        if (rawDir == null || rawDir.isBlank()) {
            resolved = baseDir;
        } else {
            String trimmed = rawDir.trim();
            if ("~".equals(trimmed)) {
                resolved = homeDir;
            } else if (trimmed.startsWith("~/") || trimmed.startsWith("~\\")) {
                resolved = homeDir.resolve(trimmed.substring(2)).normalize();
            } else {
                Path p = Path.of(trimmed);
                resolved = (p.isAbsolute() ? p : baseDir.resolve(p)).normalize();
            }
            if (Files.isRegularFile(resolved) && resolved.getParent() != null) {
                resolved = resolved.getParent();
            }
        }
        if (!Files.exists(resolved) || !Files.isDirectory(resolved)) {
            throw new IllegalArgumentException("Directory does not exist: " + resolved);
        }

        List<Map<String, Object>> dirs = new ArrayList<>();
        List<Map<String, Object>> files = new ArrayList<>();
        try (var stream = Files.list(resolved)) {
            for (Path entry : stream.toList()) {
                String name = entry.getFileName() == null ? "" : entry.getFileName().toString();
                if (name.isEmpty() || name.startsWith(".")) {
                    continue;
                }
                Path abs = entry.toAbsolutePath().normalize();
                if (Files.isDirectory(abs)) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("name", name);
                    item.put("type", "dir");
                    item.put("path", abs.toString());
                    if (abs.startsWith(baseDir)) {
                        item.put("relativePath", baseDir.relativize(abs).toString().replace('\\', '/'));
                    }
                    dirs.add(item);
                } else if (Files.isRegularFile(abs)) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (isUnsupportedFileExtension(lower)) {
                        continue;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("name", name);
                    item.put("type", "file");
                    item.put("path", abs.toString());
                    if (abs.startsWith(baseDir)) {
                        item.put("relativePath", baseDir.relativize(abs).toString().replace('\\', '/'));
                    }
                    try {
                        item.put("size", Files.size(abs));
                    } catch (IOException ignored) {
                    }
                    files.add(item);
                }
            }
        }
        dirs.sort((a, b) -> String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name"))));
        files.sort((a, b) -> String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name"))));
        List<Map<String, Object>> entries = new ArrayList<>(dirs.size() + files.size());
        entries.addAll(dirs);
        entries.addAll(files);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currentDir", resolved.toString());
        out.put("parentDir", resolved.getParent() != null ? resolved.getParent().toString() : null);
        out.put("baseDir", baseDir.toString());
        out.put("homeDir", homeDir.toString());
        out.put("entries", entries);
        return out;
    }

    /**
     * Reads the full plain-text content of a {@code .txt} file datasource.
     */
    public Map<String, Object> readRawText(String dsId) throws IOException {
        FileDatasourceConfig cfg = catalog.get(dsId);
        Path path = requireExistingFile(cfg);
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);
        if (fmt != FileDatasourceFormat.TXT) {
            throw new IllegalArgumentException(
                    "Raw text mode is only supported for .txt file datasources (got " + fmt + ")");
        }
        String tableName = resolveSingleTableName(cfg, path, "data.txt");
        ReentrantReadWriteLock lock = lockFor(path);
        lock.readLock().lock();
        try {
            String raw = Files.readString(path, cfg.effectiveCharset());
            String content = stripBom(raw);
            int lineCount = countLines(content);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("datasourceId", cfg.fullDatasourceId());
            out.put("tableName", tableName);
            out.put("filePath", cfg.filePath());
            out.put("charset", cfg.effectiveCharset().name());
            out.put("readOnly", isReadOnly(dsId));
            out.put("txtMode", cfg.effectiveTxtMode());
            out.put("content", content);
            out.put("lineCount", lineCount);
            return out;
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Atomically replaces the plain-text content of an update-able {@code .txt} file datasource.
     */
    public Map<String, Object> writeRawTextWithPrecondition(
            String dsId,
            String content,
            java.util.Collection<String> ifMatchHeaders) throws IOException {
        FileDatasourceConfig cfg = catalog.get(dsId);
        assertWritable(cfg);
        Path path = requireExistingFile(cfg);
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);
        if (fmt != FileDatasourceFormat.TXT) {
            throw new IllegalArgumentException(
                    "Raw text mode is only supported for .txt file datasources (got " + fmt + ")");
        }
        String tableName = resolveSingleTableName(cfg, path, "data.txt");
        String normalized = content == null ? "" : content;
        ReentrantReadWriteLock lock = lockFor(path);
        lock.writeLock().lock();
        try {
            if (HttpEtagSupport.hasIfMatch(ifMatchHeaders)) {
                String currentContent = stripBom(Files.readString(path, cfg.effectiveCharset()));
                String currentEtag = HttpEtagSupport.strongEtagFromBytes(
                        currentContent.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if (!HttpEtagSupport.matchesIfMatch(ifMatchHeaders, currentEtag)) {
                    throw new PreconditionFailedException(
                            412,
                            currentEtag,
                            "Precondition failed (If-Match mismatch) for file datasource '" + cfg.id() + "'");
                }
            }
            FileTreeSupport.writeStringAtomically(path, normalized, cfg.effectiveCharset());
            invalidateCacheForPath(path);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "saved");
            out.put("datasourceId", cfg.fullDatasourceId());
            out.put("tableName", tableName);
            out.put("charset", cfg.effectiveCharset().name());
            out.put("readOnly", isReadOnly(dsId));
            out.put("txtMode", cfg.effectiveTxtMode());
            out.put("lineCount", countLines(normalized));
            out.put("etag", HttpEtagSupport.strongEtagFromBytes(
                    normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return out;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private static int countLines(String content) {
        if (content == null || content.isEmpty()) {
            return 0;
        }
        int count = 1;
        for (int i = 0; i < content.length(); i++) {
            if (content.charAt(i) == '\n' && i + 1 < content.length()) {
                count++;
            }
        }
        return count;
    }

    // ==================== Internal Loading & Resolution ====================

    private LoadedTable loadTable(FileDatasourceConfig cfg, String tableName) throws Exception {
        Path path = requireExistingFile(cfg);
        FileDatasourceFormat fmt = catalog.resolveFormat(cfg);
        ReentrantReadWriteLock lock = lockFor(path);
        lock.readLock().lock();
        try {
            Path normPath = path.toAbsolutePath().normalize();
            BasicFileAttributes attrs = Files.readAttributes(normPath, BasicFileAttributes.class);
            long mtime = attrs.lastModifiedTime().toMillis();
            long size = attrs.size();
            CacheKey key = new CacheKey(
                    normPath,
                    tableName == null ? "" : tableName.trim().toLowerCase(Locale.ROOT),
                    fmt,
                    cfg.delimiter(),
                    cfg.effectiveCharset().name(),
                    cfg.effectiveHasHeader(),
                    cfg.primaryKeyColumn(),
                    cfg.sheetName(),
                    cfg.tableName(),
                    cfg.startRow(),
                    cfg.startColumn(),
                    cfg.sheetOffsets(),
                    cfg.txtMode());
            CachedTable cached = tableCache.get(key);
            if (cached != null && cached.lastModifiedMillis() == mtime && cached.sizeBytes() == size) {
                return cached.table();
            }
            LoadedTable loaded = loadTableUnlocked(cfg, path, fmt, tableName, false);
            tableCache.put(key, new CachedTable(mtime, size, loaded));
            return loaded;
        } finally {
            lock.readLock().unlock();
        }
    }

    private LoadedTable loadTableUnlocked(
            FileDatasourceConfig cfg,
            Path path,
            FileDatasourceFormat fmt,
            String tableName,
            boolean allowEmptyWithPk) throws Exception {
        return switch (fmt) {
            case CSV -> loadCsv(cfg, path, tableName, allowEmptyWithPk);
            case TXT -> loadTxt(cfg, path, tableName);
            default -> loadExcelSheet(cfg, path, tableName, allowEmptyWithPk);
        };
    }

    private LoadedTable loadTxt(FileDatasourceConfig cfg, Path path, String requestedTable) throws Exception {
        String canonicalTable = resolveSingleTableName(cfg, path, "data.txt");
        if (requestedTable != null && !requestedTable.isBlank() && !canonicalTable.equalsIgnoreCase(requestedTable.trim())) {
            throw new IllegalArgumentException(
                    "Unknown table '" + requestedTable + "' in text file datasource '" + cfg.fullDatasourceId()
                            + "' (expected '" + canonicalTable + "')");
        }

        List<String> lines = Files.readAllLines(path, cfg.effectiveCharset());
        List<Map<String, Object>> rows = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            String line = i == 0 ? stripBom(lines.get(i)) : lines.get(i);
            Map<String, Object> row = new LinkedHashMap<>(1);
            row.put(TXT_COLUMN_NAME, line);
            rows.add(row);
        }

        List<String> headers = List.of(TXT_COLUMN_NAME);
        Map<String, DatasheetType> types = Map.of(TXT_COLUMN_NAME, DatasheetType.STRING);
        return finalizeLoadedTable(cfg, canonicalTable, canonicalTable, headers, rows, List.of(), types, 0, 0, false);
    }

    private LoadedTable loadCsv(
            FileDatasourceConfig cfg,
            Path path,
            String requestedTable,
            boolean allowEmptyWithPk) throws Exception {
        String canonicalTable = resolveSingleTableName(cfg, path, "data.csv");
        if (requestedTable != null && !requestedTable.isBlank() && !canonicalTable.equalsIgnoreCase(requestedTable.trim())) {
            throw new IllegalArgumentException(
                    "Unknown table '" + requestedTable + "' in CSV datasource '" + cfg.fullDatasourceId()
                            + "' (expected '" + canonicalTable + "')");
        }

        List<String[]> rawRecords;
        RFC4180Parser parser = new RFC4180ParserBuilder()
                .withSeparator(cfg.effectiveDelimiter())
                .build();
        try (Reader reader = Files.newBufferedReader(path, cfg.effectiveCharset());
             CSVReader csvReader = new CSVReaderBuilder(reader).withCSVParser(parser).build()) {
            rawRecords = csvReader.readAll();
        }

        if (rawRecords.isEmpty()) {
            if (cfg.primaryKeyColumn() != null && !allowEmptyWithPk) {
                throw new IllegalArgumentException("Configured primaryKeyColumn '" + cfg.primaryKeyColumn()
                        + "' not found in empty CSV '" + canonicalTable + "'");
            }
            return new LoadedTable(canonicalTable, List.of(), List.of(), List.of(), Map.of(), null, canonicalTable, 0, 0,
                    cfg.effectiveHasHeader());
        }

        if (rawRecords.getFirst().length > 0 && rawRecords.getFirst()[0] != null) {
            rawRecords.getFirst()[0] = stripBom(rawRecords.getFirst()[0]);
        }

        boolean hasHeader = cfg.effectiveHasHeader();
        int dataStart = hasHeader ? 1 : 0;

        int maxCols = 0;
        for (String[] rec : rawRecords) {
            maxCols = Math.max(maxCols, rec.length);
        }
        if (maxCols == 0) {
            return new LoadedTable(canonicalTable, List.of(), List.of(), List.of(), Map.of(), null, canonicalTable, 0, 0,
                    hasHeader);
        }

        List<String> headers = hasHeader
                ? normalizeHeaders(rawRecords.getFirst(), maxCols)
                : sequentialHeaders(maxCols);

        List<String[]> dataRecords = new ArrayList<>();
        for (int i = dataStart; i < rawRecords.size(); i++) {
            String[] rec = rawRecords.get(i);
            if (isBlankCsvRecord(rec)) {
                continue;
            }
            dataRecords.add(rec);
        }

        Map<String, DatasheetType> inferredTypes = inferCsvColumnTypes(headers, dataRecords);
        List<Map<String, Object>> rows = new ArrayList<>(dataRecords.size());
        for (String[] rec : dataRecords) {
            Map<String, Object> row = new LinkedHashMap<>(headers.size());
            for (int c = 0; c < headers.size(); c++) {
                String col = headers.get(c);
                String rawVal = c < rec.length ? rec[c] : null;
                row.put(col, parseCsvCell(rawVal, inferredTypes.getOrDefault(col, DatasheetType.STRING)));
            }
            rows.add(row);
        }

        return finalizeLoadedTable(cfg, canonicalTable, canonicalTable, headers, rows, List.of(), inferredTypes, 0, 0,
                hasHeader);
    }

    private LoadedTable loadExcelSheet(
            FileDatasourceConfig cfg,
            Path path,
            String requestedTable,
            boolean allowEmptyWithPk) throws Exception {
        try (InputStream in = Files.newInputStream(path);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet;
            String canonicalTable;
            String physicalSheetName;
            if (cfg.sheetName() != null) {
                sheet = resolveSheet(wb, cfg.sheetName(), cfg.fullDatasourceId());
                physicalSheetName = sheet.getSheetName();
                canonicalTable = cfg.tableName() != null ? cfg.tableName() : physicalSheetName;
                if (requestedTable != null && !requestedTable.isBlank()
                        && !canonicalTable.equalsIgnoreCase(requestedTable.trim())
                        && !physicalSheetName.equalsIgnoreCase(requestedTable.trim())) {
                    throw new IllegalArgumentException(
                            "Unknown table '" + requestedTable + "' in Excel datasource '" + cfg.fullDatasourceId()
                                    + "' (expected '" + canonicalTable + "')");
                }
            } else {
                sheet = resolveSheet(wb, requestedTable, cfg.fullDatasourceId());
                physicalSheetName = sheet.getSheetName();
                canonicalTable = physicalSheetName;
            }

            FileDatasourceConfig.SheetOffset offset = cfg.effectiveOffsetForSheet(physicalSheetName);
            int startRowIdx = offset.startRow() != null
                    ? offset.startRow() - 1
                    : Math.max(0, sheet.getFirstRowNum());
            int startColIdx = offset.startColumn() != null ? offset.startColumn() - 1 : 0;
            boolean hasHeader = offset.hasHeader() == null || offset.hasHeader();
            int lastRowNum = sheet.getLastRowNum();

            if (sheet.getPhysicalNumberOfRows() == 0 || startRowIdx > lastRowNum) {
                if (cfg.primaryKeyColumn() != null && !allowEmptyWithPk) {
                    throw new IllegalArgumentException("Configured primaryKeyColumn '" + cfg.primaryKeyColumn()
                            + "' not found in empty sheet '" + canonicalTable + "'");
                }
                return new LoadedTable(canonicalTable, List.of(), List.of(), List.of(), Map.of(), null,
                        physicalSheetName, startRowIdx, startColIdx, hasHeader);
            }

            FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
            DataFormatter formatter = new DataFormatter();

            int maxLastCellNum = 0;
            for (int r = startRowIdx; r <= lastRowNum; r++) {
                Row row = sheet.getRow(r);
                if (row != null && row.getLastCellNum() > maxLastCellNum) {
                    maxLastCellNum = row.getLastCellNum();
                }
            }
            int colCount = maxLastCellNum - startColIdx;
            if (colCount <= 0) {
                if (cfg.primaryKeyColumn() != null && !allowEmptyWithPk) {
                    throw new IllegalArgumentException("Configured primaryKeyColumn '" + cfg.primaryKeyColumn()
                            + "' not found in empty sheet '" + canonicalTable + "'");
                }
                return new LoadedTable(canonicalTable, List.of(), List.of(), List.of(), Map.of(), null,
                        physicalSheetName, startRowIdx, startColIdx, hasHeader);
            }

            List<String> headers;
            int dataStart;
            if (hasHeader) {
                Row headerRow = sheet.getRow(startRowIdx);
                String[] rawHeaders = new String[colCount];
                for (int c = 0; c < colCount; c++) {
                    Cell cell = headerRow == null ? null : headerRow.getCell(startColIdx + c);
                    rawHeaders[c] = cell == null ? "" : readHeaderCellText(cell, evaluator, formatter);
                }
                headers = normalizeHeaders(rawHeaders, colCount);
                dataStart = startRowIdx + 1;
            } else {
                headers = sequentialHeaders(colCount);
                dataStart = startRowIdx;
            }

            List<Map<String, Object>> rows = new ArrayList<>();
            List<Integer> physicalRowIndices = new ArrayList<>();
            for (int r = dataStart; r <= lastRowNum; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                Map<String, Object> rowMap = new LinkedHashMap<>(headers.size());
                boolean anyNonEmpty = false;
                for (int c = 0; c < headers.size(); c++) {
                    Cell cell = row.getCell(startColIdx + c);
                    Object val = readExcelCellValue(cell, evaluator, formatter);
                    if (val != null && (!(val instanceof String s) || !s.isEmpty())) {
                        anyNonEmpty = true;
                    }
                    rowMap.put(headers.get(c), val);
                }
                if (anyNonEmpty) {
                    rows.add(rowMap);
                    physicalRowIndices.add(r);
                }
            }

            Map<String, DatasheetType> inferredTypes = new LinkedHashMap<>();
            for (String col : headers) {
                inferredTypes.put(col, inferColumnTypeFromValues(col, rows));
            }
            return finalizeLoadedTable(
                    cfg, canonicalTable, physicalSheetName, headers, rows, physicalRowIndices, inferredTypes,
                    startRowIdx, startColIdx, hasHeader);
        }
    }

    private LoadedTable finalizeLoadedTable(
            FileDatasourceConfig cfg,
            String tableName,
            String physicalSheetName,
            List<String> headers,
            List<Map<String, Object>> rows,
            List<Integer> physicalRowIndices,
            Map<String, DatasheetType> inferredTypes,
            int startRowIdx,
            int startColIdx,
            boolean hasHeader) {
        String pkCol = null;
        if (cfg.primaryKeyColumn() != null) {
            pkCol = findCaseInsensitive(headers, cfg.primaryKeyColumn());
            if (pkCol == null) {
                throw new IllegalArgumentException(
                        "Configured primaryKeyColumn '" + cfg.primaryKeyColumn() + "' not found in '" + tableName + "'");
            }
        }
        return new LoadedTable(
                tableName, headers, rows, physicalRowIndices, inferredTypes, pkCol, physicalSheetName,
                startRowIdx, startColIdx, hasHeader);
    }

    // ==================== Write Operations ====================

    private void writeFlatAllRows(
            FileDatasourceFormat fmt,
            FileDatasourceConfig cfg,
            Path path,
            List<String> columns,
            List<Map<String, Object>> rows) throws IOException {
        if (fmt == FileDatasourceFormat.TXT) {
            writeTxtAllRows(cfg, path, rows);
        } else {
            writeCsvAllRows(cfg, path, columns, rows);
        }
    }

    private void writeTxtAfterInsert(
            FileDatasourceConfig cfg,
            Path path,
            List<Map<String, Object>> existingRows,
            Map<String, Object> newRow) throws IOException {
        List<Map<String, Object>> allRows = new ArrayList<>(existingRows.size() + 1);
        allRows.addAll(existingRows);
        allRows.add(newRow);
        writeTxtAllRows(cfg, path, allRows);
    }

    private void writeTxtAllRows(
            FileDatasourceConfig cfg,
            Path path,
            List<Map<String, Object>> rows) throws IOException {
        Path parent = path.toAbsolutePath().normalize().getParent();
        Path tmp;
        if (parent != null) {
            Files.createDirectories(parent);
            tmp = Files.createTempFile(parent, ".ds-txt-", ".tmp");
        } else {
            tmp = Files.createTempFile(".ds-txt-", ".tmp");
        }
        boolean moved = false;
        try {
            List<String> lines = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) {
                lines.add(coerceTxtLine(row.get(TXT_COLUMN_NAME)));
            }
            Files.write(tmp, lines, cfg.effectiveCharset());
            moveAtomically(tmp, path);
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private void writeCsvAfterInsert(
            FileDatasourceConfig cfg,
            Path path,
            List<String> columns,
            List<Map<String, Object>> existingRows,
            Map<String, Object> newRow) throws IOException {
        List<Map<String, Object>> allRows = new ArrayList<>(existingRows.size() + 1);
        allRows.addAll(existingRows);
        allRows.add(newRow);
        writeCsvAllRows(cfg, path, columns, allRows);
    }

    private void writeCsvAllRows(
            FileDatasourceConfig cfg,
            Path path,
            List<String> columns,
            List<Map<String, Object>> rows) throws IOException {
        Path parent = path.toAbsolutePath().normalize().getParent();
        Path tmp;
        if (parent != null) {
            Files.createDirectories(parent);
            tmp = Files.createTempFile(parent, ".ds-csv-", ".tmp");
        } else {
            tmp = Files.createTempFile(".ds-csv-", ".tmp");
        }
        boolean moved = false;
        try {
            try (Writer writer = Files.newBufferedWriter(tmp, cfg.effectiveCharset());
                 ICSVWriter csvWriter = new CSVWriterBuilder(writer)
                         .withSeparator(cfg.effectiveDelimiter())
                         .build()) {
                if (cfg.effectiveHasHeader() && !columns.isEmpty()) {
                    csvWriter.writeNext(columns.toArray(String[]::new), false);
                }
                for (Map<String, Object> row : rows) {
                    String[] line = new String[columns.size()];
                    for (int i = 0; i < columns.size(); i++) {
                        line[i] = formatValueForCsv(row.get(columns.get(i)));
                    }
                    csvWriter.writeNext(line, false);
                }
                csvWriter.flush();
            }
            moveAtomically(tmp, path);
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private void writeExcelAfterInsert(
            Path path,
            FileDatasourceFormat fmt,
            String sheetName,
            boolean hasHeader,
            int startRowIdx,
            int startColIdx,
            List<String> columns,
            List<Integer> existingPhysicalIndices,
            Map<String, Object> newRow,
            boolean initializeHeaders) throws IOException {
        try (InputStream in = Files.newInputStream(path);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = resolveSheet(wb, sheetName, path.getFileName().toString());
            if (initializeHeaders && hasHeader) {
                Row headerRow = sheet.getRow(startRowIdx);
                if (headerRow == null) {
                    headerRow = sheet.createRow(startRowIdx);
                }
                for (int c = 0; c < columns.size(); c++) {
                    int physColIdx = startColIdx + c;
                    Cell cell = headerRow.getCell(physColIdx);
                    if (cell == null) {
                        cell = headerRow.createCell(physColIdx);
                    }
                    cell.setCellValue(columns.get(c));
                }
            }
            int nextPhysIdx;
            if (!existingPhysicalIndices.isEmpty()) {
                nextPhysIdx = existingPhysicalIndices.getLast() + 1;
            } else if (hasHeader) {
                nextPhysIdx = startRowIdx + 1;
            } else {
                nextPhysIdx = startRowIdx;
            }
            Row row = sheet.getRow(nextPhysIdx);
            if (row == null) {
                row = sheet.createRow(nextPhysIdx);
            }
            CellStyle[] dateStyles = new CellStyle[2];
            for (int c = 0; c < columns.size(); c++) {
                String col = columns.get(c);
                int physColIdx = startColIdx + c;
                Cell cell = row.getCell(physColIdx);
                if (cell == null) {
                    cell = row.createCell(physColIdx);
                }
                writeExcelCellValue(wb, cell, newRow.get(col), dateStyles);
            }
            wb.setForceFormulaRecalculation(true);
            writeWorkbookAtomically(path, wb, fmt);
        }
    }

    private void writeExcelAfterUpdate(
            Path path,
            FileDatasourceFormat fmt,
            String sheetName,
            List<String> columns,
            int startColIdx,
            int physicalRowIdx,
            Map<String, Object> updates) throws IOException {
        try (InputStream in = Files.newInputStream(path);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = resolveSheet(wb, sheetName, path.getFileName().toString());
            Row row = sheet.getRow(physicalRowIdx);
            if (row == null) {
                row = sheet.createRow(physicalRowIdx);
            }
            CellStyle[] dateStyles = new CellStyle[2];
            for (Map.Entry<String, Object> entry : updates.entrySet()) {
                int colIdx = columns.indexOf(entry.getKey());
                if (colIdx < 0) continue;
                int physColIdx = startColIdx + colIdx;
                Cell cell = row.getCell(physColIdx);
                if (cell == null) {
                    cell = row.createCell(physColIdx);
                }
                writeExcelCellValue(wb, cell, entry.getValue(), dateStyles);
            }
            wb.setForceFormulaRecalculation(true);
            writeWorkbookAtomically(path, wb, fmt);
        }
    }

    private void writeExcelAfterDelete(
            Path path,
            FileDatasourceFormat fmt,
            String sheetName,
            int startColIdx,
            int colCount,
            List<Integer> physicalRowIndices,
            int matchIdx) throws IOException {
        int physicalRowIdx = physicalRowIndices.get(matchIdx);
        try (InputStream in = Files.newInputStream(path);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = resolveSheet(wb, sheetName, path.getFileName().toString());
            int lastRowNum = sheet.getLastRowNum();
            if (startColIdx > 0 && hasNonBlankCellsBeforeColumn(sheet, physicalRowIdx, lastRowNum, startColIdx)) {
                for (int i = matchIdx; i < physicalRowIndices.size() - 1; i++) {
                    Row dstRow = sheet.getRow(physicalRowIndices.get(i));
                    if (dstRow == null) {
                        dstRow = sheet.createRow(physicalRowIndices.get(i));
                    }
                    Row srcRow = sheet.getRow(physicalRowIndices.get(i + 1));
                    for (int c = 0; c < colCount; c++) {
                        int physColIdx = startColIdx + c;
                        Cell srcCell = srcRow == null ? null : srcRow.getCell(physColIdx);
                        copyExcelCell(srcCell, dstRow, physColIdx);
                    }
                }
                Row tailRow = sheet.getRow(physicalRowIndices.getLast());
                if (tailRow != null) {
                    for (int c = 0; c < colCount; c++) {
                        Cell cell = tailRow.getCell(startColIdx + c);
                        if (cell != null) {
                            tailRow.removeCell(cell);
                        }
                    }
                }
            } else if (physicalRowIdx < lastRowNum) {
                sheet.shiftRows(physicalRowIdx + 1, lastRowNum, -1, true, false);
            } else {
                Row r = sheet.getRow(physicalRowIdx);
                if (r != null) {
                    sheet.removeRow(r);
                }
            }
            wb.setForceFormulaRecalculation(true);
            writeWorkbookAtomically(path, wb, fmt);
        }
    }

    private static boolean hasNonBlankCellsBeforeColumn(Sheet sheet, int fromRow, int toRow, int startColIdx) {
        for (int r = fromRow; r <= toRow; r++) {
            Row row = sheet.getRow(r);
            if (row == null) continue;
            for (int c = 0; c < startColIdx; c++) {
                Cell cell = row.getCell(c);
                if (cell != null && cell.getCellType() != CellType.BLANK) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void copyExcelCell(Cell srcCell, Row dstRow, int physColIdx) {
        Cell dstCell = dstRow.getCell(physColIdx);
        if (srcCell == null || srcCell.getCellType() == CellType.BLANK) {
            if (dstCell != null) {
                dstRow.removeCell(dstCell);
            }
            return;
        }
        if (dstCell == null) {
            dstCell = dstRow.createCell(physColIdx);
        }
        if (srcCell.getCellStyle() != null) {
            dstCell.setCellStyle(srcCell.getCellStyle());
        }
        switch (srcCell.getCellType()) {
            case BOOLEAN -> dstCell.setCellValue(srcCell.getBooleanCellValue());
            case NUMERIC -> dstCell.setCellValue(srcCell.getNumericCellValue());
            case STRING -> dstCell.setCellValue(srcCell.getStringCellValue());
            case FORMULA -> dstCell.setCellFormula(srcCell.getCellFormula());
            case ERROR -> dstCell.setCellErrorValue(srcCell.getErrorCellValue());
            default -> dstCell.setBlank();
        }
    }

    private void writeExcelAfterAddColumn(
            Path path,
            FileDatasourceFormat fmt,
            String sheetName,
            int startRowIdx,
            int startColIdx,
            int existingColCount,
            String columnName,
            List<Integer> existingPhysicalIndices,
            Object defaultValue) throws IOException {
        try (InputStream in = Files.newInputStream(path);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = resolveSheet(wb, sheetName, path.getFileName().toString());
            int physNewColIdx = startColIdx + existingColCount;
            Row headerRow = sheet.getRow(startRowIdx);
            if (headerRow == null) {
                headerRow = sheet.createRow(startRowIdx);
            }
            Cell headerCell = headerRow.getCell(physNewColIdx);
            if (headerCell == null) {
                headerCell = headerRow.createCell(physNewColIdx);
            }
            headerCell.setCellValue(columnName);
            if (existingColCount > 0) {
                Cell prevHeader = headerRow.getCell(physNewColIdx - 1);
                if (prevHeader != null && prevHeader.getCellStyle() != null) {
                    headerCell.setCellStyle(prevHeader.getCellStyle());
                }
            }

            if (defaultValue != null && !existingPhysicalIndices.isEmpty()) {
                CellStyle[] dateStyles = new CellStyle[2];
                for (int physRowIdx : existingPhysicalIndices) {
                    Row row = sheet.getRow(physRowIdx);
                    if (row == null) {
                        row = sheet.createRow(physRowIdx);
                    }
                    Cell cell = row.getCell(physNewColIdx);
                    if (cell == null) {
                        cell = row.createCell(physNewColIdx);
                    }
                    writeExcelCellValue(wb, cell, defaultValue, dateStyles);
                }
            }
            wb.setForceFormulaRecalculation(true);
            writeWorkbookAtomically(path, wb, fmt);
        }
    }

    private static void writeWorkbookAtomically(Path path, Workbook wb, FileDatasourceFormat fmt) throws IOException {
        Path parent = path.toAbsolutePath().normalize().getParent();
        String suffix = fmt == FileDatasourceFormat.XLS ? ".xls.tmp" : ".xlsx.tmp";
        Path tmp;
        if (parent != null) {
            Files.createDirectories(parent);
            tmp = Files.createTempFile(parent, ".ds-excel-", suffix);
        } else {
            tmp = Files.createTempFile(".ds-excel-", suffix);
        }
        boolean moved = false;
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                wb.write(out);
                out.flush();
            }
            moveAtomically(tmp, path);
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        FileTreeSupport.moveAtomically(source, target);
    }

    // ==================== Cell Parsing & Type Inference ====================

    private static Object readExcelCellValue(Cell cell, FormulaEvaluator evaluator, DataFormatter formatter) {
        if (cell == null) {
            return null;
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            try {
                CellValue evaluated = evaluator.evaluate(cell);
                if (evaluated == null) {
                    return null;
                }
                return switch (evaluated.getCellType()) {
                    case BOOLEAN -> evaluated.getBooleanValue();
                    case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                            ? formatExcelDate(DateUtil.getLocalDateTime(evaluated.getNumberValue()))
                            : normalizeExcelNumber(evaluated.getNumberValue());
                    case STRING -> emptyToNull(evaluated.getStringValue());
                    case BLANK -> null;
                    case ERROR -> "#ERR";
                    default -> formatter.formatCellValue(cell, evaluator);
                };
            } catch (Exception e) {
                CellType cached = cell.getCachedFormulaResultType();
                return switch (cached) {
                    case BOOLEAN -> cell.getBooleanCellValue();
                    case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                            ? formatExcelDate(cell.getLocalDateTimeCellValue())
                            : normalizeExcelNumber(cell.getNumericCellValue());
                    case STRING -> emptyToNull(cell.getStringCellValue());
                    default -> null;
                };
            }
        }
        return switch (type) {
            case BLANK -> null;
            case BOOLEAN -> cell.getBooleanCellValue();
            case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                    ? formatExcelDate(cell.getLocalDateTimeCellValue())
                    : normalizeExcelNumber(cell.getNumericCellValue());
            case STRING -> emptyToNull(cell.getStringCellValue());
            case ERROR -> "#ERR";
            default -> emptyToNull(formatter.formatCellValue(cell));
        };
    }

    private static String readHeaderCellText(Cell cell, FormulaEvaluator evaluator, DataFormatter formatter) {
        Object val = readExcelCellValue(cell, evaluator, formatter);
        return val == null ? "" : String.valueOf(val).trim();
    }

    private static void writeExcelCellValue(Workbook wb, Cell cell, Object value, CellStyle[] dateStyles) {
        switch (value) {
            case null -> cell.setBlank();
            case Boolean b -> cell.setCellValue(b);
            case Number n -> {
                double d = n.doubleValue();
                if (Double.isFinite(d)) {
                    cell.setCellValue(d);
                } else {
                    cell.setCellValue(String.valueOf(n));
                }
            }
            case LocalDate ld -> {
                cell.setCellValue(ld);
                if (!DateUtil.isCellDateFormatted(cell)) {
                    cell.setCellStyle(getOrCreateDateStyle(wb, dateStyles, 0, "yyyy-mm-dd"));
                }
            }
            case LocalDateTime ldt -> {
                cell.setCellValue(ldt);
                if (!DateUtil.isCellDateFormatted(cell)) {
                    cell.setCellStyle(getOrCreateDateStyle(wb, dateStyles, 1, "yyyy-mm-dd hh:mm:ss"));
                }
            }
            default -> cell.setCellValue(String.valueOf(value));
        }
    }

    private static CellStyle getOrCreateDateStyle(Workbook wb, CellStyle[] cache, int slot, String format) {
        if (cache[slot] == null) {
            CellStyle style = wb.createCellStyle();
            style.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat(format));
            cache[slot] = style;
        }
        return cache[slot];
    }

    private static Number normalizeExcelNumber(double raw) {
        if (Double.isNaN(raw) || Double.isInfinite(raw)) {
            return raw;
        }
        String text = NumberToTextConverter.toText(raw);
        BigDecimal bd = new BigDecimal(text);
        try {
            if (bd.stripTrailingZeros().scale() <= 0) {
                return bd.longValueExact();
            }
        } catch (ArithmeticException ignored) {
        }
        return bd;
    }

    private static String formatExcelDate(LocalDateTime ldt) {
        if (ldt == null) {
            return null;
        }
        if (ldt.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)) {
            return ldt.toLocalDate().toString();
        }
        return ldt.toString();
    }

    private static Map<String, DatasheetType> inferCsvColumnTypes(List<String> headers, List<String[]> rows) {
        Map<String, DatasheetType> types = new LinkedHashMap<>();
        for (int c = 0; c < headers.size(); c++) {
            DatasheetType inferred = null;
            for (String[] rec : rows) {
                String raw = c < rec.length ? rec[c] : null;
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String trimmed = raw.trim();
                DatasheetType sample = classifyCsvLiteral(trimmed);
                inferred = mergeTypes(inferred, sample);
                if (inferred == DatasheetType.TEXT) {
                    break;
                }
            }
            types.put(headers.get(c), inferred == null ? DatasheetType.STRING : inferred);
        }
        return types;
    }

    private static DatasheetType classifyCsvLiteral(String trimmed) {
        if ("true".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed)) {
            return DatasheetType.BOOLEAN;
        }
        if (INTEGER_LITERAL.matcher(trimmed).matches()) {
            try {
                Long.parseLong(trimmed);
                return DatasheetType.INTEGER;
            } catch (NumberFormatException ignored) {
            }
        }
        if (DECIMAL_LITERAL.matcher(trimmed).matches()) {
            return DatasheetType.DECIMAL;
        }
        if (DatasheetTypeService.parseUuidOrNull(trimmed) != null) {
            return DatasheetType.UUID;
        }
        if (trimmed.length() == 10 && trimmed.charAt(4) == '-' && trimmed.charAt(7) == '-') {
            try {
                LocalDate.parse(trimmed);
                return DatasheetType.DATE;
            } catch (Exception ignored) {
            }
        }
        if (trimmed.contains("T") && trimmed.length() >= 19) {
            try {
                Instant.parse(trimmed);
                return DatasheetType.TIMESTAMP;
            } catch (Exception ignored) {
                try {
                    LocalDateTime.parse(trimmed);
                    return DatasheetType.TIMESTAMP;
                } catch (Exception ignored2) {
                }
            }
        }
        if (trimmed.contains("\n") || trimmed.length() > 255) {
            return DatasheetType.TEXT;
        }
        return DatasheetType.STRING;
    }

    private static DatasheetType inferColumnTypeFromValues(String colName, List<Map<String, Object>> rows) {
        DatasheetType detected = null;
        for (Map<String, Object> row : rows) {
            Object val = row.get(colName);
            if (val == null) {
                continue;
            }
            DatasheetType sample;
            if (val instanceof Boolean) {
                sample = DatasheetType.BOOLEAN;
            } else if (val instanceof Integer || val instanceof Long) {
                sample = DatasheetType.INTEGER;
            } else if (val instanceof Number) {
                sample = DatasheetType.DECIMAL;
            } else if (val instanceof UUID || (val instanceof String s && DatasheetTypeService.parseUuidOrNull(s) != null)) {
                sample = DatasheetType.UUID;
            } else if (val instanceof String s) {
                String trimmed = s.trim();
                if (trimmed.length() == 10 && trimmed.charAt(4) == '-' && trimmed.charAt(7) == '-') {
                    sample = isValidLocalDate(trimmed) ? DatasheetType.DATE : DatasheetType.STRING;
                } else if (trimmed.contains("T") && trimmed.length() >= 19 && isValidTimestamp(trimmed)) {
                    sample = DatasheetType.TIMESTAMP;
                } else if (s.contains("\n") || s.length() > 255) {
                    sample = DatasheetType.TEXT;
                } else {
                    sample = DatasheetType.STRING;
                }
            } else {
                sample = DatasheetType.STRING;
            }
            detected = mergeTypes(detected, sample);
            if (detected == DatasheetType.TEXT) {
                break;
            }
        }
        return detected == null ? DatasheetType.STRING : detected;
    }

    private static DatasheetType mergeTypes(DatasheetType current, DatasheetType sample) {
        if (current == null) {
            return sample;
        }
        if (current == sample) {
            return current;
        }
        if ((current == DatasheetType.INTEGER && sample == DatasheetType.DECIMAL)
                || (current == DatasheetType.DECIMAL && sample == DatasheetType.INTEGER)) {
            return DatasheetType.DECIMAL;
        }
        if ((current == DatasheetType.STRING && sample == DatasheetType.TEXT)
                || (current == DatasheetType.TEXT && sample == DatasheetType.STRING)) {
            return DatasheetType.TEXT;
        }
        if (current == DatasheetType.TEXT || sample == DatasheetType.TEXT) {
            return DatasheetType.TEXT;
        }
        return DatasheetType.STRING;
    }

    private static Object parseCsvCell(String raw, DatasheetType targetType) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return switch (targetType) {
            case INTEGER -> Long.parseLong(trimmed);
            case DECIMAL -> new BigDecimal(trimmed);
            case BOOLEAN -> Boolean.parseBoolean(trimmed);
            case UUID -> {
                UUID u = DatasheetTypeService.parseUuidOrNull(trimmed);
                yield u == null ? raw : u.toString();
            }
            default -> raw;
        };
    }

    private static Object coerceValue(DatasheetType type, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String s && s.isBlank()) {
            return null;
        }
        if (type == null) {
            return value;
        }
        String s = String.valueOf(value).trim();
        return switch (type) {
            case INTEGER -> switch (value) {
                case Long l -> l;
                case Integer i -> i.longValue();
                case BigDecimal bd -> bd.stripTrailingZeros().scale() <= 0 ? bd.longValueExact() : bd;
                case Number n -> {
                    BigDecimal bd = BigDecimal.valueOf(n.doubleValue());
                    yield bd.stripTrailingZeros().scale() <= 0 ? bd.longValueExact() : bd;
                }
                default -> {
                    try {
                        yield Long.parseLong(s);
                    } catch (NumberFormatException e) {
                        try {
                            yield new BigDecimal(s);
                        } catch (NumberFormatException e2) {
                            throw new IllegalArgumentException("Invalid integer value: '" + s + "'", e2);
                        }
                    }
                }
            };
            case DECIMAL -> {
                if (value instanceof BigDecimal bd) {
                    yield bd;
                }
                try {
                    yield new BigDecimal(s);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid decimal value: '" + s + "'", e);
                }
            }
            case BOOLEAN -> (value instanceof Boolean b) ? b : parseStrictBoolean(s);
            case UUID -> {
                UUID norm = DatasheetTypeService.parseUuidOrNull(s);
                if (norm == null) {
                    throw new IllegalArgumentException("Invalid UUID value: '" + s + "'");
                }
                yield norm.toString();
            }
            case DATE -> {
                if (value instanceof LocalDate ld) {
                    yield ld;
                }
                try {
                    yield LocalDate.parse(s);
                } catch (Exception e) {
                    throw new IllegalArgumentException("Invalid date value (expected YYYY-MM-DD): '" + s + "'", e);
                }
            }
            case TIMESTAMP -> {
                if (value instanceof LocalDateTime ldt) {
                    yield ldt;
                }
                if (value instanceof Instant inst) {
                    yield LocalDateTime.ofInstant(inst, ZoneId.systemDefault());
                }
                try {
                    yield LocalDateTime.parse(s);
                } catch (Exception e) {
                    try {
                        Instant inst = Instant.parse(s);
                        yield LocalDateTime.ofInstant(inst, ZoneId.systemDefault());
                    } catch (Exception e2) {
                        throw new IllegalArgumentException("Invalid timestamp value (expected ISO-8601): '" + s + "'", e2);
                    }
                }
            }
            default -> value;
        };
    }

    private static boolean parseStrictBoolean(String s) {
        if ("true".equalsIgnoreCase(s)) return true;
        if ("false".equalsIgnoreCase(s)) return false;
        throw new IllegalArgumentException("Invalid boolean value: " + s);
    }

    private static String formatValueForCsv(Object val) {
        if (val == null) {
            return "";
        }
        if (val instanceof BigDecimal bd) {
            return bd.toPlainString();
        }
        return String.valueOf(val);
    }

    // ==================== Utility Helpers ====================

    private ReentrantReadWriteLock lockFor(Path path) {
        return fileLocks.computeIfAbsent(path.toAbsolutePath().normalize(), ignored -> new ReentrantReadWriteLock());
    }

    private Path requireExistingFile(FileDatasourceConfig cfg) {
        Path path = catalog.resolveFilePath(cfg);
        if (!Files.exists(path) || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException(
                    "File not found for datasource '" + cfg.fullDatasourceId() + "': " + path);
        }
        return path;
    }

    private void assertWritable(FileDatasourceConfig cfg) {
        if (cfg.readOnly()) {
            throw new SecurityException("File datasource '" + cfg.fullDatasourceId() + "' is read-only");
        }
        Path path = catalog.resolveFilePath(cfg);
        if (Files.exists(path) && !Files.isWritable(path)) {
            throw new SecurityException("Underlying file for '" + cfg.fullDatasourceId() + "' is not writable: " + path);
        }
    }

    private static Sheet resolveSheet(Workbook wb, String requestedTable, String dsLabel) {
        if (requestedTable == null || requestedTable.isBlank()) {
            if (wb.getNumberOfSheets() == 0) {
                throw new IllegalArgumentException("Workbook has no sheets: " + dsLabel);
            }
            return wb.getSheetAt(0);
        }
        String trimmed = requestedTable.trim();
        Sheet exact = wb.getSheet(trimmed);
        if (exact != null) {
            return exact;
        }
        for (int i = 0; i < wb.getNumberOfSheets(); i++) {
            String name = wb.getSheetName(i);
            if (name.equalsIgnoreCase(trimmed)) {
                return wb.getSheetAt(i);
            }
        }
        throw new IllegalArgumentException("Unknown sheet '" + requestedTable + "' in Excel datasource '" + dsLabel + "'");
    }

    private static String coerceTxtLine(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("Text file 'line' values cannot contain newline characters");
        }
        return text;
    }

    private static boolean isUnsupportedFileExtension(String lowerFileName) {
        return !lowerFileName.endsWith(".csv")
                && !lowerFileName.endsWith(".txt")
                && !lowerFileName.endsWith(".xls")
                && !lowerFileName.endsWith(".xlsx")
                && !lowerFileName.endsWith(".xlsm");
    }

    private static String resolveSingleTableName(FileDatasourceConfig cfg, Path path, String fallbackName) {
        if (cfg.tableName() != null && !cfg.tableName().isBlank()) {
            return cfg.tableName();
        }
        String fileName = path.getFileName() == null ? fallbackName : path.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        return stem.isBlank() ? "data" : stem;
    }

    private static int findRowIndex(LoadedTable loaded, String primaryKey) {
        if (primaryKey == null) {
            return -1;
        }
        if (loaded.primaryKeyColumn() == null) {
            try {
                int oneBased = Integer.parseInt(primaryKey.trim());
                int zeroBased = oneBased - 1;
                return (zeroBased >= 0 && zeroBased < loaded.rows().size()) ? zeroBased : -1;
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        for (int i = 0; i < loaded.rows().size(); i++) {
            Object val = loaded.rows().get(i).get(loaded.primaryKeyColumn());
            if (val != null && primaryKey.equals(String.valueOf(val))) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> normalizeHeaders(String[] rawHeaders, int width) {
        List<String> out = new ArrayList<>(width);
        Set<String> usedLower = new HashSet<>();
        for (int i = 0; i < width; i++) {
            String raw = i < rawHeaders.length && rawHeaders[i] != null ? rawHeaders[i].trim() : "";
            String base = raw.isEmpty() ? ("column_" + (i + 1)) : raw;
            String candidate = base;
            int suffix = 2;
            while (!usedLower.add(candidate.toLowerCase(Locale.ROOT))) {
                candidate = base + "_" + suffix++;
            }
            out.add(candidate);
        }
        return out;
    }

    private static List<String> sequentialHeaders(int width) {
        List<String> out = new ArrayList<>(width);
        for (int i = 0; i < width; i++) {
            out.add("col_" + (i + 1));
        }
        return out;
    }

    private static boolean isBlankCsvRecord(String[] rec) {
        for (String cell : rec) {
            if (cell != null && !cell.isBlank()) {
                return false;
            }
        }
        return true;
    }

    private static String stripBom(String s) {
        return (!s.isEmpty() && s.charAt(0) == '\uFEFF') ? s.substring(1) : s;
    }

    private static String emptyToNull(String s) {
        return (s == null || s.isEmpty()) ? null : s;
    }

    private static boolean isValidLocalDate(String s) {
        try {
            LocalDate.parse(s);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isValidTimestamp(String s) {
        try {
            Instant.parse(s);
            return true;
        } catch (Exception e) {
            try {
                LocalDateTime.parse(s);
                return true;
            } catch (Exception e2) {
                return false;
            }
        }
    }

    private static String findCaseInsensitive(List<String> cols, String target) {
        if (target == null) {
            return null;
        }
        for (String col : cols) {
            if (col.equalsIgnoreCase(target.trim())) {
                return col;
            }
        }
        return null;
    }
}
