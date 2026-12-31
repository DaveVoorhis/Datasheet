package org.reldb.datasheet.pending;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.RowPrecondition;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamAuditEvent;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.mcp.McpServerContext;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.update.UpdateConfig;
import org.reldb.datasheet.update.UpdateExecutionResult;
import org.reldb.datasheet.update.UpdateService;

import java.io.IOException;
import java.io.Serial;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Manages persisted staged changesets ({@code pending-changes.json}) for a single Datasheet,
 * enforcing TTL expiration, optimistic concurrency conflict detection, hook re-validation,
 * in-flight race protection, bounded retention pruning, and RBAC authorization on read/approve/reject.
 */
@Slf4j
public class PendingChangeService {

    public static final String PENDING_FILE = "pending-changes.json";
    public static final Duration DEFAULT_TTL = Duration.ofHours(24);
    public static final int MAX_TERMINAL_ENTRIES = 500;
    public static final Duration TERMINAL_RETENTION = Duration.ofDays(30);
    public static final int MAX_PREVIEW_SAMPLE_OUTCOMES = 20;
    public static final String EVENT_UPDATED = "PENDING_CHANGES_UPDATED";

    public static final class PendingChangeConflictException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
        private final transient Map<String, Object> details;

        public PendingChangeConflictException(String message, Map<String, Object> details) {
            super(message);
            this.details = details == null ? Map.of() : details;
        }

