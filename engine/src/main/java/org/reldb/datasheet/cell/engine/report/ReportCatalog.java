package org.reldb.datasheet.cell.engine.report;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.util.AbstractNamedCatalog;

import java.util.List;

/**
 * Thread-safe catalog of {@link ReportDefinition} entries.
 */
@Slf4j
public class ReportCatalog extends AbstractNamedCatalog<ReportDefinition> {

    @Override
    protected String idOf(ReportDefinition item) {
        return item.id();
    }

    @Override
    protected String normalizeRawId(String rawId) {
        return ReportDefinition.normalizeId(rawId);
    }

    @Override
    protected String entityLabel() {
        return "report";
    }

    @Override
    public ReportDefinition register(ReportDefinition report) {
        if (report == null) {
            throw new IllegalArgumentException("Report definition must not be null");
        }
        ReportDefinition saved = super.register(report);
        log.debug("Registered report '{}' (target={}.{}, {} columns, {} breakpoints, {} sections, {} charts)",
                saved.id(), saved.datasourceId(), saved.tableName(),
                saved.columns().size(), saved.breakpoints().size(),
                saved.sections().size(), saved.charts().size());
        return saved;
    }

    public List<ReportDefinition> listReports() {
        return listAll();
    }
}
