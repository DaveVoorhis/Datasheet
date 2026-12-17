package org.reldb.datasheet.cell.engine.report;

import lombok.extern.slf4j.Slf4j;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of {@link ReportDefinition} entries.
 */
@Slf4j
public class ReportCatalog {

    private final Map<String, ReportDefinition> reports = new ConcurrentHashMap<>();

    public synchronized ReportDefinition register(ReportDefinition report) {
        if (report == null) {
            throw new IllegalArgumentException("Report definition must not be null");
        }
        findKeyIgnoreCase(report.id())
                .filter(existingKey -> !existingKey.equals(report.id()))
                .ifPresent(reports::remove);
        reports.put(report.id(), report);
        log.debug("Registered report '{}' (target={}.{}, {} columns, {} breakpoints, {} sections, {} charts)",
                report.id(), report.datasourceId(), report.tableName(),
                report.columns().size(), report.breakpoints().size(),
                report.sections().size(), report.charts().size());
        return report;
    }

    public synchronized boolean unregister(String reportId) {
        Optional<String> existingKey = findKeyIgnoreCase(reportId);
        return existingKey.isPresent() && reports.remove(existingKey.get()) != null;
    }

    public boolean contains(String reportId) {
        return findKeyIgnoreCase(reportId).isPresent();
    }

    public Optional<ReportDefinition> find(String reportId) {
        return findKeyIgnoreCase(reportId).map(reports::get);
    }

    public ReportDefinition get(String reportId) {
        return find(reportId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown report: " + reportId));
    }

    public List<ReportDefinition> listReports() {
        return reports.values().stream()
                .sorted(Comparator.comparing(ReportDefinition::id, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public synchronized void clear() {
        reports.clear();
    }

    private Optional<String> findKeyIgnoreCase(String rawId) {
        String normalized = ReportDefinition.normalizeId(rawId);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        if (reports.containsKey(normalized)) {
            return Optional.of(normalized);
        }
        return reports.keySet().stream()
                .filter(k -> k.equalsIgnoreCase(normalized))
                .findFirst();
    }
}
