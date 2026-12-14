package org.reldb.datasheet.cell.engine.datasheet;

import lombok.Getter;

/**
 * Thrown when a caller references a datasource or view by its old pre-rename identifier.
 */
@Getter
public class DatasourceRenamedException extends IllegalArgumentException {

    private final DatasourceRenameRecord renameRecord;

    public DatasourceRenamedException(DatasourceRenameRecord renameRecord) {
        super(renameRecord.adviceMessage());
        this.renameRecord = renameRecord;
    }
}
