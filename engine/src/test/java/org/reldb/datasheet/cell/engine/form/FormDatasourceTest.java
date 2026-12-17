package org.reldb.datasheet.cell.engine.form;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.FormGridDataProvider;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormDatasourceTest {

    @Test
    void generatesAndManipulatesFormsThroughFormsCatalogAndPerFormDatasources() throws Exception {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);
        FormGridDataProvider provider = new FormGridDataProvider(service);

        DataProviderRegistry registry = new DataProviderRegistry();
        registry.register(provider);

        GridDataProvider resolvedCatalog = registry.resolve("forms");
        assertEquals("FORM", resolvedCatalog.sourceKind());
        assertEquals("forms", resolvedCatalog.canonicalizeDatasourceId("FORMS"));
        assertEquals(List.of("Forms", "Form_Columns", "Form_Rows", "Form_Cells"), resolvedCatalog.listTables("forms"));

        // Inspect schemas including FK relationships
        TableMetadata formsMeta = resolvedCatalog.inspectTable("forms", "Forms");
        assertTrue(formsMeta.findColumn("allowFilter").isPresent());
        assertTrue(formsMeta.findColumn("allowSort").isPresent());
        TableMetadata cellsMeta = resolvedCatalog.inspectTable("forms", "Form_Cells");
        assertTrue(cellsMeta.findColumn("widgetType").isPresent());
        assertTrue(cellsMeta.findColumn("subformId").isPresent());
        assertEquals(2, cellsMeta.foreignKeys().size());

        // 1. Create a predefined subform via 'forms / Forms'
        Map<String, Object> subformInserted = resolvedCatalog.insertRow("forms", "Forms", Map.of(
                "id", "contact-panel",
                "title", "Contact Info",
                "rowCount", 1,
                "columnCount", 2), null);
        assertEquals("contact-panel", subformInserted.get("id"));
        assertEquals(1, subformInserted.get("rowCount"));
        assertEquals(2, subformInserted.get("columnCount"));

        // Populate cells of the subform via 'form:contact-panel' datasource
        GridDataProvider contactProvider = registry.resolve("form:contact-panel");
        assertEquals("form:contact-panel", contactProvider.canonicalizeDatasourceId("FORM:CONTACT-PANEL"));
        assertEquals(List.of("Form", "Columns", "Rows", "Cells"), contactProvider.listTables("form:contact-panel"));

        contactProvider.insertRow("form:contact-panel", "Cells", Map.of(
                "rowIndex", 0,
                "columnIndex", 0,
                "contentKind", "WIDGET",
                "widgetType", "TEXT_INPUT",
                "fieldName", "email",
                "label", "Email",
                "required", true,
                "validation", Map.of("customType", "EMAIL")), null);
        contactProvider.insertRow("form:contact-panel", "Cells", Map.of(
                "rowIndex", 0,
                "columnIndex", 1,
                "contentKind", "WIDGET",
                "widgetType", "TEXT_INPUT",
                "fieldName", "phone",
                "label", "Phone"), null);

        // Resize column 0 on 'form:contact-panel / Columns'
        int updatedCols = contactProvider.updateRow("form:contact-panel", "Columns", "0", Map.of(
                "width", 260,
                "unit", "PX",
                "minWidth", 140,
                "maxWidth", 420,
                "resizable", true), null, null);
        assertEquals(1, updatedCols);

        // 2. Generate main form programmatically via 'forms' datasource
        resolvedCatalog.insertRow("forms", "Forms", Map.of(
                "id", "customer-profile",
                "title", "Customer Profile",
                "datasourceId", "crm",
                "tableName", "Customers",
                "rowCount", 2,
                "columnCount", 2), null);

        // Add a 3rd row via Form_Rows
        resolvedCatalog.insertRow("forms", "Form_Rows", Map.of(
                "formId", "customer-profile",
                "rowIndex", 2,
                "height", 56,
                "unit", "PX",
                "resizable", true), null);

        // Resize row 0 via Form_Rows
        resolvedCatalog.updateRow("forms", "Form_Rows", "customer-profile:0", Map.of(
                "height", 48,
                "unit", "PX"), null, null);

        // Place header label, select widget, and predefined subform via Form_Cells
        resolvedCatalog.insertRow("forms", "Form_Cells", Map.of(
                "formId", "customer-profile",
                "rowIndex", 0,
                "columnIndex", 0,
                "colSpan", 2,
                "widgetType", "LABEL",
                "label", "Customer Profile"), null);

        Map<String, Object> statusCell = new LinkedHashMap<>();
        statusCell.put("formId", "customer-profile");
        statusCell.put("rowIndex", 1);
        statusCell.put("columnIndex", 0);
        statusCell.put("widgetType", "SELECT");
        statusCell.put("fieldName", "tier");
        statusCell.put("label", "Tier");
        statusCell.put("options", List.of(
                Map.of("value", "GOLD", "label", "Gold"),
                Map.of("value", "SILVER", "label", "Silver")));
        resolvedCatalog.insertRow("forms", "Form_Cells", statusCell, null);

        resolvedCatalog.insertRow("forms", "Form_Cells", Map.of(
                "formId", "customer-profile",
                "rowIndex", 2,
                "columnIndex", 0,
                "colSpan", 2,
                "contentKind", "SUBFORM",
                "subformId", "contact-panel",
                "subformDisplayMode", "TABULAR",
                "subformFieldMappings", Map.of("id", "customer_id")), null);

        var sfCellOpt = resolvedCatalog.findByPrimaryKey("forms", "Form_Cells", "customer-profile:2:0");
        assertTrue(sfCellOpt.isPresent());
        assertEquals("TABULAR", sfCellOpt.get().get("subformDisplayMode"));
        assertTrue(service.getForm("customer-profile").getCell(2, 0).subform().isTabular());

        // Verify full grid including empty cell (1,1) when includeEmpty=true
        QueryResult fullGrid = contactProvider.listRows(
                "form:customer-profile", "Cells", Map.of("includeEmpty", "true"),
                50, 0, null, null, null, null, null, true);
        assertEquals(4, fullGrid.getRows().size());
        assertTrue(fullGrid.getRows().stream().anyMatch(r ->
                Integer.valueOf(1).equals(r.get("rowIndex"))
                        && Integer.valueOf(1).equals(r.get("columnIndex"))
                        && "EMPTY".equals(r.get("contentKind"))));

        // Move cell (1,0) -> (1,1) via updateRow
        contactProvider.updateRow("form:customer-profile", "Cells", "1:0", Map.of(
                "rowIndex", 1,
                "columnIndex", 1,
                "required", true), null, null);
        assertTrue(contactProvider.findByPrimaryKey("form:customer-profile", "Cells", "1:0").isEmpty());
        var movedCellOpt = contactProvider.findByPrimaryKey("form:customer-profile", "Cells", "1:1");
        assertTrue(movedCellOpt.isPresent());
        assertEquals(true, movedCellOpt.get().get("required"));

        // Clear a cell via deleteRow -> returns to empty
        assertEquals(1, resolvedCatalog.deleteRow("forms", "Form_Cells", "customer-profile:1:1", null));
        assertTrue(resolvedCatalog.findByPrimaryKey("forms", "Form_Cells", "customer-profile:1:1").isEmpty());
        assertEquals(FormCellContentKind.EMPTY, service.getForm("customer-profile").getCell(1, 1).contentKind());

        // Referential integrity: cannot delete contact-panel while customer-profile embeds it
        assertThrows(IllegalStateException.class, () ->
                resolvedCatalog.deleteRow("forms", "Forms", "contact-panel", null));

        // Delete parent, then subform succeeds
        assertEquals(1, resolvedCatalog.deleteRow("forms", "Forms", "customer-profile", null));
        assertEquals(1, resolvedCatalog.deleteRow("forms", "Forms", "contact-panel", null));
        assertFalse(registry.resolve("forms").supportsDatasource("form:contact-panel"));
    }

    @Test
    void supportsFilteringSortingPaginationAndFullDefinitionJsonImport() {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);
        FormGridDataProvider provider = new FormGridDataProvider(service);

        for (int i = 1; i <= 5; i++) {
            provider.insertRow("forms", "Forms", Map.of(
                    "id", "form-" + i,
                    "title", "Generated Form " + i,
                    "rowCount", i,
                    "columnCount", 2), null);
        }

        // Filter & sort
        QueryResult filtered = provider.listRows(
                "forms", "Forms", Map.of(), 10, 0, null, "rowCount", "DESC", "Generated Form", "title", true);
        assertEquals(5, filtered.getRows().size());
        assertEquals("form-5", filtered.getRows().getFirst().get("id"));
        assertEquals(5L, filtered.getPageInfo().totalCount());

        // Cursor pagination
        QueryResult page1 = provider.listRows(
                "forms", "Forms", Map.of(), 2, 0, null, "id", "ASC", null, null, true);
        assertEquals(2, page1.getRows().size());
        assertTrue(page1.getPageInfo().hasMore());
        QueryResult page2 = provider.listRows(
                "forms", "Forms", Map.of(), 2, 0, page1.getPageInfo().nextCursor(), "id", "ASC", null, null, true);
        assertEquals(2, page2.getRows().size());
        assertEquals("form-3", page2.getRows().getFirst().get("id"));

        // Full FormDefinition JSON insert via Forms.definition
        FormDefinition blueprint = new FormDefinition(
                "from-json",
                "From JSON Blueprint",
                null, null, null, false,
                List.of(FormColumn.px(120), FormColumn.fr(1)),
                List.of(FormRow.px(36)),
                List.of(
                        FormCell.widget(0, 0, FormWidget.label("SKU")),
                        FormCell.widget(0, 1, FormWidget.textInput("sku", null))
                ),
                Map.of());
        provider.insertRow("forms", "Forms", Map.of(
                "id", "from-json",
                "definition", blueprint), null);
        assertEquals("SKU", service.getForm("from-json").getCell(0, 0).widget().label());
        assertEquals("sku", service.getForm("from-json").getCell(0, 1).widget().fieldName());

        // Header metadata + per-cell lookup round-trip via relational Forms / Form_Cells tables
        provider.insertRow("forms", "Forms", Map.of(
                "id", "rel-meta",
                "title", "Relational Metadata Form",
                "datasourceId", "views",
                "tableName", "active-stock",
                "rows", List.of(
                        Map.of("unit", "AUTO"),
                        Map.of("unit", "AUTO"),
                        Map.of("unit", "AUTO")),
                "viewParameters", Map.of("warehouse", "WH-1"),
                "writeTargets", List.of(Map.of(
                        "datasourceId", "inventory",
                        "tableName", "Inventory",
                        "primaryKeyField", "id",
                        "primaryKeyColumn", "id")),
                "codeBehind", Map.of(
                        "enabled", true,
                        "pluginName", "InventoryFormCodeBehindPlugin",
                        "runtime", "jvm-inprocess")), null);

        provider.insertRow("forms", "Form_Cells", Map.of(
                "formId", "rel-meta",
                "rowIndex", 0,
                "columnIndex", 0,
                "contentKind", "WIDGET",
                "widgetType", "TEXT_INPUT",
                "fieldName", "priority",
                "label", "Priority",
                "lookup", Map.of(
                        "sourceType", "STATIC",
                        "allowCustomValue", true,
                        "staticOptions", List.of(Map.of("value", "HIGH", "label", "High Priority")))), null);

        FormDefinition relForm = service.getForm("rel-meta");
        assertEquals("WH-1", relForm.viewParameters().get("warehouse"));
        assertEquals(1, relForm.writeTargets().size());
        assertEquals("Inventory", relForm.writeTargets().getFirst().tableName());
        assertEquals("InventoryFormCodeBehindPlugin", relForm.codeBehind().pluginName());
        org.junit.jupiter.api.Assertions.assertNotNull(relForm.getCell(0, 0).widget().lookup());
        assertEquals("STATIC", relForm.getCell(0, 0).widget().lookup().sourceType());
        assertTrue(relForm.getCell(0, 0).widget().lookup().isAllowCustomValue());

        var headerRow = provider.findByPrimaryKey("forms", "Forms", "rel-meta").orElseThrow();
        assertInstanceOf(Map.class, headerRow.get("viewParameters"));
        assertInstanceOf(List.class, headerRow.get("writeTargets"));
        assertTrue(headerRow.get("codeBehind") instanceof FormCodeBehindConfig cb
                && "InventoryFormCodeBehindPlugin".equals(cb.pluginName()));

        // Master-detail subform restriction columns persisted in Forms / Form_Cells / form:<id>.Cells
        provider.insertRow("forms", "Forms", Map.of(
                "id", "subform-child-rel",
                "title", "Child Subform Rel"), null);
        provider.insertRow("forms", "Form_Cells", Map.of(
                "formId", "rel-meta",
                "rowIndex", 1,
                "columnIndex", 0,
                "contentKind", "SUBFORM",
                "subformId", "subform-child-rel",
                "subformDisplayMode", "TABULAR",
                "subformLinkMode", "FOREIGN_KEY",
                "subformForeignKeyName", "fk_order_items",
                "subformFieldMappings", Map.of("id", "order_id")), null);
        provider.insertRow("forms", "Form_Cells", Map.of(
                "formId", "rel-meta",
                "rowIndex", 2,
                "columnIndex", 0,
                "contentKind", "SUBFORM",
                "subformId", "subform-child-rel",
                "subformDisplayMode", "TABULAR",
                "subformLinkMode", "PREDICATE",
                "subformPredicate", "order_id == $parent.id && quantity >= 2"), null);

        FormDefinition withSubforms = service.getForm("rel-meta");
        assertEquals("FOREIGN_KEY", withSubforms.getCell(1, 0).subform().linkMode());
        assertEquals("fk_order_items", withSubforms.getCell(1, 0).subform().foreignKeyName());
        assertEquals("PREDICATE", withSubforms.getCell(2, 0).subform().linkMode());
        assertEquals("order_id == $parent.id && quantity >= 2", withSubforms.getCell(2, 0).subform().predicate());

        QueryResult perFormCells = provider.listRows(
                "form:rel-meta", "Cells", Map.of(), 10, 0, null, null, null, null, null, false);
        assertEquals(3, perFormCells.getRows().size());
        var fkRow = perFormCells.getRows().stream()
                .filter(r -> Integer.valueOf(1).equals(r.get("rowIndex"))).findFirst().orElseThrow();
        var predRow = perFormCells.getRows().stream()
                .filter(r -> Integer.valueOf(2).equals(r.get("rowIndex"))).findFirst().orElseThrow();
        assertEquals("FOREIGN_KEY", fkRow.get("subformLinkMode"));
        assertEquals("fk_order_items", fkRow.get("subformForeignKeyName"));
        assertEquals("PREDICATE", predRow.get("subformLinkMode"));
        assertEquals("order_id == $parent.id && quantity >= 2", predRow.get("subformPredicate"));
    }
}
