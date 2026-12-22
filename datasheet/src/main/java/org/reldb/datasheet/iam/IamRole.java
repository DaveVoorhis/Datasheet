package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Role definition stored in the portable IAM database.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamRole(
        String id,
        String name,
        String description,
        boolean systemBuiltin,
        long createdAt,
        long updatedAt) {
}
