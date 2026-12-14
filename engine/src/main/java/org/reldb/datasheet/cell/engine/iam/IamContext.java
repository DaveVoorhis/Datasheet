package org.reldb.datasheet.cell.engine.iam;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Thread-local carrier for the active request's {@link IamPrincipal} and raw Bearer JWT,
 * enabling downstream services, MCP tools, and peer Cell calls to enforce and forward identity.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class IamContext {

    public record RequestAuth(IamPrincipal principal, String bearerToken) {
    }

    private static final ThreadLocal<RequestAuth> CURRENT = new ThreadLocal<>();

    public static void set(IamPrincipal principal, String bearerToken) {
        if (principal == null && bearerToken == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(new RequestAuth(principal, bearerToken));
        }
    }

    public static RequestAuth get() {
        return CURRENT.get();
    }

    public static IamPrincipal currentPrincipal() {
        RequestAuth auth = CURRENT.get();
        return auth == null ? null : auth.principal();
    }

    public static String currentBearerToken() {
        RequestAuth auth = CURRENT.get();
        return auth == null ? null : auth.bearerToken();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
