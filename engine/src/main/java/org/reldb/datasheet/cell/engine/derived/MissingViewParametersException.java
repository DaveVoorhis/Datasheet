package org.reldb.datasheet.cell.engine.derived;

import java.util.List;
import lombok.Getter;

/**
 * Thrown when a parameterized View is executed without values for one or more required parameters.
 */
@Getter
public class MissingViewParametersException extends IllegalArgumentException {

    private final String viewId;
    private final List<String> missingParameters;
    private final List<DerivedDatasourceConfig.ViewParameter> parameters;

    public MissingViewParametersException(
            String viewId,
            List<String> missingParameters,
            List<DerivedDatasourceConfig.ViewParameter> parameters) {
        super("View '" + viewId + "' requires parameter(s): " + String.join(", ", missingParameters));
        this.viewId = viewId;
        this.missingParameters = List.copyOf(missingParameters);
        this.parameters = List.copyOf(parameters);
    }
}
