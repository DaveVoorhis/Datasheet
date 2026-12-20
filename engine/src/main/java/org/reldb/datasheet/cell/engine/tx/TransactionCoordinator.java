package org.reldb.datasheet.cell.engine.tx;

import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.iam.IamContext;
import org.reldb.datasheet.cell.engine.iam.IamPrincipal;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.stream.GridEventBus;

import javax.transaction.xa.Xid;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Two-Phase Commit (2PC) coordinator and participant handler hosted on each Cell,
 * backed by an optional durable CRC32-framed {@link TxWriteAheadLog} for crash recovery.
 *
 * <p>Coordinates both local {@link TxBranchManager} JDBC/{@code XAResource} branches
 * and remote peer Cells via {@code /api/v1/transactions/participant/:txId/{prepare,commit,rollback}}.</p>
 */
@Slf4j
public class TransactionCoordinator implements AutoCloseable {

    private static final Duration TX_IDLE_TIMEOUT = Duration.ofMinutes(15);
    private static final int MAX_COMPLETED_HISTORY = 1000;
    private static final int COMPACT_RETAIN_COMPLETED = 500;
    private static final String UNKNOWN_COORDINATOR = "unknown-coordinator";

    public record RecoveryReport(
            Instant timestamp,
            int scannedTransactions,
            int recoveredCommitted,
            int recoveredRolledBack,
            int stillInDoubt,
            int failedAttempts,
            List<String> resolvedTxIds,
            List<String> pendingTxIds,
            Map<String, Integer> untrackedXaBranchCounts) {
    }

