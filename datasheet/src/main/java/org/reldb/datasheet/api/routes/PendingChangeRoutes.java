package org.reldb.datasheet.api.routes;

import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.pending.PendingChange;
import org.reldb.datasheet.pending.PendingChangeService;
import org.reldb.datasheet.store.DatasheetRuntime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST API endpoints for inspecting, approving, and rejecting staged changesets.
 */
@RequiredArgsConstructor
public class PendingChangeRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/pending-changes")
                .blockingHandler(s.blockingDs(this::handleList), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/pending-changes/:changeId")
                .blockingHandler(s.blockingDs(this::handleGet), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/pending-changes/:changeId/approve")
                .blockingHandler(s.blockingDs(this::handleApprove), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/pending-changes/:changeId/reject")
                .blockingHandler(s.blockingDs(this::handleReject), false);
    }

    private void handleList(RoutingContext ctx, DatasheetRuntime rt) {
        String status = ctx.queryParams().get("status");
        List<PendingChange> items = rt.getPendingChangeService().list(status);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasheetId", rt.getId());
        out.put("pendingCount", rt.getPendingChangeService().countPending());
        out.put("changes", items);
        JsonSupport.sendJson(ctx, 200, out);
    }

    private void handleGet(RoutingContext ctx, DatasheetRuntime rt) {
        String changeId = ctx.pathParam("changeId");
        try {
            PendingChange change = rt.getPendingChangeService().get(changeId)
                    .orElseThrow(() -> new IllegalArgumentException("Pending change not found: " + changeId));
            JsonSupport.sendJson(ctx, 200, change);
        } catch (SecurityException se) {
            JsonSupport.sendError(ctx, 403, se.getMessage());
        } catch (IllegalArgumentException iae) {
            JsonSupport.sendError(ctx, 404, iae.getMessage());
        }
    }

    private void handleApprove(RoutingContext ctx, DatasheetRuntime rt) {
        String changeId = ctx.pathParam("changeId");
        String reviewer = currentReviewer();
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            PendingChange approved = rt.getPendingChangeService().approve(changeId, reviewer, txId);
            JsonSupport.sendJson(ctx, 200, approved);
        } catch (PendingChangeService.PendingChangeConflictException ce) {
            Map<String, Object> err = new LinkedHashMap<>(ce.details());
            err.put("error", ce.getMessage());
            err.put("code", "CONFLICT");
            err.put("status", 409);
            JsonSupport.sendJson(ctx, 409, err);
        } catch (PendingChangeService.PendingChangeRejectedException re) {
            Map<String, Object> err = new LinkedHashMap<>(re.details());
            err.put("error", re.getMessage());
            err.put("status", 422);
            JsonSupport.sendJson(ctx, 422, err);
        } catch (IllegalStateException ise) {
            JsonSupport.sendJson(ctx, 409, Map.of("error", ise.getMessage(), "code", "CONFLICT", "status", 409));
        } catch (IllegalArgumentException iae) {
            JsonSupport.sendError(ctx, 404, iae.getMessage());
        } catch (SecurityException se) {
            JsonSupport.sendError(ctx, 403, se.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private void handleReject(RoutingContext ctx, DatasheetRuntime rt) {
        String changeId = ctx.pathParam("changeId");
        String reviewer = currentReviewer();
        String reason = null;
        try {
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            if (body != null && body.get("reason") != null) {
                reason = String.valueOf(body.get("reason"));
            }
        } catch (Exception ignored) {
        }
        try {
            PendingChange rejected = rt.getPendingChangeService().reject(changeId, reviewer, reason);
            JsonSupport.sendJson(ctx, 200, rejected);
        } catch (IllegalStateException ise) {
            JsonSupport.sendJson(ctx, 409, Map.of("error", ise.getMessage(), "code", "CONFLICT", "status", 409));
        } catch (IllegalArgumentException iae) {
            JsonSupport.sendError(ctx, 404, iae.getMessage());
        } catch (SecurityException se) {
            JsonSupport.sendError(ctx, 403, se.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private String currentReviewer() {
        IamPrincipal p = s.iamService.currentPrincipalOrDefault();
        return (p == null || p.subject() == null || p.subject().isBlank()) ? "local" : p.subject();
    }
}
