package org.reldb.datasheet.cell.engine.form;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.util.AbstractNamedCatalog;

import java.util.List;

/**
 * Thread-safe catalog of predefined {@link FormDefinition} entries.
 */
@Slf4j
public class FormCatalog extends AbstractNamedCatalog<FormDefinition> {

    @Override
    protected String idOf(FormDefinition item) {
        return item.id();
    }

    @Override
    protected String normalizeRawId(String rawId) {
        return FormDefinition.normalizeId(rawId);
    }

    @Override
    protected String entityLabel() {
        return "form";
    }

    @Override
    public FormDefinition register(FormDefinition form) {
        if (form == null) {
            throw new IllegalArgumentException("Form definition must not be null");
        }
        FormDefinition saved = super.register(form);
        log.debug("Registered form '{}' ({}x{}, {} cells)",
                saved.id(), saved.rowCount(), saved.columnCount(), saved.populatedCells().size());
        return saved;
    }

    public List<FormDefinition> listForms() {
        return listAll();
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
}