    private final String cellId;
    private final TxWriteAheadLog wal;
    private final Map<String, DistributedTransaction> transactions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "cell-tx-reaper");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean reaperStarted;
    private volatile RecoveryReport lastRecoveryReport;
    private volatile BiConsumer<String, DistributedTransaction.State> beforePhase2Hook;

    @Setter
    private volatile PeerCellClient peerClient;
    @Setter
    private volatile TxBranchManager branchManager;
    @Setter
    private volatile GridEventBus eventBus;

    public TransactionCoordinator(String cellId) {
        this(cellId, null);
    }

    public TransactionCoordinator(String cellId, Path walDir) {
        this.cellId = cellId;
        this.wal = walDir == null ? null : new TxWriteAheadLog(walDir);
    }

    void setBeforePhase2Hook(BiConsumer<String, DistributedTransaction.State> hook) {
        this.beforePhase2Hook = hook;
    }

    private void ensureReaperStarted() {
        if (!reaperStarted) {
            synchronized (this) {
                if (!reaperStarted) {
                    reaper.scheduleAtFixedRate(this::periodicRecoveryTick, 15, 15, TimeUnit.SECONDS);
                    reaper.scheduleAtFixedRate(this::evictExpiredAndCompleted, 60, 60, TimeUnit.SECONDS);
                    reaperStarted = true;
                }
            }
        }
    }

    public synchronized void loadWal() {
        if (wal == null) {
            return;
        }
        try {
            TxWriteAheadLog.ReplayResult replay = wal.openAndReplay();
            int inDoubtCount = 0;
            for (TxWalRecord rec : replay.records()) {
                DistributedTransaction existing = transactions.get(rec.txId());
                if (existing == null) {
                    transactions.put(rec.txId(), DistributedTransaction.reconstruct(rec));
                } else {
                    existing.applyWalRecord(rec);
                }
            }
            for (DistributedTransaction tx : transactions.values()) {
                if (!tx.getState().isTerminal()) {
                    inDoubtCount++;
                }
            }
            if (!replay.records().isEmpty()
                    || replay.corruptedTailBytesTruncated() > 0
                    || replay.skippedCorruptRecords() > 0) {
                log.info("Loaded 2PC WAL {} ({} record(s), {} transaction(s), {} non-terminal, {} tail bytes truncated, {} corrupt frame(s) skipped)",
                        wal.getWalFilePath(),
                        replay.records().size(),
                        transactions.size(),
                        inDoubtCount,
                        replay.corruptedTailBytesTruncated(),
                        replay.skippedCorruptRecords());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed loading 2PC WAL from " + wal.getWalFilePath() + ": " + e.getMessage(), e);
        }
    }

    public RecoveryReport recoverInDoubt() {
        ensureReaperStarted();
        int scanned = 0;
        int recoveredCommitted = 0;
        int recoveredRolledBack = 0;
        int stillInDoubt = 0;
        int failedAttempts = 0;
        List<String> resolvedTxIds = new ArrayList<>();
        List<String> pendingTxIds = new ArrayList<>();

        for (String txId : List.copyOf(transactions.keySet())) {
            DistributedTransaction tx = transactions.get(txId);
            if (tx == null || tx.getState().isTerminal()) {
                continue;
            }
            synchronized (tx) {
                if (tx.getState().isTerminal()) {
                    continue;
                }
                if (tx.getRole() == DistributedTransaction.Role.COORDINATOR) {
                    DistributedTransaction.State state = tx.getState();
                    if (state == DistributedTransaction.State.COMMITTING) {
                        scanned++;
                        tx.incrementRecoveryAttempts();
                        completeCommitLocked(tx, false);
                        if (tx.getState() == DistributedTransaction.State.COMMITTED) {
                            recoveredCommitted++;
                            resolvedTxIds.add(tx.getTxId());
                        } else {
                            stillInDoubt++;
                            failedAttempts++;
                            pendingTxIds.add(tx.getTxId());
                        }
                    } else if (state == DistributedTransaction.State.ROLLING_BACK) {
                        scanned++;
                        tx.incrementRecoveryAttempts();
                        completeRollbackLocked(tx, tx.getFailureReason(), true, false);
                        if (tx.getState() == DistributedTransaction.State.ROLLED_BACK) {
                            recoveredRolledBack++;
                            resolvedTxIds.add(tx.getTxId());
                        } else {
                            stillInDoubt++;
                            failedAttempts++;
                            pendingTxIds.add(tx.getTxId());
                        }
                    } else if (tx.isRecoveredFromWal()) {
                        // Presumed abort for coordinator-side ACTIVE, PREPARING, or PREPARED transactions across crash.
                        scanned++;
                        tx.incrementRecoveryAttempts();
                        String reason = switch (state) {
                            case PREPARED -> "Coordinator crash recovery: presumed abort of undecided prepared transaction";
                            case PREPARING -> "Coordinator crash recovery: presumed abort of interrupted prepare";
                            default -> "Coordinator crash recovery: presumed abort of active transaction";
                        };
                        tx.markRollingBack(reason);
                        appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);
                        completeRollbackLocked(tx, reason, true, false);
                        if (tx.getState() == DistributedTransaction.State.ROLLED_BACK) {
                            recoveredRolledBack++;
                            resolvedTxIds.add(tx.getTxId());
                        } else {
                            stillInDoubt++;
                            failedAttempts++;
                            pendingTxIds.add(tx.getTxId());
                        }
                    }
                } else {
                    DistributedTransaction.State state = tx.getState();
                    if (state == DistributedTransaction.State.COMMITTING) {
                        scanned++;
                        tx.incrementRecoveryAttempts();
                        completeParticipantCommitLocked(tx, false);
                        if (tx.getState() == DistributedTransaction.State.COMMITTED) {
                            recoveredCommitted++;
                            resolvedTxIds.add(tx.getTxId());
                        } else {
                            stillInDoubt++;
                            failedAttempts++;
                            pendingTxIds.add(tx.getTxId());
                        }
                    } else if (state == DistributedTransaction.State.ROLLING_BACK
                            || (tx.isRecoveredFromWal() && state == DistributedTransaction.State.PREPARING)) {
                        scanned++;
                        tx.incrementRecoveryAttempts();
                        String reason = state == DistributedTransaction.State.PREPARING
                                ? "Participant crash recovery: aborted interrupted prepare"
                                : tx.getFailureReason();
                        if (tx.getState() != DistributedTransaction.State.ROLLING_BACK) {
                            tx.markRollingBack(reason);
                            appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);
                        }
                        completeParticipantRollbackLocked(tx, reason, false);
                        if (tx.getState() == DistributedTransaction.State.ROLLED_BACK) {
                            recoveredRolledBack++;
                            resolvedTxIds.add(tx.getTxId());
                        } else {
                            stillInDoubt++;
                            failedAttempts++;
                            pendingTxIds.add(tx.getTxId());
                        }
                    } else if (tx.isRecoveredFromWal() && state == DistributedTransaction.State.PREPARED) {
                        scanned++;
                        String coordId = tx.getCoordinatorCellId();
                        if (peerClient != null
                                && coordId != null
                                && !coordId.isBlank()
                                && !UNKNOWN_COORDINATOR.equals(coordId)
                                && (cellId == null || !cellId.equalsIgnoreCase(coordId))) {
                            tx.incrementRecoveryAttempts();
                            PeerCellClient.TxDecisionResponse dec = peerClient.queryTxDecision(coordId, tx.getTxId());
                            if (dec.reachable()) {
                                String decState = dec.state() == null ? "" : dec.state().trim().toUpperCase(Locale.ROOT);
                                if ("COMMITTED".equals(decState) || "COMMITTING".equals(decState)) {
                                    tx.markCommitting();
                                    appendWal(TxWalRecord.RecordType.TX_COMMITTING, tx);
                                    completeParticipantCommitLocked(tx, false);
                                    if (tx.getState() == DistributedTransaction.State.COMMITTED) {
                                        recoveredCommitted++;
                                        resolvedTxIds.add(tx.getTxId());
                                    } else {
                                        stillInDoubt++;
                                        failedAttempts++;
                                        pendingTxIds.add(tx.getTxId());
                                    }
                                } else if ("ROLLED_BACK".equals(decState)
                                        || "ROLLING_BACK".equals(decState)
                                        || "NOT_FOUND".equals(decState)) {
                                    String reason = "Participant recovery resolved from coordinator decision: " + decState;
                                    tx.markRollingBack(reason);
                                    appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);
                                    completeParticipantRollbackLocked(tx, reason, false);
                                    if (tx.getState() == DistributedTransaction.State.ROLLED_BACK) {
                                        recoveredRolledBack++;
                                        resolvedTxIds.add(tx.getTxId());
                                    } else {
                                        stillInDoubt++;
                                        failedAttempts++;
                                        pendingTxIds.add(tx.getTxId());
                                    }
                                } else {
                                    stillInDoubt++;
                                    pendingTxIds.add(tx.getTxId());
                                }
                            } else {
                                stillInDoubt++;
                                pendingTxIds.add(tx.getTxId());
                            }
                        } else {
                            stillInDoubt++;
                            pendingTxIds.add(tx.getTxId());
                        }
                    }
                }
            }
        }

        Map<String, Integer> untrackedCounts = findUntrackedXaBranchCounts();
        RecoveryReport report = new RecoveryReport(
                Instant.now(),
                scanned,
                recoveredCommitted,
                recoveredRolledBack,
                stillInDoubt,
                failedAttempts,
                List.copyOf(resolvedTxIds),
                List.copyOf(pendingTxIds),
                Map.copyOf(untrackedCounts));
        this.lastRecoveryReport = report;
        if (scanned > 0 || !untrackedCounts.isEmpty()) {
            log.info("2PC recovery pass: scanned={}, committed={}, rolledBack={}, stillInDoubt={}, failedAttempts={}, untrackedXa={}",
                    scanned, recoveredCommitted, recoveredRolledBack, stillInDoubt, failedAttempts, untrackedCounts);
        }
        return report;
    }

    public DistributedTransaction begin() {
        ensureReaperStarted();
        String txId = "tx-" + UUID.randomUUID();
        DistributedTransaction tx = new DistributedTransaction(txId, cellId, DistributedTransaction.Role.COORDINATOR);
        IamPrincipal principal = IamContext.currentPrincipal();
        if (principal != null && principal.subject() != null && !principal.subject().isBlank()) {
            tx.setOwnerSubject(principal.subject());
        }
        appendWal(TxWalRecord.RecordType.TX_BEGIN, tx);
        transactions.put(txId, tx);
        return tx;
    }

    public DistributedTransaction enlist(String txId, String participantUri) {
        DistributedTransaction tx = require(txId);
        synchronized (tx) {
            requireCoordinator(tx);
            if (tx.addParticipant(participantUri)) {
                appendWal(TxWalRecord.RecordType.TX_ENLIST, tx);
            }
        }
        return tx;
    }

    public void enlistIfManaged(String txId, String participantUri) {
        if (txId == null || txId.isBlank() || participantUri == null || participantUri.isBlank()) {
            return;
        }
        DistributedTransaction tx = transactions.get(txId);
        if (tx == null) {
            return;
        }
        synchronized (tx) {
            if (tx.getRole() == DistributedTransaction.Role.COORDINATOR
                    && tx.getState() == DistributedTransaction.State.ACTIVE
                    && tx.addParticipant(participantUri)) {
                appendWal(TxWalRecord.RecordType.TX_ENLIST, tx);
            }
        }
    }

    public DistributedTransaction prepare(String txId) {
        DistributedTransaction tx = require(txId);
        synchronized (tx) {
            return prepareLocked(tx, txId);
        }
    }

    private DistributedTransaction prepareLocked(DistributedTransaction tx, String txId) {
        requireCoordinator(tx);
        if (tx.getState() != DistributedTransaction.State.ACTIVE) {
            throw new IllegalStateException("Cannot prepare transaction in state " + tx.getState());
        }

        if (branchManager != null) {
            tx.setXaBranches(branchManager.snapshotXaBranches(txId));
        }
        tx.markPreparing();
        appendWal(TxWalRecord.RecordType.TX_PREPARING, tx);

        List<String> preparedRemote = new ArrayList<>();
        boolean localPrepared = false;

        try {
            if (branchManager != null) {
                boolean localWrites = branchManager.prepare(txId);
                localPrepared = true;
                tx.setXaBranches(branchManager.snapshotXaBranches(txId));
                for (String p : tx.getParticipants()) {
                    if (isLocalBranchParticipant(p)) {
                        tx.setParticipantState(p, localWrites
                                ? DistributedTransaction.ParticipantStatus.PREPARED
                                : DistributedTransaction.ParticipantStatus.READ_ONLY);
                    }
                }
            }

            for (String participant : tx.getParticipants()) {
                if (isLocalParticipant(participant)) {
                    if (branchManager == null) {
                        tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.PREPARED);
                    }
                    continue;
                }
                if (peerClient != null) {
                    PeerCellClient.ParticipantPhaseResponse resp = peerClient.sendTxParticipantPhase(participant, txId, "prepare");
                    if (!resp.ok()) {
                        tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.FAILED);
                        String reason = "Participant '" + participant + "' prepare failed: " + resp.message();
                        abortAfterPrepareFailure(tx, txId, localPrepared, preparedRemote, reason);
                        throw new IllegalStateException(reason);
                    }
                    boolean readOnly = "READ_ONLY".equalsIgnoreCase(resp.vote());
                    tx.setParticipantState(participant, readOnly
                            ? DistributedTransaction.ParticipantStatus.READ_ONLY
                            : DistributedTransaction.ParticipantStatus.PREPARED);
                    if (!readOnly) {
                        preparedRemote.add(participant);
                    }
                } else {
                    tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.PREPARED);
                }
            }

            tx.markPrepared();
            appendWal(TxWalRecord.RecordType.TX_PREPARED, tx);
            return tx;
        } catch (RuntimeException e) {
            if (tx.getState() != DistributedTransaction.State.ROLLED_BACK
                    && tx.getState() != DistributedTransaction.State.ROLLING_BACK) {
                abortAfterPrepareFailure(tx, txId, localPrepared, preparedRemote, e.getMessage());
            }
            throw e;
        }
    }

    public DistributedTransaction commit(String txId) {
        DistributedTransaction tx = require(txId);
        synchronized (tx) {
            requireCoordinator(tx);
            if (tx.getState() == DistributedTransaction.State.COMMITTED) {
                return tx;
            }
            if (tx.getState() == DistributedTransaction.State.ROLLED_BACK
                    || tx.getState() == DistributedTransaction.State.ROLLING_BACK) {
                throw new IllegalStateException("Cannot commit transaction in state " + tx.getState() + ": " + txId);
            }
            if (tx.getState() == DistributedTransaction.State.ACTIVE) {
                prepareLocked(tx, txId);
            }
            if (tx.getState() == DistributedTransaction.State.PREPARED) {
                if (branchManager != null && branchManager.hasBranches(txId)) {
                    tx.setXaBranches(branchManager.snapshotXaBranches(txId));
                }
                tx.markCommitting();
                appendWal(TxWalRecord.RecordType.TX_COMMITTING, tx);
                BiConsumer<String, DistributedTransaction.State> hook = beforePhase2Hook;
                if (hook != null) {
                    hook.accept(txId, DistributedTransaction.State.COMMITTING);
                }
            }
            return completeCommitLocked(tx, true);
        }
    }

    private DistributedTransaction completeCommitLocked(DistributedTransaction tx, boolean throwOnFailure) {
        String txId = tx.getTxId();
        RuntimeException commitError = null;

        boolean hasLiveLocal = branchManager != null && branchManager.hasBranches(txId);
        boolean hasUncommittedLocal = hasUncommittedLocalParticipant(tx);
        boolean hasPendingRemote = hasPendingRemoteParticipant(tx);

        if (hasLiveLocal) {
            try {
                branchManager.commit(txId);
                for (String p : tx.getParticipants()) {
                    if (isLocalBranchParticipant(p)
                            && tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.COMMITTED);
                    }
                }
                if (hasPendingRemote) {
                    appendWal(TxWalRecord.RecordType.TX_PARTICIPANT_UPDATE, tx);
                }
            } catch (RuntimeException e) {
                for (String p : tx.getParticipants()) {
                    if (isLocalBranchParticipant(p)
                            && tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.FAILED);
                    }
                }
                commitError = e;
            }
        } else if (branchManager != null && !tx.getXaBranches().isEmpty() && hasUncommittedLocal) {
            TxBranchManager.RecoveryBranchOutcome outcome = branchManager.commitRecoveredXaBranches(txId, tx.getXaBranches());
            for (String dsId : outcome.resolvedDatasources()) {
                String p = "local:" + dsId;
                if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.COMMITTED);
                }
            }
            for (Map.Entry<String, String> fail : outcome.failedDatasources().entrySet()) {
                tx.setParticipantState("local:" + fail.getKey(), DistributedTransaction.ParticipantStatus.FAILED);
            }
            if (outcome.hasFailures()) {
                commitError = new IllegalStateException("2PC XA commit recovery failed: " + outcome.failedDatasources());
            } else if (hasPendingRemote) {
                appendWal(TxWalRecord.RecordType.TX_PARTICIPANT_UPDATE, tx);
            }
        }

        List<String> participants = new ArrayList<>(tx.getParticipants());
        Map<String, DistributedTransaction.ParticipantStatus> states = tx.getParticipantStates();
        for (int i = 0; i < participants.size(); i++) {
            String participant = participants.get(i);
            if (isLocalParticipant(participant)) {
                if (branchManager == null) {
                    tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.COMMITTED);
                }
                continue;
            }
            DistributedTransaction.ParticipantStatus currentStatus = states.get(participant);
            if (currentStatus == DistributedTransaction.ParticipantStatus.READ_ONLY
                    || currentStatus == DistributedTransaction.ParticipantStatus.COMMITTED) {
                continue;
            }
            if (peerClient != null) {
                PeerCellClient.ParticipantPhaseResponse resp = peerClient.sendTxParticipantPhase(participant, txId, "commit");
                if (!resp.ok()) {
                    tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.FAILED);
                    if (commitError == null) {
                        commitError = new IllegalStateException(
                                "2PC commit failed on participant '" + participant + "': " + resp.message());
                    }
                } else {
                    tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.COMMITTED);
                    if (i < participants.size() - 1) {
                        appendWal(TxWalRecord.RecordType.TX_PARTICIPANT_UPDATE, tx);
                    }
                }
            } else {
                tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.COMMITTED);
            }
        }

        if (commitError != null) {
            // Once Phase 2 COMMITTING is durable, never downgrade to ROLLED_BACK.
            tx.setFailureReason("Phase 2 commit pending recovery: " + commitError.getMessage());
            appendWal(TxWalRecord.RecordType.TX_COMMITTING, tx);
            if (throwOnFailure) {
                throw commitError;
            }
            return tx;
        }

        tx.markCommitted();
        appendWal(TxWalRecord.RecordType.TX_COMMITTED, tx);
        if (eventBus != null) {
            eventBus.publish("TX_COMMITTED", null, null, null, null, txId);
        }
        return tx;
    }

    public DistributedTransaction rollback(String txId) {
        DistributedTransaction tx = require(txId);
        synchronized (tx) {
            requireCoordinator(tx);
            if (tx.getState() == DistributedTransaction.State.ROLLED_BACK) {
                return tx;
            }
            if (tx.getState() == DistributedTransaction.State.COMMITTED
                    || tx.getState() == DistributedTransaction.State.COMMITTING) {
                throw new IllegalStateException("Cannot rollback transaction in state " + tx.getState() + ": " + txId);
            }
            boolean requireRemoteConfirm = tx.getState() == DistributedTransaction.State.PREPARING
                    || tx.getState() == DistributedTransaction.State.PREPARED
                    || tx.getState() == DistributedTransaction.State.ROLLING_BACK;
            if (tx.getState() != DistributedTransaction.State.ROLLING_BACK) {
                if (branchManager != null && branchManager.hasBranches(txId)) {
                    tx.setXaBranches(branchManager.snapshotXaBranches(txId));
                }
                tx.markRollingBack(tx.getFailureReason());
                appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);
                BiConsumer<String, DistributedTransaction.State> hook = beforePhase2Hook;
                if (hook != null) {
                    hook.accept(txId, DistributedTransaction.State.ROLLING_BACK);
                }
            }
            return completeRollbackLocked(tx, tx.getFailureReason(), requireRemoteConfirm, true);
        }
    }

    private DistributedTransaction completeRollbackLocked(
            DistributedTransaction tx,
            String reason,
            boolean requireRemoteConfirm,
            boolean throwOnFailure) {
        String txId = tx.getTxId();
        RuntimeException rollbackError = null;

        boolean hasLiveLocal = branchManager != null && branchManager.hasBranches(txId);
        boolean hasUnrolledLocal = hasUnrolledBackLocalParticipant(tx);

        if (hasLiveLocal) {
            try {
                branchManager.rollback(txId);
                for (String p : tx.getParticipants()) {
                    if (isLocalBranchParticipant(p)
                            && tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                    }
                }
            } catch (RuntimeException e) {
                for (String p : tx.getParticipants()) {
                    if (isLocalBranchParticipant(p)
                            && tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.FAILED);
                    }
                }
                rollbackError = e;
            }
        } else if (branchManager != null && !tx.getXaBranches().isEmpty() && hasUnrolledLocal) {
            TxBranchManager.RecoveryBranchOutcome outcome = branchManager.rollbackRecoveredXaBranches(txId, tx.getXaBranches());
            for (String dsId : outcome.resolvedDatasources()) {
                String p = "local:" + dsId;
                if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                }
            }
            for (Map.Entry<String, String> fail : outcome.failedDatasources().entrySet()) {
                tx.setParticipantState("local:" + fail.getKey(), DistributedTransaction.ParticipantStatus.FAILED);
            }
            if (outcome.hasFailures()) {
                rollbackError = new IllegalStateException("2PC XA rollback recovery failed: " + outcome.failedDatasources());
            }
        }

        Map<String, DistributedTransaction.ParticipantStatus> states = tx.getParticipantStates();
        for (String participant : tx.getParticipants()) {
            if (isLocalParticipant(participant)) {
                if (branchManager == null) {
                    tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                }
                continue;
            }
            DistributedTransaction.ParticipantStatus currentStatus = states.get(participant);
            if (currentStatus == DistributedTransaction.ParticipantStatus.READ_ONLY
                    || currentStatus == DistributedTransaction.ParticipantStatus.ROLLED_BACK) {
                continue;
            }
            boolean mustConfirm = requireRemoteConfirm || currentStatus == DistributedTransaction.ParticipantStatus.PREPARED;
            if (peerClient != null) {
                try {
                    PeerCellClient.ParticipantPhaseResponse resp = peerClient.sendTxParticipantPhase(participant, txId, "rollback");
                    if (!resp.ok()) {
                        if (mustConfirm) {
                            tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.FAILED);
                            if (rollbackError == null) {
                                rollbackError = new IllegalStateException(
                                        "2PC rollback failed on participant '" + participant + "': " + resp.message());
                            }
                        } else {
                            log.warn("Best-effort rollback on participant '{}' for tx '{}' returned failure: {}",
                                    participant, txId, resp.message());
                            tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                        }
                    } else {
                        tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                    }
                } catch (Exception e) {
                    if (mustConfirm) {
                        tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.FAILED);
                        if (rollbackError == null) {
                            rollbackError = new IllegalStateException(
                                    "2PC rollback error on participant '" + participant + "': " + e.getMessage(), e);
                        }
                    } else {
                        log.warn("Error rolling back participant '{}' for tx '{}': {}", participant, txId, e.getMessage());
                        tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                    }
                }
            } else {
                tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
            }
        }

        if (rollbackError != null) {
            tx.setFailureReason(rollbackError.getMessage());
            appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);
            if (throwOnFailure) {
                throw rollbackError;
            }
            return tx;
        }

        tx.markRolledBack(reason);
        appendWal(TxWalRecord.RecordType.TX_ROLLED_BACK, tx);
        if (eventBus != null) {
            eventBus.publish("TX_ROLLED_BACK", null, null, null, null, txId);
        }
        return tx;
    }

    public TxWriteAheadLog.WalStats compactWal() {
        if (wal == null) {
            return new TxWriteAheadLog.WalStats(false, null, 0L, 0L, 0L, 0L, 0);
        }
        List<DistributedTransaction> retained = new ArrayList<>();
        List<DistributedTransaction> completed = new ArrayList<>();
        for (DistributedTransaction tx : List.copyOf(transactions.values())) {
            if (!tx.getState().isTerminal()) {
                retained.add(tx);
            } else {
                completed.add(tx);
            }
        }
        completed.sort(Comparator.comparing(DistributedTransaction::getCreatedAt).reversed());
        int keepCompleted = Math.min(completed.size(), COMPACT_RETAIN_COMPLETED);
        for (int i = 0; i < keepCompleted; i++) {
            retained.add(completed.get(i));
        }
        try {
            return wal.compact(retained);
        } catch (IOException e) {
            throw new IllegalStateException("Failed compacting 2PC WAL: " + e.getMessage(), e);
        }
    }

    public Map<String, Object> getWalStatusResponse() {
        List<DistributedTransaction> inDoubt = transactions.values().stream()
                .filter(tx -> !tx.getState().isTerminal())
                .sorted(Comparator.comparing(DistributedTransaction::getCreatedAt))
                .toList();
        TxWriteAheadLog.WalStats stats = wal == null
                ? new TxWriteAheadLog.WalStats(false, null, 0L, 0L, 0L, 0L, 0)
                : wal.stats();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", stats.enabled());
        out.put("walPath", stats.walPath());
        out.put("fileSizeBytes", stats.fileSizeBytes());
        out.put("recordCount", stats.recordCount());
        out.put("lastSequence", stats.lastSequence());
        out.put("corruptedTailBytesTruncated", stats.corruptedTailBytesTruncated());
        out.put("skippedCorruptRecords", stats.skippedCorruptRecords());
        out.put("inDoubtCount", inDoubt.size());
        out.put("inDoubtTransactions", inDoubt);
        out.put("lastRecoveryReport", lastRecoveryReport);
        return out;
    }

    private void periodicRecoveryTick() {
        try {
            boolean needsRecovery = false;
            for (DistributedTransaction tx : transactions.values()) {
                DistributedTransaction.State state = tx.getState();
                if (!state.isTerminal()
                        && (state == DistributedTransaction.State.COMMITTING
                        || state == DistributedTransaction.State.ROLLING_BACK
                        || tx.isRecoveredFromWal())) {
                    needsRecovery = true;
                    break;
                }
            }
            if (needsRecovery) {
                recoverInDoubt();
            }
        } catch (Throwable t) {
            log.debug("Periodic 2PC recovery pass failed: {}", t.getMessage());
        }
    }

    private void evictExpiredAndCompleted() {
        try {
            Instant cutoff = Instant.now().minus(TX_IDLE_TIMEOUT);
            List<DistributedTransaction> completed = new ArrayList<>();
            for (DistributedTransaction tx : List.copyOf(transactions.values())) {
                if (tx.getRole() == DistributedTransaction.Role.COORDINATOR
                        && !tx.isRecoveredFromWal()
                        && tx.getState() == DistributedTransaction.State.ACTIVE
                        && tx.getCreatedAt().isBefore(cutoff)) {
                    try {
                        rollback(tx.getTxId());
                    } catch (Exception e) {
                        log.debug("Idle tx reaper rollback skipped for '{}': {}", tx.getTxId(), e.getMessage());
                    }
                }
                if (tx.getState().isTerminal()) {
                    completed.add(tx);
                }
            }
            if (completed.size() > MAX_COMPLETED_HISTORY) {
                completed.sort(Comparator.comparing(DistributedTransaction::getCreatedAt));
                int toRemove = completed.size() - MAX_COMPLETED_HISTORY;
                for (int i = 0; i < toRemove; i++) {
                    transactions.remove(completed.get(i).getTxId());
                }
            }
            if (wal != null && wal.shouldCompact()) {
                compactWal();
            }
        } catch (Throwable t) {
            log.debug("Transaction reaper pass failed: {}", t.getMessage());
        }
    }

    @Override
    public void close() {
        reaper.shutdownNow();
        if (wal != null) {
            wal.close();
        }
    }

    // ==================== Participant-side 2PC Callbacks ====================

    public Map<String, Object> prepareParticipant(String txId, String coordinatorCellId) {
        ensureReaperStarted();
        DistributedTransaction existing = transactions.get(txId);
        if (existing == null && (branchManager == null || !branchManager.hasBranches(txId))) {
            if (branchManager != null) {
                // Checks failedTransactions even when no local JDBC/XA branch was opened on this participant.
                branchManager.prepare(txId);
            }
            return participantResponse(txId, "READ_ONLY", "READ_ONLY");
        }
        String effectiveCoordinator = (coordinatorCellId == null || coordinatorCellId.isBlank())
                ? UNKNOWN_COORDINATOR
                : coordinatorCellId.trim();
        DistributedTransaction tx = transactions.computeIfAbsent(
                txId,
                id -> new DistributedTransaction(id, effectiveCoordinator, DistributedTransaction.Role.PARTICIPANT));
        synchronized (tx) {
            if (tx.getRole() == DistributedTransaction.Role.COORDINATOR) {
                throw new IllegalStateException(
                        "Transaction '" + txId + "' is coordinated locally and cannot also run as a remote participant");
            }
            if (tx.getState() == DistributedTransaction.State.PREPARED) {
                return participantResponse(txId, "PREPARED", "PREPARED");
            }
            if (tx.getState() == DistributedTransaction.State.COMMITTED) {
                boolean allReadOnly = tx.getParticipantStates().values().stream()
                        .allMatch(s -> s == DistributedTransaction.ParticipantStatus.READ_ONLY);
                if (allReadOnly) {
                    return participantResponse(txId, "READ_ONLY", "READ_ONLY");
                }
                throw new IllegalStateException("Participant transaction already committed: " + txId);
            }
            if (tx.getState() == DistributedTransaction.State.ROLLED_BACK
                    || tx.getState() == DistributedTransaction.State.ROLLING_BACK) {
                throw new IllegalStateException("Participant transaction rolled back: " + txId);
            }
            if (branchManager == null || !branchManager.hasBranches(txId)) {
                return participantResponse(txId, "READ_ONLY", "READ_ONLY");
            }
            for (String dsId : branchManager.listActiveDatasourceIds(txId)) {
                tx.addParticipant("local:" + dsId);
            }
            tx.setXaBranches(branchManager.snapshotXaBranches(txId));
            tx.markPreparing();
            appendWal(TxWalRecord.RecordType.TX_PREPARING, tx);

            boolean hasWrites;
            try {
                hasWrites = branchManager.prepare(txId);
            } catch (RuntimeException e) {
                tx.markRolledBack(e.getMessage());
                appendWal(TxWalRecord.RecordType.TX_ROLLED_BACK, tx);
                throw e;
            }
            tx.setXaBranches(branchManager.snapshotXaBranches(txId));
            if (hasWrites) {
                for (String p : tx.getParticipants()) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.PREPARED);
                }
                tx.markPrepared();
                appendWal(TxWalRecord.RecordType.TX_PREPARED, tx);
                return participantResponse(txId, "PREPARED", "PREPARED");
            } else {
                for (String p : tx.getParticipants()) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.READ_ONLY);
                }
                tx.markCommitted();
                appendWal(TxWalRecord.RecordType.TX_COMMITTED, tx);
                return participantResponse(txId, "READ_ONLY", "READ_ONLY");
            }
        }
    }

    public Map<String, Object> commitParticipant(String txId) {
        DistributedTransaction tx = transactions.get(txId);
        if (tx == null) {
            boolean hadBranches = branchManager != null && branchManager.hasBranches(txId);
            if (branchManager != null) {
                branchManager.commit(txId);
            }
            if (hadBranches && eventBus != null) {
                eventBus.publish("TX_COMMITTED", null, null, null, null, txId);
            }
            return participantResponse(txId, "COMMITTED", "COMMITTED");
        }
        synchronized (tx) {
            if (tx.getRole() == DistributedTransaction.Role.COORDINATOR) {
                throw new IllegalStateException(
                        "Transaction '" + txId + "' is coordinated locally and cannot also run as a remote participant");
            }
            if (tx.getState() == DistributedTransaction.State.COMMITTED) {
                return participantResponse(txId, "COMMITTED", "COMMITTED");
            }
            if (tx.getState() == DistributedTransaction.State.ROLLED_BACK
                    || tx.getState() == DistributedTransaction.State.ROLLING_BACK) {
                throw new IllegalStateException("Cannot commit rolled back participant transaction: " + txId);
            }
            if (branchManager != null && branchManager.hasBranches(txId)) {
                tx.setXaBranches(branchManager.snapshotXaBranches(txId));
            }
            tx.markCommitting();
            appendWal(TxWalRecord.RecordType.TX_COMMITTING, tx);
            completeParticipantCommitLocked(tx, true);
            return participantResponse(txId, "COMMITTED", "COMMITTED");
        }
    }

    private void completeParticipantCommitLocked(DistributedTransaction tx, boolean throwOnFailure) {
        String txId = tx.getTxId();
        boolean hadWork = false;
        RuntimeException commitError = null;
        if (branchManager != null && branchManager.hasBranches(txId)) {
            hadWork = true;
            try {
                branchManager.commit(txId);
                for (String p : tx.getParticipants()) {
                    if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.COMMITTED);
                    }
                }
            } catch (RuntimeException e) {
                for (String p : tx.getParticipants()) {
                    if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.FAILED);
                    }
                }
                commitError = e;
            }
        } else if (branchManager != null && !tx.getXaBranches().isEmpty()) {
            hadWork = true;
            TxBranchManager.RecoveryBranchOutcome outcome = branchManager.commitRecoveredXaBranches(txId, tx.getXaBranches());
            for (String dsId : outcome.resolvedDatasources()) {
                String p = "local:" + dsId;
                if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.COMMITTED);
                }
            }
            for (Map.Entry<String, String> fail : outcome.failedDatasources().entrySet()) {
                tx.setParticipantState("local:" + fail.getKey(), DistributedTransaction.ParticipantStatus.FAILED);
            }
            if (outcome.hasFailures()) {
                commitError = new IllegalStateException("Participant XA commit recovery failed: " + outcome.failedDatasources());
            }
        } else {
            for (String p : tx.getParticipants()) {
                if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.COMMITTED);
                }
            }
        }

        if (commitError != null) {
            tx.setFailureReason(commitError.getMessage());
            appendWal(TxWalRecord.RecordType.TX_COMMITTING, tx);
            if (throwOnFailure) {
                throw commitError;
            }
            return;
        }
        tx.markCommitted();
        appendWal(TxWalRecord.RecordType.TX_COMMITTED, tx);
        if (hadWork && eventBus != null) {
            eventBus.publish("TX_COMMITTED", null, null, null, null, txId);
        }
    }

    public Map<String, Object> rollbackParticipant(String txId) {
        DistributedTransaction tx = transactions.get(txId);
        if (tx == null) {
            if (branchManager != null) {
                branchManager.rollback(txId);
            }
            return participantResponse(txId, "ROLLED_BACK", "ROLLED_BACK");
        }
        synchronized (tx) {
            if (tx.getRole() == DistributedTransaction.Role.COORDINATOR) {
                throw new IllegalStateException(
                        "Transaction '" + txId + "' is coordinated locally and cannot also run as a remote participant");
            }
            if (tx.getState() == DistributedTransaction.State.ROLLED_BACK) {
                return participantResponse(txId, "ROLLED_BACK", "ROLLED_BACK");
            }
            if (tx.getState() == DistributedTransaction.State.COMMITTED
                    || tx.getState() == DistributedTransaction.State.COMMITTING) {
                throw new IllegalStateException("Cannot rollback committed/committing participant transaction: " + txId);
            }
            if (branchManager != null && branchManager.hasBranches(txId)) {
                tx.setXaBranches(branchManager.snapshotXaBranches(txId));
            }
            tx.markRollingBack(tx.getFailureReason());
            appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);
            completeParticipantRollbackLocked(tx, tx.getFailureReason(), true);
            return participantResponse(txId, "ROLLED_BACK", "ROLLED_BACK");
        }
    }

    private void completeParticipantRollbackLocked(DistributedTransaction tx, String reason, boolean throwOnFailure) {
        String txId = tx.getTxId();
        RuntimeException rollbackError = null;
        if (branchManager != null && branchManager.hasBranches(txId)) {
            try {
                branchManager.rollback(txId);
                for (String p : tx.getParticipants()) {
                    if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                    }
                }
            } catch (RuntimeException e) {
                for (String p : tx.getParticipants()) {
                    if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.FAILED);
                    }
                }
                rollbackError = e;
            }
        } else if (branchManager != null && !tx.getXaBranches().isEmpty()) {
            TxBranchManager.RecoveryBranchOutcome outcome = branchManager.rollbackRecoveredXaBranches(txId, tx.getXaBranches());
            for (String dsId : outcome.resolvedDatasources()) {
                String p = "local:" + dsId;
                if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                }
            }
            for (Map.Entry<String, String> fail : outcome.failedDatasources().entrySet()) {
                tx.setParticipantState("local:" + fail.getKey(), DistributedTransaction.ParticipantStatus.FAILED);
            }
            if (outcome.hasFailures()) {
                rollbackError = new IllegalStateException("Participant XA rollback recovery failed: " + outcome.failedDatasources());
            }
        } else {
            for (String p : tx.getParticipants()) {
                if (tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                }
            }
        }

        if (rollbackError != null) {
            tx.setFailureReason(rollbackError.getMessage());
            appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);
            if (throwOnFailure) {
                throw rollbackError;
            }
            return;
        }
        tx.markRolledBack(reason);
        appendWal(TxWalRecord.RecordType.TX_ROLLED_BACK, tx);
        if (eventBus != null) {
            eventBus.publish("TX_ROLLED_BACK", null, null, null, null, txId);
        }
    }

    public void abortParticipant(String txId, String reason) {
        if (branchManager != null) {
            branchManager.markFailed(txId, reason);
        }
    }

    public DistributedTransaction get(String txId) {
        return require(txId);
    }

    public List<DistributedTransaction> listAll() {
        return List.copyOf(transactions.values());
    }

    private void abortAfterPrepareFailure(
            DistributedTransaction tx,
            String txId,
            boolean localPrepared,
            List<String> preparedRemote,
            String reason) {
        tx.markRollingBack(reason);
        appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);

        boolean remoteRollbackFailed = false;
        if (branchManager != null && (localPrepared || branchManager.hasBranches(txId))) {
            try {
                branchManager.rollback(txId);
            } catch (Exception e) {
                log.warn("Cleanup rollback failed for local tx '{}': {}", txId, e.getMessage());
            }
            for (String p : tx.getParticipants()) {
                if (isLocalBranchParticipant(p)
                        && tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.FAILED) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                }
            }
        }
        if (peerClient != null) {
            for (String remote : preparedRemote) {
                try {
                    PeerCellClient.ParticipantPhaseResponse resp = peerClient.sendTxParticipantPhase(remote, txId, "rollback");
                    if (resp.ok()) {
                        tx.setParticipantState(remote, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                    } else {
                        remoteRollbackFailed = true;
                        tx.setParticipantState(remote, DistributedTransaction.ParticipantStatus.FAILED);
                        log.warn("Cleanup rollback rejected by peer '{}' for tx '{}': {}", remote, txId, resp.message());
                    }
                } catch (Exception e) {
                    remoteRollbackFailed = true;
                    tx.setParticipantState(remote, DistributedTransaction.ParticipantStatus.FAILED);
                    log.warn("Cleanup rollback threw error on peer '{}' for tx '{}': {}", remote, txId, e.getMessage());
                }
            }
        }
        if (remoteRollbackFailed) {
            tx.setFailureReason(reason);
            appendWal(TxWalRecord.RecordType.TX_ROLLING_BACK, tx);
            return;
        }
        tx.markRolledBack(reason);
        appendWal(TxWalRecord.RecordType.TX_ROLLED_BACK, tx);
        if (eventBus != null) {
            eventBus.publish("TX_ROLLED_BACK", null, null, null, null, txId);
        }
    }

    private Map<String, Integer> findUntrackedXaBranchCounts() {
        if (branchManager == null) {
            return Map.of();
        }
        Map<String, List<Xid>> rmBranches = branchManager.scanInDoubtXaBranches();
        if (rmBranches.isEmpty()) {
            return Map.of();
        }
        List<Xid> trackedXids = new ArrayList<>();
        for (DistributedTransaction tx : transactions.values()) {
            for (XaBranchRecord rec : tx.getXaBranches()) {
                trackedXids.add(rec.toXid());
            }
            for (XaBranchRecord rec : branchManager.snapshotXaBranches(tx.getTxId())) {
                trackedXids.add(rec.toXid());
            }
        }
        Map<String, Integer> untracked = new LinkedHashMap<>();
        for (Map.Entry<String, List<Xid>> entry : rmBranches.entrySet()) {
            int count = 0;
            for (Xid rmXid : entry.getValue()) {
                boolean matched = false;
                for (Xid tracked : trackedXids) {
                    if (TxBranchManager.xidEquals(rmXid, tracked)) {
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    count++;
                }
            }
            if (count > 0) {
                untracked.put(entry.getKey(), count);
            }
        }
        return untracked;
    }

    private boolean hasUncommittedLocalParticipant(DistributedTransaction tx) {
        for (Map.Entry<String, DistributedTransaction.ParticipantStatus> e : tx.getParticipantStates().entrySet()) {
            if (isLocalBranchParticipant(e.getKey())
                    && e.getValue() != DistributedTransaction.ParticipantStatus.COMMITTED
                    && e.getValue() != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                return true;
            }
        }
        return false;
    }

    private boolean hasUnrolledBackLocalParticipant(DistributedTransaction tx) {
        for (Map.Entry<String, DistributedTransaction.ParticipantStatus> e : tx.getParticipantStates().entrySet()) {
            if (isLocalBranchParticipant(e.getKey())
                    && e.getValue() != DistributedTransaction.ParticipantStatus.ROLLED_BACK
                    && e.getValue() != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                return true;
            }
        }
        return false;
    }

    private boolean hasPendingRemoteParticipant(DistributedTransaction tx) {
        for (Map.Entry<String, DistributedTransaction.ParticipantStatus> e : tx.getParticipantStates().entrySet()) {
            if (!isLocalParticipant(e.getKey())
                    && e.getValue() != DistributedTransaction.ParticipantStatus.COMMITTED
                    && e.getValue() != DistributedTransaction.ParticipantStatus.READ_ONLY) {
                return true;
            }
        }
        return false;
    }

    private void appendWal(TxWalRecord.RecordType type, DistributedTransaction tx) {
        if (wal == null) {
            return;
        }
        try {
            wal.append(type, tx);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Failed writing 2PC WAL record " + type + " for tx '" + tx.getTxId() + "': " + e.getMessage(), e);
        }
    }

    private Map<String, Object> participantResponse(String txId, String vote, String status) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("txId", txId);
        out.put("cellId", cellId);
        out.put("vote", vote);
        out.put("status", status);
        return out;
    }

    private void requireCoordinator(DistributedTransaction tx) {
        if (tx.getRole() != DistributedTransaction.Role.COORDINATOR) {
            throw new IllegalStateException(
                    "Transaction '" + tx.getTxId() + "' is a participant record and cannot execute coordinator operations");
        }
    }

    private boolean isLocalBranchParticipant(String participantUri) {
        return participantUri != null && participantUri.startsWith("local:");
    }

    private boolean isLocalParticipant(String participantUri) {
        return isLocalBranchParticipant(participantUri)
                || (cellId != null && cellId.equalsIgnoreCase(participantUri));
    }

    private DistributedTransaction require(String txId) {
        DistributedTransaction tx = transactions.get(txId);
        if (tx == null) {
            throw new IllegalArgumentException("Unknown transaction: " + txId);
        }
        return tx;
    }
}
