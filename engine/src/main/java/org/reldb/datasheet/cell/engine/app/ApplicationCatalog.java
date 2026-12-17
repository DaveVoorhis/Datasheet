package org.reldb.datasheet.cell.engine.app;

import lombok.extern.slf4j.Slf4j;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of {@link ApplicationDefinition} entries.
 */
@Slf4j
public class ApplicationCatalog {

    private final Map<String, ApplicationDefinition> applications = new ConcurrentHashMap<>();

    public synchronized ApplicationDefinition register(ApplicationDefinition app) {
        if (app == null) {
            throw new IllegalArgumentException("Application definition must not be null");
        }
        findKeyIgnoreCase(app.id())
                .filter(existingKey -> !existingKey.equals(app.id()))
                .ifPresent(applications::remove);
        applications.put(app.id(), app);
        log.debug("Registered application '{}' (homeForm='{}', {} explicit forms, {} explicit reports)",
                app.id(), app.homeFormId(), app.formIds().size(), app.reportIds().size());
        return app;
    }

    public synchronized boolean unregister(String appId) {
        Optional<String> existingKey = findKeyIgnoreCase(appId);
        return existingKey.isPresent() && applications.remove(existingKey.get()) != null;
    }

    public boolean contains(String appId) {
        return findKeyIgnoreCase(appId).isPresent();
    }

    public Optional<ApplicationDefinition> find(String appId) {
        return findKeyIgnoreCase(appId).map(applications::get);
    }

    public ApplicationDefinition get(String appId) {
        return find(appId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown application: " + appId));
    }

    public List<ApplicationDefinition> listApplications() {
        return applications.values().stream()
                .sorted(Comparator.comparing(ApplicationDefinition::id, String.CASE_INSENSITIVE_ORDER))
                .toList();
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

    public synchronized void clear() {
        applications.clear();
    }

    private Optional<String> findKeyIgnoreCase(String rawId) {
        String normalized = ApplicationDefinition.normalizeId(rawId);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        if (applications.containsKey(normalized)) {
            return Optional.of(normalized);
        }
        return applications.keySet().stream()
                .filter(k -> k.equalsIgnoreCase(normalized))
                .findFirst();
    }
}
