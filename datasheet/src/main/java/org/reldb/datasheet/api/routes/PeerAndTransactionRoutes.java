package org.reldb.datasheet.api.routes;

import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.peer.SiteRegistry;
import org.reldb.datasheet.tx.DistributedTransaction;
import org.reldb.datasheet.sdk.SiteResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;

/**
 * Route module for PeerAndTransaction.
 */
@RequiredArgsConstructor
public class PeerAndTransactionRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        // Per-datasheet peer directory & invocation
        router.get(RouterSupport.DS_PREFIX + "/api/v1/peers").blockingHandler(s.blockingDs(this::handleListPeers), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/peers").blockingHandler(s.blockingDs(this::handleRegisterPeer), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/peers/:peerSiteId").blockingHandler(s.blockingDs(this::handleRemovePeer), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/peers/call").blockingHandler(s.blockingDs(this::handleCallPeer), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/peers/request").blockingHandler(s.blockingDs(this::handlePeerRequest), false);
        // Site-level 2PC transaction coordinator & participant callbacks
        router.get("/api/v1/transactions").blockingHandler(s.blocking(this::handleListTransactions), false);
        router.post("/api/v1/transactions").blockingHandler(s.blocking(this::handleBeginTransaction), false);
        router.get("/api/v1/transactions/wal").blockingHandler(s.blocking(this::handleWalStatus), false);
        router.post("/api/v1/transactions/wal/compact").blockingHandler(s.blocking(this::handleWalCompact), false);
        router.post("/api/v1/transactions/recover").blockingHandler(s.blocking(this::handleRecoverTransactions), false);
        router.get("/api/v1/transactions/:txId").blockingHandler(s.blocking(this::handleGetTransaction), false);
        router.post("/api/v1/transactions/:txId/enlist").blockingHandler(s.blocking(this::handleEnlistTransaction), false);
        router.post("/api/v1/transactions/:txId/prepare").blockingHandler(s.blocking(this::handlePrepareTransaction), false);
        router.post("/api/v1/transactions/:txId/commit").blockingHandler(s.blocking(this::handleCommitTransaction), false);
        router.post("/api/v1/transactions/:txId/rollback").blockingHandler(s.blocking(this::handleRollbackTransaction), false);
        router.post("/api/v1/transactions/participant/:txId/prepare").blockingHandler(s.blocking(this::handleParticipantPrepare), false);
        router.post("/api/v1/transactions/participant/:txId/commit").blockingHandler(s.blocking(this::handleParticipantCommit), false);
        router.post("/api/v1/transactions/participant/:txId/rollback").blockingHandler(s.blocking(this::handleParticipantRollback), false);
        router.post("/api/v1/transactions/participant/:txId/abort").blockingHandler(s.blocking(this::handleParticipantAbort), false);
    }


    private void handleListPeers(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJson(ctx, 200, Map.of("peers", rt.getSiteRegistry().listPeers()));
    }

    private void handleRegisterPeer(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            SiteRegistry.PeerSite peer = JsonSupport.readBody(ctx, SiteRegistry.PeerSite.class);
            rt.getSiteRegistry().register(peer.siteId(), peer.baseUrl());
            rt.persist();
            JsonSupport.sendJson(ctx, 201, peer);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleRemovePeer(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            String peerSiteId = ctx.pathParam("peerSiteId");
            if (!rt.getSiteRegistry().remove(peerSiteId)) {
                JsonSupport.sendError(ctx, 404, "Peer not found: " + peerSiteId);
                return;
            }
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "siteId", peerSiteId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCallPeer(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String siteUri = body.get("siteUri") != null ? (String) body.get("siteUri") : (String) body.get("cellUri");
            String function = (String) body.get("function");
            Object payload = body.get("payload");
            SiteResponse response = rt.getPeerClient().invokeFunction(siteUri, function, payload);
            JsonSupport.sendJson(ctx, response.success() ? 200 : response.statusCode(), response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePeerRequest(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String method = String.valueOf(body.getOrDefault("method", "GET"));
            String siteUri = body.get("siteUri") != null ? (String) body.get("siteUri") : (String) body.get("cellUri");
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = RouterSupport.toStringMap((Map<String, Object>) body.get("queryParams"));
            Map<String, String> headers = new LinkedHashMap<>();
            if (body.get("headers") instanceof Map<?, ?> rawHeaders) {
                @SuppressWarnings("unchecked")
                Map<String, String> parsedHeaders = RouterSupport.toStringMap((Map<String, Object>) rawHeaders);
                headers.putAll(parsedHeaders);
            }
            for (String hName : List.of("If-None-Match", "If-Match")) {
                if (HttpEtagSupport.firstHeaderIgnoreCase(headers, hName) == null) {
                    List<String> values = ctx.request().headers().getAll(hName);
                    if (values != null && !values.isEmpty()) {
                        headers.put(hName, String.join(", ", values));
                    }
                }
            }
            Object payload = body.get("payload");
            String txId = body.get("transactionId") != null
                    ? String.valueOf(body.get("transactionId"))
                    : ctx.request().getHeader("X-Datasheet-Tx");
            SiteResponse response = rt.getPeerClient().callEndpoint(method, siteUri, queryParams, headers, payload, txId);
            RouterSupport.sendSiteResponseEnvelope(ctx, response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleListTransactions(RoutingContext ctx) {
        IamPrincipal principal = s.iamService.currentPrincipalOrDefault();
        boolean isAdmin = !s.iamService.isAuthEnabled() || s.iamService.isAdmin(principal);
        List<DistributedTransaction> list = s.txCoordinator.listAll().stream()
                .filter(tx -> isAdmin || isTxOwner(tx, principal))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("transactions", list));
    }

    private void handleBeginTransaction(RoutingContext ctx) {
        DistributedTransaction tx = s.txCoordinator.begin();
        JsonSupport.sendJson(ctx, 201, tx);
    }

    private void handleGetTransaction(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            requireTxOwnerOrAdmin(txId);
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.get(txId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleWalStatus(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.getWalStatusResponse());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleWalCompact(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.compactWal());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRecoverTransactions(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.recoverInDoubt());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleEnlistTransaction(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            requireTxOwnerOrAdmin(txId);
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            Object rawParticipant = body.get("participantUri");
            if (rawParticipant == null || String.valueOf(rawParticipant).isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'participantUri'");
                return;
            }
            String participant = String.valueOf(rawParticipant).trim();
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.enlist(txId, participant));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePrepareTransaction(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            requireTxOwnerOrAdmin(txId);
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.prepare(txId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleCommitTransaction(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            requireTxOwnerOrAdmin(txId);
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.commit(txId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleRollbackTransaction(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            requireTxOwnerOrAdmin(txId);
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.rollback(txId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleParticipantPrepare(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String txId = ctx.pathParam("txId");
        try {
            String coordinatorSiteId = ctx.request().getHeader("X-Datasheet-Coordinator");
            if (coordinatorSiteId == null || coordinatorSiteId.isBlank()) {
                try {
                    Map<String, Object> body = RouterSupport.readOptionalJsonMap(ctx);
                    if (body.get("coordinatorSiteId") != null) {
                        coordinatorSiteId = String.valueOf(body.get("coordinatorSiteId"));
                    } else if (body.get("coordinatorCellId") != null) {
                        coordinatorSiteId = String.valueOf(body.get("coordinatorCellId"));
                    }
                } catch (Exception ignored) {
                    // Body is optional for participant prepare callbacks
                }
            }
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.prepareParticipant(txId, coordinatorSiteId));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleParticipantCommit(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String txId = ctx.pathParam("txId");
        try {
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.commitParticipant(txId));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleParticipantRollback(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String txId = ctx.pathParam("txId");
        try {
            JsonSupport.sendJson(ctx, 200, s.txCoordinator.rollbackParticipant(txId));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleParticipantAbort(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String txId = ctx.pathParam("txId");
        try {
            Map<String, Object> body = RouterSupport.readOptionalJsonMap(ctx);
            String reason = body.get("reason") == null ? "Aborted by caller" : String.valueOf(body.get("reason"));
            s.txCoordinator.abortParticipant(txId, reason);
            JsonSupport.sendJson(ctx, 200, Map.of("txId", txId, "status", "ABORTED"));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private boolean isTxOwner(DistributedTransaction tx, IamPrincipal principal) {
        if (tx == null || principal == null) {
            return false;
        }
        String owner = tx.getOwnerSubject();
        return owner != null && !owner.isBlank() && owner.equals(principal.subject());
    }

    private void requireTxOwnerOrAdmin(String txId) {
        if (!s.iamService.isAuthEnabled()) {
            return;
        }
        IamPrincipal principal = s.iamService.currentPrincipalOrDefault();
        if (s.iamService.isAdmin(principal)) {
            return;
        }
        DistributedTransaction tx = s.txCoordinator.get(txId);
        if (!isTxOwner(tx, principal)) {
            throw new SecurityException("Forbidden: transaction belongs to another subject");
        }
    }
}
