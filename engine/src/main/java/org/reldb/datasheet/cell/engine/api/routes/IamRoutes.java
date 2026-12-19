package org.reldb.datasheet.cell.engine.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.iam.IamPolicyRule;
import org.reldb.datasheet.cell.engine.iam.IamPrincipal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.api.RouterSupport;

/**
 * Route module for Iam.
 */
@RequiredArgsConstructor
public class IamRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/iam/whoami").blockingHandler(s.blocking(this::handleIamWhoAmI), false);
        router.get("/api/v1/iam/policies").blockingHandler(s.blocking(this::handleListIamPolicies), false);
        router.post("/api/v1/iam/policies").blockingHandler(s.blocking(this::handleCreateIamPolicy), false);
        router.delete("/api/v1/iam/policies/:id").blockingHandler(s.blocking(this::handleDeleteIamPolicy), false);
        router.post("/api/v1/iam/tokens").blockingHandler(s.blocking(this::handleMintIamToken), false);
    }


    private void handleIamWhoAmI(RoutingContext ctx) {
        IamPrincipal p = s.iamService.currentPrincipalOrDefault();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("authEnabled", s.iamService.isAuthEnabled());
        out.put("authenticated", p.authenticated());
        out.put("subject", p.subject());
        out.put("roles", p.roles());
        out.put("scopes", p.scopes());
        out.put("permissions", p.permissions());
        out.put("admin", s.iamService.isAdmin(p));
        JsonSupport.sendJson(ctx, 200, out);
    }

    private void handleListIamPolicies(RoutingContext ctx) {
        s.iamService.requireAdmin();
        JsonSupport.sendJson(ctx, 200, Map.of("policies", s.iamService.listPolicies()));
    }

    private void handleCreateIamPolicy(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            IamPolicyRule rule = JsonSupport.readBody(ctx, IamPolicyRule.class);
            IamPolicyRule saved = s.iamService.addPolicy(rule);
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteIamPolicy(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        if (!s.iamService.removePolicy(id)) {
            JsonSupport.sendError(ctx, 404, "IAM policy not found: " + id);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", id));
    }

    private void handleMintIamToken(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String subject = RouterSupport.textOrNull(body, "subject");
            List<String> roles = RouterSupport.readStringList(body, "roles");
            List<String> permissions = RouterSupport.readStringList(body, "permissions");
            long ttlSeconds = body.has("ttlSeconds") && body.get("ttlSeconds").isNumber()
                    ? body.get("ttlSeconds").asLong(3600L)
                    : 3600L;
            String token = s.iamService.mintLocalToken(subject, roles, permissions, ttlSeconds);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "token", token,
                    "tokenType", "Bearer",
                    "subject", subject == null ? "local-user" : subject,
                    "roles", roles,
                    "permissions", permissions,
                    "ttlSeconds", ttlSeconds));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }
}
