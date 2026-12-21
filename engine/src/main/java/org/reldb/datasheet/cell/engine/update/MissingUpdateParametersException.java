package org.reldb.datasheet.cell.engine.update;

import lombok.Getter;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;

import java.util.List;

/**
 * Thrown when a parameterized Update is previewed or executed without values for one or more required parameters.
 */
@Getter
public class MissingUpdateParametersException extends IllegalArgumentException {

    private final String updateId;
    private final List<String> missingParameters;
    private final List<DerivedDatasourceConfig.ViewParameter> parameters;

    public MissingUpdateParametersException(
            String updateId,
            List<String> missingParameters,
            List<DerivedDatasourceConfig.ViewParameter> parameters) {
        super("Update '" + updateId + "' requires parameter(s): " + String.join(", ", missingParameters));
        this.updateId = updateId;
        this.missingParameters = List.copyOf(missingParameters);
        this.parameters = List.copyOf(parameters);
    }
}
