package org.reldb.datasheet.cell.sdk;

import java.util.List;

/**
 * Capability interface for a {@link CellPlugin} that defines one or more extensible,
 * shareable fundamental Datasheet column types (backed by JVM, Git, Python, or Node.js runtimes).
 */
public interface DatasheetTypePlugin extends CellPlugin {

    /**
     * Primary type definition exposed by this plugin.
     */
    DatasheetTypeDefinition getTypeDefinition();

    /**
     * All type definitions exposed by this plugin (defaults to the single {@link #getTypeDefinition()}).
     */
    default List<DatasheetTypeDefinition> getTypeDefinitions() {
        DatasheetTypeDefinition def = getTypeDefinition();
        return def == null ? List.of() : List.of(def);
    }

    /**
     * Validates and optionally normalizes a proposed cell value.
     */
    default DatasheetTypeResponse validate(DatasheetTypeRequest request) {
        return DatasheetTypeResponse.valid(request == null ? null : request.getValue());
    }

    /**
     * Formats a stored cell value for display.
     */
    default DatasheetTypeResponse format(DatasheetTypeRequest request) {
        Object val = request == null ? null : request.getValue();
        return DatasheetTypeResponse.formatted(val == null ? "" : String.valueOf(val));
    }

    /**
     * Handles {@link DatasheetTypeRequest.Operation} dispatch uniformly across in-process and worker runtimes.
     */
    default DatasheetTypeResponse handleType(DatasheetTypeRequest request) {
        DatasheetTypeRequest.Operation op = request == null ? DatasheetTypeRequest.Operation.DESCRIBE : request.getOperation();
        return switch (op) {
            case DESCRIBE -> DatasheetTypeResponse.describeAll(getTypeDefinitions());
            case VALIDATE, PARSE -> validate(request);
            case FORMAT -> format(request);
        };
    }

    @Override
    default ActionResponse handleTrigger(TriggerEvent event) {
        return ActionResponse.approve();
    }
}
