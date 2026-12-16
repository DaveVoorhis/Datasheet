package org.reldb.datasheet.cell.engine.form;

import lombok.extern.slf4j.Slf4j;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of predefined {@link FormDefinition} entries.
 */
@Slf4j
public class FormCatalog {

    private final Map<String, FormDefinition> forms = new ConcurrentHashMap<>();

    public synchronized FormDefinition register(FormDefinition form) {
        if (form == null) {
            throw new IllegalArgumentException("Form definition must not be null");
        }
        findKeyIgnoreCase(form.id())
                .filter(existingKey -> !existingKey.equals(form.id()))
                .ifPresent(forms::remove);
        forms.put(form.id(), form);
        log.debug("Registered form '{}' ({}x{}, {} cells)",
                form.id(), form.rowCount(), form.columnCount(), form.populatedCells().size());
        return form;
    }

    public synchronized boolean unregister(String formId) {
        Optional<String> existingKey = findKeyIgnoreCase(formId);
        return existingKey.isPresent() && forms.remove(existingKey.get()) != null;
    }

    public boolean contains(String formId) {
        return findKeyIgnoreCase(formId).isPresent();
    }

    public Optional<FormDefinition> find(String formId) {
        return findKeyIgnoreCase(formId).map(forms::get);
    }

    public FormDefinition get(String formId) {
        return find(formId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown form: " + formId));
    }

    public List<FormDefinition> listForms() {
        return forms.values().stream()
                .sorted(Comparator.comparing(FormDefinition::id, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public List<FormDefinition> findFormsReferencing(String targetFormId) {
        String normalized = FormDefinition.normalizeId(targetFormId);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return listForms().stream()
                .filter(f -> f.referencedSubformIds().stream().anyMatch(ref -> ref.equalsIgnoreCase(normalized)))
                .toList();
    }

    public synchronized void clear() {
        forms.clear();
    }

    private Optional<String> findKeyIgnoreCase(String rawId) {
        String normalized = FormDefinition.normalizeId(rawId);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        if (forms.containsKey(normalized)) {
            return Optional.of(normalized);
        }
        return forms.keySet().stream()
                .filter(k -> k.equalsIgnoreCase(normalized))
                .findFirst();
    }
}