        public Map<String, Object> details() {
            return details;
        }
    }

    public static final class PendingChangeRejectedException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
        private final transient Map<String, Object> details;

        public PendingChangeRejectedException(String message, Map<String, Object> details) {
            super(message);
            this.details = details == null ? Map.of() : details;
        }

        public Map<String, Object> details() {
            return details;
        }
    }

    private final String datasheetId;
    private final GuardedMutationService mutationService;
    private final UpdateService updateService;
    private final IamService iamService;
    private final GridEventBus eventBus;
    private final Runnable persistCallback;

    private final Object lock = new Object();
    private final Map<String, PendingChange> changes = new LinkedHashMap<>();
    private final Set<String> inFlight = new HashSet<>();
    private volatile Path dataDir;
    private volatile boolean loaded;

    public PendingChangeService(
            String datasheetId,
            Path initialDataDir,
            GuardedMutationService mutationService,
            UpdateService updateService,
            IamService iamService,
            GridEventBus eventBus,
            Runnable persistCallback) {
        this.datasheetId = datasheetId;
        this.dataDir = initialDataDir;
        this.mutationService = mutationService;
        this.updateService = updateService;
        this.iamService = iamService;
        this.eventBus = eventBus;
        this.persistCallback = persistCallback;
    }

    public void setDataDir(Path newDir) {
        synchronized (lock) {
            this.dataDir = newDir;
            this.loaded = false;
            this.changes.clear();
            this.inFlight.clear();
        }
    }

    public PendingChange stage(
            String proposedBy,
            String clientName,
            String transport,
            String targetUri,
            String summary,
            String hookStatus,
            String hookMessage,
            List<PendingChange.ProposedOperation> operations) {
        synchronized (lock) {
            ensureLoaded();
            expireStaleLocked();
            Instant now = Instant.now();
            String id = "chg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            PendingChange item = new PendingChange(
                    id,
                    datasheetId,
                    PendingChange.Status.PENDING,
                    now.toString(),
                    now.plus(DEFAULT_TTL).toString(),
                    proposedBy,
                    clientName,
                    transport,
                    targetUri,
                    summary,
                    hookStatus == null ? "APPROVED" : hookStatus,
                    hookMessage,
                    operations,
                    null,
                    null,
                    null,
                    null);
            changes.put(id, item);
            pruneTerminalEntriesLocked();
            persistLocked();
            publishUpdated(id);
            return item;
        }
    }

    public boolean canRead(PendingChange change) {
        if (iamService == null || !iamService.isAuthEnabled()) {
            return true;
        }
        IamPrincipal principal = iamService.currentPrincipalOrDefault();
        if (principal == null || !principal.authenticated()) {
            return false;
        }
        if (iamService.isAdmin(principal)) {
            return true;
        }
        if (change == null || change.operations().isEmpty()) {
            return false;
        }
        for (PendingChange.ProposedOperation op : change.operations()) {
            String opType = op.operationType() == null ? "" : op.operationType().trim().toUpperCase(Locale.ROOT);
            switch (opType) {
                case "INSERT", "UPDATE", "DELETE" -> {
                    if (op.datasourceId() == null || op.tableName() == null
                            || !iamService.hasTablePermission(principal, op.datasourceId(), op.tableName(), "read")) {
                        return false;
                    }
                }
                case "UPDATE_BATCH" -> {
                    if (op.updateId() == null || op.updateId().isBlank()) {
                        return false;
                    }
                    String normUpdateId = UpdateConfig.normalizeId(op.updateId());
                    if (!iamService.hasResourcePermission(principal, IamResourceType.UPDATE, normUpdateId, IamAction.READ)) {
                        return false;
                    }
                    if (op.datasourceId() == null || op.tableName() == null
                            || !iamService.hasTablePermission(principal, op.datasourceId(), op.tableName(), "read")) {
                        return false;
                    }
                }
                default -> {
                    return false;
                }
            }
        }
        return true;
    }

    public List<PendingChange> list(String statusFilter) {
        String normalized = (statusFilter == null || statusFilter.isBlank() || "ALL".equalsIgnoreCase(statusFilter.trim()))
                ? null
                : statusFilter.trim().toUpperCase(Locale.ROOT);
        List<PendingChange> snapshot;
        synchronized (lock) {
            ensureLoaded();
            expireStaleLocked();
            snapshot = changes.values().stream()
                    .filter(c -> normalized == null || c.status().name().equals(normalized))
                    .sorted(Comparator.comparing(PendingChange::createdAt, Comparator.nullsLast(Comparator.reverseOrder()))
                            .thenComparing(PendingChange::changeId, Comparator.reverseOrder()))
                    .toList();
        }
        return snapshot.stream()
                .filter(this::canRead)
                .toList();
    }

    public Optional<PendingChange> get(String changeId) {
        if (changeId == null || changeId.isBlank()) {
            return Optional.empty();
        }
        PendingChange found;
        synchronized (lock) {
            ensureLoaded();
            expireStaleLocked();
            found = changes.get(changeId.trim());
        }
        if (found == null) {
            return Optional.empty();
        }
        if (!canRead(found)) {
            throw new SecurityException("Forbidden: missing read permission for staged change '" + found.changeId() + "'");
        }
        return Optional.of(found);
    }

    public int countPending() {
        List<PendingChange> pending;
        synchronized (lock) {
            ensureLoaded();
            expireStaleLocked();
            pending = changes.values().stream()
                    .filter(c -> c.status() == PendingChange.Status.PENDING)
                    .toList();
        }
        int count = 0;
        for (PendingChange c : pending) {
            if (canRead(c)) {
                count++;
            }
        }
        return count;
    }

    public static Map<String, Object> buildBoundedUpdatePreviewSummary(UpdateExecutionResult preview) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("operation", preview.operation());
        summary.put("sourceDatasourceId", preview.sourceDatasourceId());
        summary.put("sourceTableName", preview.sourceTableName());
        summary.put("targetDatasourceId", preview.targetDatasourceId());
        summary.put("targetTableName", preview.targetTableName());
        summary.put("inputRowCount", preview.inputRowCount());
        summary.put("insertedCount", preview.insertedCount());
        summary.put("updatedCount", preview.updatedCount());
        summary.put("deletedCount", preview.deletedCount());
        summary.put("unchangedCount", preview.unchangedCount());
        summary.put("unmatchedCount", preview.unmatchedCount());
        List<UpdateExecutionResult.RowOutcome> all = preview.sampleOutcomes() == null
                ? List.of()
                : preview.sampleOutcomes();
        int cap = Math.min(all.size(), MAX_PREVIEW_SAMPLE_OUTCOMES);
        List<Map<String, Object>> samples = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            UpdateExecutionResult.RowOutcome o = all.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("rowIndex", o.rowIndex());
            item.put("action", o.action());
            item.put("primaryKey", o.primaryKey());
            if (o.existingValues() != null) {
                item.put("existingValues", o.existingValues());
            }
            if (o.mappedValues() != null) {
                item.put("mappedValues", o.mappedValues());
            }
            if (o.message() != null) {
                item.put("message", o.message());
            }
            samples.add(item);
        }
        summary.put("sampleOutcomes", samples);
        summary.put("truncated", preview.outcomesTruncated() || all.size() > MAX_PREVIEW_SAMPLE_OUTCOMES);
        return summary;
    }

    public PendingChange approve(String changeId, String reviewer, String txId) throws Exception {
        String id = changeId == null ? "" : changeId.trim();
        PendingChange current;
        synchronized (lock) {
            ensureLoaded();
            expireStaleLocked();
            current = changes.get(id);
            if (current == null) {
                throw new IllegalArgumentException("Pending change not found: " + id);
            }
            if (current.status() != PendingChange.Status.PENDING) {
                throw new IllegalStateException(
                        "Pending change '" + id + "' is already " + current.status().name());
            }
            if (!inFlight.add(id)) {
                throw new IllegalStateException(
                        "Pending change '" + id + "' is already being processed");
            }
        }

        try {
            // Enforce write RBAC for every proposed operation before applying any write.
            enforceWritePermissions(current);

            List<Map<String, Object>> applied = new ArrayList<>();
            boolean persistCatalog = false;

            try {
                for (PendingChange.ProposedOperation op : current.operations()) {
                    String opType = op.operationType() == null ? "" : op.operationType().trim().toUpperCase(Locale.ROOT);
                    switch (opType) {
                        case "INSERT" -> {
                            GuardedMutationService.MutationResult res = mutationService.insertRow(
                                    op.datasourceId(), op.tableName(), op.values(), txId);
                            if (!res.approved()) {
                                Map<String, Object> details = new LinkedHashMap<>();
                                details.put("status", "REJECTED");
                                details.put("changeId", id);
                                if (res.rejectedColumn() != null) {
                                    details.put("column", res.rejectedColumn());
                                }
                                details.put("reason", res.rejectionReason());
                                throw new PendingChangeRejectedException(
                                        "Staged insert rejected by hook: " + res.rejectionReason(), details);
                            }
                            applied.add(Map.of("operationType", "INSERT", "status", "APPROVED",
                                    "row", res.row() == null ? Map.of() : res.row()));
                            if (McpServerContext.shouldPersistCatalogMutation(op.datasourceId())) {
                                persistCatalog = true;
                            }
                        }
                        case "UPDATE" -> {
                            RowPrecondition pre = RowPrecondition.of(op.expectedEtag(), null);
                            GuardedMutationService.MutationResult res = mutationService.updateRow(
                                    op.datasourceId(), op.tableName(), op.primaryKey(), op.updates(),
                                    op.methodOverride(), txId, pre);
                            if (res.notFound()) {
                                transitionToConflict(current, reviewer, "Target row no longer exists");
                                throw new PendingChangeConflictException(
                                        "Row '" + op.primaryKey() + "' no longer exists",
                                        Map.of("code", "CONFLICT", "changeId", id, "primaryKey", op.primaryKey()));
                            }
                            if (!res.approved()) {
                                Map<String, Object> details = new LinkedHashMap<>();
                                details.put("status", "REJECTED");
                                details.put("changeId", id);
                                if (res.rejectedColumn() != null) {
                                    details.put("column", res.rejectedColumn());
                                }
                                details.put("reason", res.rejectionReason());
                                throw new PendingChangeRejectedException(
                                        "Staged update rejected by hook: " + res.rejectionReason(), details);
                            }
                            applied.add(Map.of("operationType", "UPDATE", "status", "APPROVED",
                                    "updated", res.affected(), "row", res.row() == null ? Map.of() : res.row()));
                            if (McpServerContext.shouldPersistCatalogMutation(op.datasourceId())) {
                                persistCatalog = true;
                            }
                        }
                        case "DELETE" -> {
                            RowPrecondition pre = RowPrecondition.of(op.expectedEtag(), null);
                            GuardedMutationService.MutationResult res = mutationService.deleteRow(
                                    op.datasourceId(), op.tableName(), op.primaryKey(), txId, pre);
                            if (res.notFound()) {
                                transitionToConflict(current, reviewer, "Target row no longer exists");
                                throw new PendingChangeConflictException(
                                        "Row '" + op.primaryKey() + "' no longer exists",
                                        Map.of("code", "CONFLICT", "changeId", id, "primaryKey", op.primaryKey()));
                            }
                            if (!res.approved()) {
                                throw new PendingChangeRejectedException(
                                        "Staged delete rejected by hook: " + res.rejectionReason(),
                                        Map.of("status", "REJECTED", "changeId", id, "reason", res.rejectionReason()));
                            }
                            applied.add(Map.of("operationType", "DELETE", "status", "APPROVED", "deleted", res.affected()));
                            if (McpServerContext.shouldPersistCatalogMutation(op.datasourceId())) {
                                persistCatalog = true;
                            }
                        }
                        case "UPDATE_BATCH" -> {
                            if (op.previewDigest() == null || op.previewDigest().isBlank()) {
                                String msg = "Staged UPDATE_BATCH '" + op.updateId()
                                        + "' is missing its preview digest and cannot be approved blindly";
                                transitionToConflict(current, reviewer, msg);
                                throw new PendingChangeConflictException(
                                        msg,
                                        Map.of("code", "CONFLICT", "changeId", id, "updateId", op.updateId()));
                            }
                            UpdateService.PreviewWithDigest fresh = updateService.previewWithDigest(
                                    op.updateId(), op.updateParams(), null, txId);
                            if (fresh.result().hasFailures()) {
                                throw new PendingChangeRejectedException(
                                        "Staged update batch failed re-validation/hooks",
                                        Map.of("status", "REJECTED", "changeId", id,
                                                "result", fresh.result().toSummary()));
                            }
                            if (!op.previewDigest().equals(fresh.digest())) {
                                String msg = "Staged UPDATE_BATCH '" + op.updateId() + "' drifted since staging";
                                transitionToConflict(current, reviewer, msg);
                                Map<String, Object> details = new LinkedHashMap<>();
                                details.put("code", "CONFLICT");
                                details.put("changeId", id);
                                details.put("updateId", op.updateId());
                                details.put("expectedDigest", op.previewDigest());
                                details.put("currentDigest", fresh.digest());
                                details.put("currentPreview", buildBoundedUpdatePreviewSummary(fresh.result()));
                                throw new PendingChangeConflictException(msg, details);
                            }
                            UpdateExecutionResult res = updateService.execute(
                                    op.updateId(), op.updateParams(), false, null, txId);
                            if (res.hasFailures() || res.rolledBack()) {
                                throw new PendingChangeRejectedException(
                                        "Staged update batch failed or was rejected by hook",
                                        Map.of("status", "REJECTED", "changeId", id, "result", res.toSummary()));
                            }
                            applied.add(Map.of("operationType", "UPDATE_BATCH", "status", "APPROVED",
                                    "updateId", op.updateId(), "summary", res.toSummary()));
                        }
                        default -> throw new IllegalArgumentException("Unsupported staged operation: " + op.operationType());
                    }
                }
            } catch (PreconditionFailedException pfe) {
                transitionToConflict(current, reviewer, pfe.getMessage());
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("code", "CONFLICT");
                details.put("changeId", id);
                details.put("reason", pfe.getMessage());
                if (pfe.getCurrentEtag() != null) {
                    details.put("currentEtag", pfe.getCurrentEtag());
                }
                if (pfe.getDetails() != null && !pfe.getDetails().isEmpty()) {
                    details.putAll(pfe.getDetails());
                }
                throw new PendingChangeConflictException(pfe.getMessage(), details);
            }

            if (persistCatalog && persistCallback != null) {
                persistCallback.run();
            }

            PendingChange updated;
            synchronized (lock) {
                ensureLoaded();
                Map<String, Object> commitResult = new LinkedHashMap<>();
                commitResult.put("appliedCount", applied.size());
                commitResult.put("results", applied);
                updated = current.withStatus(
                        PendingChange.Status.APPROVED, reviewer, Instant.now().toString(), null, commitResult);
                changes.put(id, updated);
                pruneTerminalEntriesLocked();
                persistLocked();
            }
            publishUpdated(id);
            recordIamAudit(updated, "PENDING_CHANGE_APPROVED", "OK");
            return updated;
        } finally {
            synchronized (lock) {
                inFlight.remove(id);
            }
        }
    }

    public PendingChange reject(String changeId, String reviewer, String reason) throws Exception {
        String id = changeId == null ? "" : changeId.trim();
        PendingChange current;
        synchronized (lock) {
            ensureLoaded();
            expireStaleLocked();
            current = changes.get(id);
            if (current == null) {
                throw new IllegalArgumentException("Pending change not found: " + id);
            }
            if (current.status() != PendingChange.Status.PENDING) {
                throw new IllegalStateException(
                        "Pending change '" + id + "' is already " + current.status().name());
            }
            if (!inFlight.add(id)) {
                throw new IllegalStateException(
                        "Pending change '" + id + "' is already being processed");
            }
        }

        try {
            enforceWritePermissions(current);
            String cleanReason = (reason == null || reason.isBlank()) ? "Rejected by reviewer" : reason.trim();
            PendingChange updated;
            synchronized (lock) {
                ensureLoaded();
                updated = current.withStatus(
                        PendingChange.Status.REJECTED, reviewer, Instant.now().toString(), cleanReason, null);
                changes.put(id, updated);
                pruneTerminalEntriesLocked();
                persistLocked();
            }
            publishUpdated(id);
            recordIamAudit(updated, "PENDING_CHANGE_REJECTED", "DENIED");
            return updated;
        } finally {
            synchronized (lock) {
                inFlight.remove(id);
            }
        }
    }

    private void enforceWritePermissions(PendingChange current) throws Exception {
        if (iamService == null || !iamService.isAuthEnabled()) {
            return;
        }
        if (iamService.isAdmin(iamService.currentPrincipalOrDefault())) {
            return;
        }
        if (current.operations().isEmpty()) {
            iamService.requireAdmin();
            return;
        }
        for (PendingChange.ProposedOperation op : current.operations()) {
            String opType = op.operationType() == null ? "" : op.operationType().trim().toUpperCase(Locale.ROOT);
            switch (opType) {
                case "INSERT" -> iamService.requireTablePermission(op.datasourceId(), op.tableName(), "insert");
                case "UPDATE" -> iamService.requireTablePermission(op.datasourceId(), op.tableName(), "update");
                case "DELETE" -> iamService.requireTablePermission(op.datasourceId(), op.tableName(), "delete");
                case "UPDATE_BATCH" -> {
                    String updId = UpdateConfig.normalizeId(op.updateId());
                    iamService.requireNotExplicitlyDenied(IamResourceType.UPDATE, updId, IamAction.WRITE);
                    if (updateService != null && updateService.hasUpdate(updId)) {
                        updateService.enforceWritePermissions(updId);
                    } else {
                        iamService.requireTablePermission(op.datasourceId(), op.tableName(), "write");
                    }
                }
                default -> throw new IllegalArgumentException("Unsupported staged operation: " + op.operationType());
            }
        }
    }

    private void transitionToConflict(PendingChange current, String reviewer, String reason) {
        PendingChange conflict;
        synchronized (lock) {
            ensureLoaded();
            conflict = current.withStatus(
                    PendingChange.Status.CONFLICT, reviewer, Instant.now().toString(), reason, null);
            changes.put(current.changeId(), conflict);
            pruneTerminalEntriesLocked();
            persistLocked();
        }
        publishUpdated(current.changeId());
        recordIamAudit(conflict, "PENDING_CHANGE_CONFLICT", "CONFLICT");
    }

    private void recordIamAudit(PendingChange change, String eventType, String outcome) {
        if (iamService == null || iamService.getRepository() == null) {
            return;
        }
        try {
            iamService.getRepository().recordAuditSync(new IamAuditEvent(
                    null,
                    System.currentTimeMillis(),
                    null,
                    change.reviewedBy(),
                    eventType,
                    "PENDING_CHANGE",
                    change.changeId(),
                    change.status().name(),
                    outcome,
                    Map.of(
                            "datasheetId", datasheetId == null ? "" : datasheetId,
                            "proposedBy", change.proposedBy() == null ? "" : change.proposedBy(),
                            "targetUri", change.targetUri() == null ? "" : change.targetUri(),
                            "reason", change.reviewReason() == null ? "" : change.reviewReason()),
                    null));
        } catch (Exception e) {
            log.warn("Failed recording IAM audit for pending change {}: {}", change.changeId(), e.getMessage());
        }
    }

    private void publishUpdated(String changeId) {
        if (eventBus != null) {
            eventBus.publishSiteEvent(EVENT_UPDATED, datasheetId, changeId, null);
        }
    }

    private void expireStaleLocked() {
        Instant now = Instant.now();
        boolean changed = false;
        for (Map.Entry<String, PendingChange> entry : List.copyOf(changes.entrySet())) {
            PendingChange c = entry.getValue();
            if (c.status() == PendingChange.Status.PENDING && c.expiresAt() != null) {
                try {
                    if (now.isAfter(Instant.parse(c.expiresAt()))) {
                        changes.put(entry.getKey(),
                                c.withStatus(PendingChange.Status.EXPIRED, null, now.toString(), "TTL expired", null));
                        changed = true;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        if (pruneTerminalEntriesLocked()) {
            changed = true;
        }
        if (changed) {
            persistLocked();
        }
    }

    private boolean pruneTerminalEntriesLocked() {
        Instant cutoff = Instant.now().minus(TERMINAL_RETENTION);
        boolean pruned = false;
        List<PendingChange> remainingTerminal = new ArrayList<>();
        for (Map.Entry<String, PendingChange> entry : List.copyOf(changes.entrySet())) {
            PendingChange c = entry.getValue();
            if (c.status() == PendingChange.Status.PENDING) {
                continue;
            }
            Instant effectiveTs = parseEffectiveTimestamp(c);
            if (effectiveTs != null && effectiveTs.isBefore(cutoff)) {
                changes.remove(entry.getKey());
                pruned = true;
            } else {
                remainingTerminal.add(c);
            }
        }
        if (remainingTerminal.size() > MAX_TERMINAL_ENTRIES) {
            remainingTerminal.sort(Comparator
                    .comparing(PendingChangeService::parseEffectiveTimestamp,
                            Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparing(PendingChange::changeId));
            int excess = remainingTerminal.size() - MAX_TERMINAL_ENTRIES;
            for (int i = 0; i < excess; i++) {
                changes.remove(remainingTerminal.get(i).changeId());
                pruned = true;
            }
        }
        return pruned;
    }

    private static Instant parseEffectiveTimestamp(PendingChange c) {
        String raw = (c.reviewedAt() != null && !c.reviewedAt().isBlank()) ? c.reviewedAt() : c.createdAt();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        changes.clear();
        Path file = pendingFilePath();
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            List<PendingChange> list = JsonSupport.MAPPER.readValue(file.toFile(), new TypeReference<>() {});
            if (list != null) {
                for (PendingChange item : list) {
                    if (item != null && item.changeId() != null) {
                        changes.put(item.changeId(), item);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Failed reading pending changes file {}: {}", file, e.getMessage());
        }
    }

    private void persistLocked() {
        Path file = pendingFilePath();
        if (file == null) {
            return;
        }
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            byte[] json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(new ArrayList<>(changes.values()));
            Files.write(tmp, json);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed persisting pending changes to " + file + ": " + e.getMessage(), e);
        }
    }

    private Path pendingFilePath() {
        return dataDir == null ? null : dataDir.resolve(PENDING_FILE);
    }
}
