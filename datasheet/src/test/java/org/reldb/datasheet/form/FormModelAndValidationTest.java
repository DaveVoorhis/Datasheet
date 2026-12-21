package org.reldb.datasheet.form;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormModelAndValidationTest {

    @Test
    void buildsGridFormWithResizeableTracksWidgetsSubformAndEmptyCells() throws Exception {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);

        // Predefine an address subform
        FormDefinition addressForm = new FormDefinition(
                "address-subform",
                "Shipping Address",
                "Reusable address block",
                "inventory",
                "Addresses",
                false,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, 1, 2, FormWidget.textInput("street", "Street")),
                        FormCell.widget(1, 0, FormWidget.textInput("city", "City")),
                        FormCell.widget(1, 1, FormWidget.textInput("postalCode", "Postal Code"))
                ),
                Map.of("gapPx", 8));
        service.saveForm(addressForm);

        // Build main form referencing the predefined subform, multiple widgets, and leaving empty cells
        FormDefinition orderForm = new FormDefinition(
                "order-entry",
                "Order Entry",
                "Create or edit customer orders",
                "inventory",
                "Orders",
                false,
                List.of(
                        FormColumn.px(180).withBounds(120.0, 320.0).withLabel("Left"),
                        FormColumn.fr(2).withLabel("Main"),
                        FormColumn.percent(25).withResizable(false).withLabel("Sidebar")
                ),
                List.of(
                        FormRow.px(44).withBounds(32.0, 96.0).withLabel("Header"),
                        FormRow.fr(1),
                        FormRow.percent(40),
                        FormRow.px(48).withResizable(false)
                ),
                List.of(
                        FormCell.widget(0, 0, 1, 3, FormWidget.label("Order Details")),
                        FormCell.widget(1, 0, FormWidget.uuidInput("id", "Order ID", true)),
                        FormCell.widget(1, 1, FormWidget.select("status", "Status", List.of(
                                FormWidgetOption.of("DRAFT", "Draft"),
                                FormWidgetOption.of("CONFIRMED", "Confirmed")))),
                        // (1, 2) intentionally left empty
                        FormCell.subform(2, 0, 1, 2, SubformRef.of("address-subform", Map.of("id", "order_id"))),
                        FormCell.widget(2, 2, FormWidget.checkbox("expedited", "Expedited")),
                        FormCell.widget(3, 2, FormWidget.button("Save Order", "SUBMIT"))
                ),
                Map.of("paddingPx", 12));
        FormDefinition saved = service.saveForm(orderForm);

        assertEquals(4, saved.rowCount());
        assertEquals(3, saved.columnCount());
        assertTrue(saved.isFilterAllowed());
        assertTrue(saved.isSortAllowed());
        FormDefinition noFilterSort = new FormDefinition(
                "locked-ops", "Locked", null, "inventory", "Orders", false, false, false,
                saved.columns(), saved.rows(), List.of(), Map.of());
        assertFalse(noFilterSort.isFilterAllowed());
        assertFalse(noFilterSort.isSortAllowed());
        assertEquals(FormCellContentKind.EMPTY, saved.getCell(1, 2).contentKind());
        assertEquals(FormCellContentKind.EMPTY, saved.getCell(3, 0).contentKind());
        assertEquals(FormCellContentKind.WIDGET, saved.getCell(0, 0).contentKind());
        assertEquals(FormCellContentKind.SUBFORM, saved.getCell(2, 0).contentKind());
        FormAlignment align = FormAlignment.of(FormAlignment.Horizontal.CENTER, FormAlignment.Vertical.MIDDLE);
        assertEquals(FormAlignment.Horizontal.CENTER, align.horizontal());
        assertEquals("address-subform", saved.getCell(2, 0).subform().formId());
        Optional<FormCell> occupyingOpt = saved.findOccupyingCell(2, 1);
        assertTrue(occupyingOpt.isPresent());
        FormCell occupying = occupyingOpt.get();
        assertEquals(2, occupying.row());
        assertEquals(0, occupying.column());
        assertEquals(2, occupying.effectiveColSpan());

        // JSON round-trip preserves structure
        String json = JsonSupport.MAPPER.writeValueAsString(saved);
        FormDefinition roundTripped = JsonSupport.MAPPER.readValue(json, FormDefinition.class);
        assertEquals(saved, roundTripped);
    }

    @Test
    void supportsAllFormWidgetTypes() {
        List<FormWidget> widgets = List.of(
                FormWidget.label("Header"),
                FormWidget.textInput("name", "Name"),
                FormWidget.textArea("notes", "Notes", 4),
                FormWidget.numberInput("qty", "Quantity"),
                FormWidget.checkbox("active", "Active"),
                FormWidget.toggle("notifications", "Notifications"),
                FormWidget.select("category", "Category", List.of(FormWidgetOption.of("HW", "Hardware"))),
                FormWidget.radioGroup("tier", "Tier", List.of(FormWidgetOption.of("STD"))),
                FormWidget.datePicker("orderDate", "Order Date"),
                FormWidget.dateTimePicker("createdAt", "Created At"),
                FormWidget.uuidInput("uuid", "UUID", true),
                FormWidget.jsonEditor("metadata", "Metadata"),
                FormWidget.fileInput("attachment", "Attachment", ".pdf,.png"),
                FormWidget.button("Submit", "SUBMIT"),
                FormWidget.image("https://example.com/logo.png", "Logo"),
                FormWidget.divider(),
                FormWidget.custom("barcode-scanner", Map.of("symbology", "EAN13")),
                FormWidget.computed("Line Total", "qty * price"),
                FormWidget.lookup("location_id", "Location", "inventory", "Locations", "id", "name"),
                FormWidget.slider("discount", "Discount %", 0.0, 50.0, 5.0),
                FormWidget.rating("score", "Quality", 5),
                FormWidget.badge("status", "Status"),
                FormWidget.progress("completion", "Progress", 100.0)
        );

        assertEquals(FormWidgetType.values().length, widgets.size());
        FormDefinition form = new FormDefinition(
                "all-widgets",
                "All Widgets",
                null,
                null,
                null,
                false,
                Collections.singletonList(FormColumn.auto()),
                Collections.nCopies(widgets.size(), FormRow.auto()),
                java.util.stream.IntStream.range(0, widgets.size())
                        .mapToObj(i -> FormCell.widget(i, 0, widgets.get(i)))
                        .toList(),
                Map.of());
        assertFalse(widgets.get(6).options().getFirst().isDisabled());
        assertEquals(widgets.size(), form.populatedCells().size());
        assertEquals("barcode-scanner", form.getCell(16, 0).widget().properties().get("customWidgetType"));
        assertEquals("qty * price", form.getCell(17, 0).widget().properties().get("formula"));
        assertEquals("Locations", form.getCell(18, 0).widget().properties().get("lookupTableName"));
        assertEquals(50.0, form.getCell(19, 0).widget().validation().max());
        assertEquals(5, form.getCell(20, 0).widget().properties().get("maxStars"));
        assertTrue(form.getCell(21, 0).widget().isReadOnly());
        assertEquals(100.0, form.getCell(22, 0).widget().properties().get("max"));

        assertThrows(IllegalArgumentException.class, () ->
                new FormWidget(FormWidgetType.CUSTOM, null, null, null, null, null,
                        false, false, false, true, null, List.of(), null, null, Map.of()));
    }

    @Test
    void supportsSubformDisplayModesDuplicateRenameSyncAndGenerateFromTable() {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);

        SubformRef single = SubformRef.of("child");
        assertEquals("SINGLE", single.displayMode());
        assertFalse(single.isTabular());
        SubformRef tabular = SubformRef.tabular("child", Map.of("id", "order_id"));
        assertEquals("TABULAR", tabular.displayMode());
        assertTrue(tabular.isTabular());
        assertThrows(IllegalArgumentException.class, () ->
                new SubformRef("child", null, null, null, Map.of(), null, true, "INVALID"));

        // Generate from table schema across all layouts
        TableMetadata schema = new TableMetadata(
                "inventory",
                "Orders",
                "TABLE",
                List.of("id"),
                List.of(
                        new ColumnMetadata("id", "INTEGER", DatasheetType.INTEGER, false, true, false, null, null, null, true),
                        new ColumnMetadata("order_number", "TEXT", DatasheetType.STRING, false, false, true, 32, null),
                        new ColumnMetadata("location_id", "INTEGER", DatasheetType.INTEGER, false, false, true, null, null),
                        new ColumnMetadata("notes", "TEXT", DatasheetType.TEXT, true, false, true, null, null)
                ),
                List.of(),
                true,
                List.of(new ForeignKeyMetadata("fk_orders_loc", List.of("location_id"), "Locations", List.of("id"), "RESTRICT", "CASCADE")),
                List.of(new ColumnLookupMetadata("lkp-loc", "location_id", "FOREIGN_KEY", true, false,
                        "fk_orders_loc", "inventory", "Locations", "id", List.of("name"), Map.of(),
                        null, null, null, null, List.of())));

        FormDefinition table2Col = service.generateFromTable(null, null, "inventory", "Orders", schema, "TABLE_2COL");
        assertEquals("orders-form", table2Col.id());
        assertEquals(2, table2Col.columnCount());
        assertEquals(FormWidgetType.LOOKUP, table2Col.getCell(2, 1).widget().type());
        assertEquals(true, table2Col.getCell(2, 1).widget().properties().get("autoLookup"));
        assertEquals(32, table2Col.getCell(1, 1).widget().validation().maxLength());
        assertEquals(FormWidgetType.TEXT_AREA, table2Col.getCell(3, 1).widget().type());

        FormDefinition compact2Col = service.generateFromTable("orders-compact", "Orders Compact", "inventory", "Orders", schema, "COMPACT_2COL");
        assertEquals(2, compact2Col.columnCount());
        assertEquals(2, compact2Col.getCell(0, 0).effectiveColSpan());
        assertEquals("h2", compact2Col.getCell(0, 0).widget().properties().get("style"));

        FormDefinition stacked1Col = service.generateFromTable("orders-stacked", null, "inventory", "Orders", schema, "STACKED_1COL");
        assertEquals(1, stacked1Col.columnCount());
        assertEquals(6, stacked1Col.rowCount());

        // Save, duplicate, and rename datasource/view references
        FormDefinition child = service.saveForm(FormDefinition.grid("child-items", 1, 1));
        FormDefinition parent = service.saveForm(new FormDefinition(
                "parent-orders",
                "Parent Orders",
                null,
                "inventory",
                "Orders",
                false,
                List.of(FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, FormWidget.lookup("location_id", "Location", "inventory", "Locations", "id", "name")),
                        FormCell.subform(1, 0, new SubformRef("child-items", null, "inventory", "OrderItems", Map.of("id", "order_id"), false, true, "TABULAR"))
                ),
                Map.of()));
        FormDefinition dup = service.duplicateForm(parent.id(), "parent-orders-copy", null);
        assertEquals("parent-orders-copy", dup.id());
        assertEquals("Parent Orders (Copy)", dup.title());
        assertTrue(dup.getCell(1, 0).subform().isTabular());

        int updated = service.renameDatasourceReferences("inventory", "warehouse");
        assertEquals(2, updated);
        FormDefinition reloaded = service.getForm("parent-orders");
        assertEquals("warehouse", reloaded.datasourceId());
        assertEquals("warehouse", reloaded.getCell(0, 0).widget().properties().get("lookupDatasourceId"));
        assertEquals("warehouse", reloaded.getCell(1, 0).subform().datasourceId());

        // View reference rename
        service.saveForm(new FormDefinition(
                "view-form", "View Form", null, "views", "low-stock-alerts", false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.lookup("sku", "SKU", "views", "low-stock-alerts", "sku", "name"))),
                Map.of()));
        assertEquals(1, service.renameViewReferences("low-stock-alerts", "critical-stock"));
        assertEquals("critical-stock", service.getForm("view-form").tableName());
        assertEquals("critical-stock", service.getForm("view-form").getCell(0, 0).widget().properties().get("lookupTableName"));
        assertNotNull(child);
    }

    @Test
    void enforcesResizeableAndBoundsOnRowsAndColumnsAndShiftsOnInsertRemove() {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);

        FormDefinition base = new FormDefinition(
                "grid-ops",
                "Grid Ops",
                null,
                null,
                null,
                false,
                List.of(
                        FormColumn.px(150).withBounds(100.0, 300.0),
                        FormColumn.fr(1).withResizable(false)
                ),
                List.of(
                        FormRow.px(40).withBounds(24.0, 120.0),
                        FormRow.auto().withResizable(false)
                ),
                List.of(
                        FormCell.widget(0, 0, 1, 2, FormWidget.label("Banner")),
                        FormCell.widget(1, 1, FormWidget.textInput("code", "Code"))
                ),
                Map.of());
        service.saveForm(base);

        // Resizable within bounds succeeds
        FormDefinition resized = service.resizeColumn("grid-ops", 0, 220.0, FormSizeUnit.PX);
        assertEquals(220.0, resized.columns().getFirst().width());
        resized = service.resizeRow("grid-ops", 0, 64.0, FormSizeUnit.PX);
        assertEquals(64.0, resized.rows().getFirst().height());
        FormDefinition updatedCol = service.updateColumn("grid-ops", 0, resized.columns().getFirst().withLabel("Primary"));
        assertEquals("Primary", updatedCol.columns().getFirst().label());

        // Non-resizable column/row rejects runtime resize
        assertThrows(IllegalStateException.class, () ->
                service.resizeColumn("grid-ops", 1, 200.0, FormSizeUnit.PX));
        assertThrows(IllegalStateException.class, () ->
                service.resizeRow("grid-ops", 1, 80.0, FormSizeUnit.PX));

        // Out-of-bounds resize rejects
        assertThrows(IllegalArgumentException.class, () ->
                service.resizeColumn("grid-ops", 0, 50.0, FormSizeUnit.PX));
        assertThrows(IllegalArgumentException.class, () ->
                service.resizeRow("grid-ops", 0, 200.0, FormSizeUnit.PX));

        // Inserting a column at index 1 expands spanning Banner (colSpan 2 -> 3) and shifts (1,1) -> (1,2)
        FormDefinition withCol = service.insertColumn("grid-ops", 1, FormColumn.px(100));
        assertEquals(3, withCol.columnCount());
        assertEquals(3, withCol.getCell(0, 0).effectiveColSpan());
        assertEquals("code", withCol.getCell(1, 2).widget().fieldName());
        assertEquals(FormCellContentKind.EMPTY, withCol.getCell(1, 1).contentKind());

        // Removing empty column 1 shrinks Banner back (colSpan 3 -> 2) and shifts (1,2) -> (1,1)
        FormDefinition removedCol = service.removeColumn("grid-ops", 1);
        assertEquals(2, removedCol.columnCount());
        assertEquals(2, removedCol.getCell(0, 0).effectiveColSpan());
        assertEquals("code", removedCol.getCell(1, 1).widget().fieldName());

        // Appending column/row adds at the end
        FormDefinition appended = service.appendColumn("grid-ops", FormColumn.of(90, FormSizeUnit.PX));
        assertEquals(3, appended.columnCount());
        appended = service.appendRow("grid-ops", FormRow.of(32, FormSizeUnit.PX));
        assertEquals(3, appended.rowCount());
        FormDefinition afterRowRemoved = service.removeRow("grid-ops", 2);
        assertEquals(2, afterRowRemoved.rowCount());
        service.removeColumn("grid-ops", 2);

        // Removing non-empty row/column is rejected
        assertThrows(IllegalStateException.class, () -> service.removeRow("grid-ops", 1));
        assertThrows(IllegalStateException.class, () -> service.removeColumn("grid-ops", 1));
    }

    @Test
    void validatesOverlapsBoundsSubformExistenceCyclesAndDeletion() {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);

        // Overlapping spans rejected
        assertThrows(IllegalArgumentException.class, () -> new FormDefinition(
                "overlap",
                "Overlap",
                null, null, null, false,
                List.of(FormColumn.fr(1), FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, 2, 2, FormWidget.label("Big")),
                        FormCell.widget(1, 1, FormWidget.label("Inside"))
                ),
                Map.of()));

        // Out of bounds cell rejected
        assertThrows(IllegalArgumentException.class, () -> new FormDefinition(
                "oob",
                "OOB",
                null, null, null, false,
                List.of(FormColumn.fr(1)),
                List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, 1, 2, FormWidget.label("Too wide"))),
                Map.of()));

        // Self-reference rejected
        assertThrows(IllegalArgumentException.class, () -> new FormDefinition(
                "self-ref",
                "Self",
                null, null, null, false,
                List.of(FormColumn.fr(1)),
                List.of(FormRow.auto()),
                List.of(FormCell.subform(0, 0, SubformRef.of("self-ref"))),
                Map.of()));

        // Referencing an undefined subform rejected
        FormDefinition missingSub = new FormDefinition(
                "parent",
                "Parent",
                null, null, null, false,
                List.of(FormColumn.fr(1)),
                List.of(FormRow.auto()),
                List.of(FormCell.subform(0, 0, SubformRef.of("does-not-exist"))),
                Map.of());
        assertThrows(IllegalArgumentException.class, () -> service.saveForm(missingSub));

        // Batch registration allows out-of-order predefined forms, and catches transitive cycles
        FormDefinition leaf = FormDefinition.grid("leaf", "Leaf Form", 1, 1);
        FormDefinition mid = new FormDefinition(
                "mid", "Mid", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.subform(0, 0, SubformRef.of("leaf"))), Map.of());
        FormDefinition top = new FormDefinition(
                "top", "Top", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.subform(0, 0, SubformRef.of("mid"))), Map.of());
        List<FormDefinition> savedBatch = service.saveForms(List.of(top, mid, leaf));
        assertEquals(3, savedBatch.size());

        // Attempting to make leaf reference top creates cycle leaf -> top -> mid -> leaf
        FormDefinition cyclicLeaf = leaf.withCells(List.of(FormCell.subform(0, 0, SubformRef.of("top"))));
        assertThrows(IllegalArgumentException.class, () -> service.saveForm(cyclicLeaf));

        // Deleting a standalone form via single-arg deleteForm succeeds
        service.saveForm(FormDefinition.grid("temp-unused", 1, 1));
        assertTrue(service.deleteForm("temp-unused"));

        // Deleting a referenced subform is rejected unless forced
        assertThrows(IllegalStateException.class, () -> service.deleteForm("leaf"));

        // Renaming a referenced subform updates parent references
        service.renameForm("leaf", "leaf-v2");
        assertEquals("leaf-v2", service.getForm("mid").getCell(0, 0).subform().formId());

        // Forced delete strips references and removes the form
        assertTrue(service.deleteForm("leaf-v2", true));
        assertFalse(catalog.contains("leaf-v2"));
        assertTrue(service.getForm("mid").populatedCells().isEmpty());
        assertNotNull(service.getForm("top"));
    }

    @Test
    void supportsFormFieldLookupsWriteTargetsCodeBehindAndRenames() {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);

        // FormFieldLookup variants and validation
        assertThrows(IllegalArgumentException.class, () ->
                new FormFieldLookup("INVALID", false, null, null, null, null, null, null, null, null, null));

        FormFieldLookup staticLkp = new FormFieldLookup(
                "STATIC", true, null, null, null, null, null, null, null, null,
                List.of(new org.reldb.datasheet.sdk.LookupOption("A", "Alpha")));
        assertTrue(staticLkp.isCustom());
        assertTrue(staticLkp.isAllowCustomValue());
        var staticMeta = staticLkp.toLookupMetadata("grade");
        assertNotNull(staticMeta);
        assertEquals("Alpha", staticMeta.staticOptions().getFirst().label());

        FormFieldLookup noneLkp = new FormFieldLookup(
                "NONE", false, null, null, null, null, null, null, null, null, List.of());
        assertTrue(noneLkp.isNone());
        org.junit.jupiter.api.Assertions.assertNull(noneLkp.toLookupMetadata("grade"));

        FormFieldLookup tableLkp = new FormFieldLookup(
                "TABLE", false, "inventory", "Locations", "id", List.of("name"), null, null, null, null, List.of());
        FormFieldLookup codeLkp = new FormFieldLookup(
                "CODE", false, null, null, null, List.of(), "custom-lkp", "python", "repo-a", "HEAD", List.of());

        FormWidget gradeWidget = FormWidget.textInput("grade", "Grade").withLookup(staticLkp);
        FormWidget locWidget = FormWidget.textInput("location_id", "Location").withLookup(tableLkp);
        FormWidget blockedWidget = FormWidget.textInput("status", "Status").withLookup(noneLkp);
        FormWidget codeWidget = FormWidget.textInput("badge", "Badge").withLookup(codeLkp);

        FormWriteTarget wt = new FormWriteTarget(
                "inv-target", "inventory", "Inventory", "id", "id",
                Map.of("id", "id", "grade", "grade"), true, true, false, true);
        assertFalse(wt.isDeleteAllowed());
        FormWriteTarget deletableWt = new FormWriteTarget(
                "inv-target-del", "inventory", "Inventory", "id", "id",
                Map.of("id", "id"), true, true, true, true);
        assertTrue(deletableWt.isDeleteAllowed());
        FormCodeBehindConfig cb = new FormCodeBehindConfig(
                true, "InventoryFormCodeBehindPlugin", "jvm-inprocess", "repo-a", "abc123",
                "plugins/Handler.java", List.of("FORM_OPEN", "WIDGET_CLICK"), List.of("grade"), Map.of("k", "v"));

        FormDefinition form = new FormDefinition(
                "view-backed-form",
                "View Backed Form",
                "Tests metadata propagation",
                "views",
                "inventory-summary",
                false,
                true,
                true,
                List.of(FormColumn.fr(1)),
                List.of(FormRow.auto(), FormRow.auto(), FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, gradeWidget),
                        FormCell.widget(1, 0, locWidget),
                        FormCell.widget(2, 0, blockedWidget),
                        FormCell.widget(3, 0, codeWidget)),
                Map.of(),
                Map.of("category", "Hardware"),
                List.of(wt),
                cb);

        FormDefinition saved = service.saveForm(form);
        assertEquals("Hardware", saved.viewParameters().get("category"));
        assertEquals(1, saved.writeTargets().size());
        assertEquals("InventoryFormCodeBehindPlugin", saved.codeBehind().pluginName());
        assertEquals("STATIC", saved.getCell(0, 0).widget().lookup().sourceType());
        assertEquals("NONE", saved.getCell(2, 0).widget().lookup().sourceType());

        FormDefinition dup = service.duplicateForm(saved.id(), "view-backed-copy", null);
        assertEquals("Hardware", dup.viewParameters().get("category"));
        assertEquals("InventoryFormCodeBehindPlugin", dup.codeBehind().pluginName());
        assertEquals(1, dup.writeTargets().size());
        assertEquals("TABLE", dup.getCell(1, 0).widget().lookup().sourceType());

        assertEquals(2, service.renameDatasourceReferences("inventory", "warehouse"));
        FormDefinition afterDsRename = service.getForm(saved.id());
        assertEquals("warehouse", afterDsRename.writeTargets().getFirst().datasourceId());
        assertEquals("warehouse", afterDsRename.getCell(1, 0).widget().lookup().targetDatasourceId());

        assertEquals(2, service.renameGitRepoReferences("repo-a", "repo-b"));
        FormDefinition afterGitRename = service.getForm(saved.id());
        assertEquals("repo-b", afterGitRename.codeBehind().gitRepo());
        assertEquals("repo-b", afterGitRename.getCell(3, 0).widget().lookup().gitRepo());

        assertEquals(2, service.renameViewReferences("inventory-summary", "inventory-overview"));
        assertEquals("inventory-overview", service.getForm(saved.id()).tableName());
    }

    @Test
    void subformRefSupportsAndPersistsForeignKeyMappingAndPredicateModes() throws Exception {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);

        SubformRef noneRef = SubformRef.of("child-a");
        assertEquals("NONE", noneRef.linkMode());
        assertFalse(noneRef.hasRestriction());

        SubformRef inferredMapRef = SubformRef.of("child-a", Map.of("id", "order_id"));
        assertEquals("FIELD_MAPPING", inferredMapRef.linkMode());
        assertTrue(inferredMapRef.isFieldMappingLinked());
        assertTrue(inferredMapRef.hasRestriction());

        SubformRef fkRef = SubformRef.foreignKey("child-fk", "fk_order", Map.of("id", "order_id"), "TABULAR");
        assertEquals("FOREIGN_KEY", fkRef.linkMode());
        assertTrue(fkRef.isForeignKeyLinked());
        assertEquals("fk_order", fkRef.foreignKeyName());

        SubformRef predRef = SubformRef.predicate(
                "child-pred",
                "order_id == $parent.id && quantity >= $parent.min_qty",
                "TABULAR");
        assertEquals("PREDICATE", predRef.linkMode());
        assertTrue(predRef.isPredicateLinked());
        assertEquals("order_id == $parent.id && quantity >= $parent.min_qty", predRef.predicate());

        SubformRef renamedRef = predRef.withFormId("child-pred-v2").withTarget("inventory", "OrderItems");
        assertEquals("child-pred-v2", renamedRef.formId());
        assertEquals("PREDICATE", renamedRef.linkMode());
        assertEquals("inventory", renamedRef.datasourceId());
        assertEquals("OrderItems", renamedRef.tableName());

        assertThrows(IllegalArgumentException.class, () ->
                new SubformRef("child-a", null, null, null, Map.of(), null, true, "SINGLE", "BAD_MODE", null, null));
        assertThrows(IllegalArgumentException.class, () ->
                SubformRef.predicate("child-a", "quantity >= ", "SINGLE"));

        FormDefinition childFkForm = new FormDefinition(
                "child-fk", "Child FK", null, "inventory", "OrderItems", false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.numberInput("quantity", "Quantity"))),
                Map.of());
        FormDefinition childPredForm = new FormDefinition(
                "child-pred", "Child Pred", null, "inventory", "OrderItems", false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.numberInput("quantity", "Quantity"))),
                Map.of());
        service.saveForm(childFkForm);
        service.saveForm(childPredForm);

        FormDefinition master = new FormDefinition(
                "master-modes", "Master Modes", null, "inventory", "Orders", false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.subform(0, 0, fkRef),
                        FormCell.subform(1, 0, predRef)),
                Map.of());
        FormDefinition savedMaster = service.saveForm(master);

        String json = JsonSupport.MAPPER.writeValueAsString(savedMaster);
        FormDefinition parsed = JsonSupport.MAPPER.readValue(json, FormDefinition.class);
        assertEquals("FOREIGN_KEY", parsed.getCell(0, 0).subform().linkMode());
        assertEquals("fk_order", parsed.getCell(0, 0).subform().foreignKeyName());
        assertEquals("PREDICATE", parsed.getCell(1, 0).subform().linkMode());
        assertEquals("order_id == $parent.id && quantity >= $parent.min_qty", parsed.getCell(1, 0).subform().predicate());

        service.renameForm("child-pred", "child-pred-renamed");
        FormDefinition afterRename = service.getForm("master-modes");
        assertEquals("child-pred-renamed", afterRename.getCell(1, 0).subform().formId());
        assertEquals("PREDICATE", afterRename.getCell(1, 0).subform().linkMode());
        assertEquals("order_id == $parent.id && quantity >= $parent.min_qty",
                afterRename.getCell(1, 0).subform().predicate());
    }

    @Test
    void runUpdateButtonFactorySerializationAndRenamePropagation() throws Exception {
        FormCatalog catalog = new FormCatalog();
        FormService service = new FormService(catalog);

        FormWidget btnSimple = FormWidget.runUpdateButton("Sync Now", "updates/sync-stock");
        assertEquals("RUN_UPDATE", btnSimple.properties().get("action"));
        assertEquals("sync-stock", btnSimple.properties().get("updateId"));
        assertFalse(btnSimple.properties().containsKey("dryRun"));
        assertFalse(btnSimple.properties().containsKey("confirm"));

        FormWidget btnFull = FormWidget.runUpdateButton(
                "Preview Restock",
                "  UPDATES/restock-items  ",
                Map.of("min_stock", "=threshold + 5", "tag", "{{tag}}"),
                true,
                true);
        assertEquals("RUN_UPDATE", btnFull.properties().get("action"));
        assertEquals("restock-items", btnFull.properties().get("updateId"));
        assertEquals(Boolean.TRUE, btnFull.properties().get("dryRun"));
        assertEquals(Boolean.TRUE, btnFull.properties().get("confirm"));

        String btnJson = JsonSupport.MAPPER.writeValueAsString(btnFull);
        FormWidget parsedBtn = JsonSupport.MAPPER.readValue(btnJson, FormWidget.class);
        assertEquals("RUN_UPDATE", parsedBtn.properties().get("action"));
        assertEquals("restock-items", parsedBtn.properties().get("updateId"));
        assertEquals(Map.of("min_stock", "=threshold + 5", "tag", "{{tag}}"), parsedBtn.properties().get("paramMappings"));

        FormDefinition formWithPrefixed = new FormDefinition(
                "upd-form-a", "Update Form A", null, null, null, false,
                List.of(FormColumn.fr(1), FormColumn.fr(1), FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, FormWidget.runUpdateButton("Run Bare", "restock-items")),
                        FormCell.widget(0, 1, new FormWidget(FormWidgetType.BUTTON, null, "Run Prefixed",
                                null, null, null, false, false, false, true, null, List.of(), null, null,
                                Map.of("action", "RUN_UPDATE", "updateId", "updates/RESTOCK-ITEMS"), null)),
                        FormCell.widget(0, 2, FormWidget.button("Other", "SUBMIT"))),
                Map.of());
        FormDefinition untouchedForm = new FormDefinition(
                "upd-form-b", "Update Form B", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.runUpdateButton("Other Update", "other-upd"))),
                Map.of());
        service.saveForm(formWithPrefixed);
        service.saveForm(untouchedForm);

        int renamedCount = service.renameUpdateReferences("updates/restock-items", "updates/restock-v2");
        assertEquals(1, renamedCount);

        FormDefinition updatedA = service.getForm("upd-form-a");
        assertEquals("restock-v2", updatedA.getCell(0, 0).widget().properties().get("updateId"));
        assertEquals("updates/restock-v2", updatedA.getCell(0, 1).widget().properties().get("updateId"));
        assertEquals("SUBMIT", updatedA.getCell(0, 2).widget().properties().get("action"));
        assertEquals("other-upd", service.getForm("upd-form-b").getCell(0, 0).widget().properties().get("updateId"));
    }
}
