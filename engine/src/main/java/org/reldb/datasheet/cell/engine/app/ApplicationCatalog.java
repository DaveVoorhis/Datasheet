package org.reldb.datasheet.cell.engine.app;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.util.AbstractNamedCatalog;

import java.util.List;

/**
 * Thread-safe catalog of {@link ApplicationDefinition} entries.
 */
@Slf4j
public class ApplicationCatalog extends AbstractNamedCatalog<ApplicationDefinition> {

    @Override
    protected String idOf(ApplicationDefinition item) {
        return item.id();
    }

    @Override
    protected String normalizeRawId(String rawId) {
        return ApplicationDefinition.normalizeId(rawId);
    }

    @Override
    protected String entityLabel() {
        return "application";
    }

    @Override
    public ApplicationDefinition register(ApplicationDefinition app) {
        if (app == null) {
            throw new IllegalArgumentException("Application definition must not be null");
        }
        ApplicationDefinition saved = super.register(app);
        log.debug("Registered application '{}' (homeForm='{}', {} explicit forms, {} explicit reports)",
                saved.id(), saved.homeFormId(), saved.formIds().size(), saved.reportIds().size());
        return saved;
    }

    public List<ApplicationDefinition> listApplications() {
        return listAll();
    }

    public List<ApplicationDefinition> findByHomeForm(String formId) {
        if (formId == null || formId.isBlank()) {
            return List.of();
        }
        String needle = formId.trim();
        return listApplications().stream()
                .filter(a -> a.homeFormId().equalsIgnoreCase(needle))
                .toList();
    }
}
