package org.reldb.datasheet.cell.engine.tx;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.stream.GridEventBus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Two-Phase Commit (2PC) coordinator and participant handler hosted on each Cell.
 *
 * <p>Coordinates both local {@link TxBranchManager} JDBC/{@code XAResource} branches
 * and remote peer Cells via {@code /api/v1/transactions/participant/:txId/{prepare,commit,rollback}}.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class TransactionCoordinator {

    private final String cellId;
    private final Map<String, DistributedTransaction> transactions = new ConcurrentHashMap<>();
    @Setter
    private volatile PeerCellClient peerClient;
    @Setter
    private volatile TxBranchManager branchManager;
    @Setter
    private volatile GridEventBus eventBus;

    public DistributedTransaction begin() {
        String txId = "tx-" + UUID.randomUUID();
        DistributedTransaction tx = new DistributedTransaction(txId, cellId);
        transactions.put(txId, tx);
        return tx;
    }

    public DistributedTransaction enlist(String txId, String participantUri) {
        DistributedTransaction tx = require(txId);
        tx.addParticipant(participantUri);
        return tx;
    }

    public void enlistIfManaged(String txId, String participantUri) {
        if (txId == null || txId.isBlank() || participantUri == null || participantUri.isBlank()) {
            return;
        }
        DistributedTransaction tx = transactions.get(txId);
        if (tx != null && tx.getState() == DistributedTransaction.State.ACTIVE) {
            tx.addParticipant(participantUri);
        }
    }

    public DistributedTransaction prepare(String txId) {
        DistributedTransaction tx = require(txId);
        if (tx.getState() != DistributedTransaction.State.ACTIVE) {
            throw new IllegalStateException("Cannot prepare transaction in state " + tx.getState());
        }

        List<String> preparedRemote = new ArrayList<>();
        boolean localPrepared = false;

        try {
            if (branchManager != null) {
                boolean localWrites = branchManager.prepare(txId);
                localPrepared = true;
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
            return tx;
        } catch (RuntimeException e) {
            if (tx.getState() != DistributedTransaction.State.ROLLED_BACK) {
                abortAfterPrepareFailure(tx, txId, localPrepared, preparedRemote, e.getMessage());
            }
            throw e;
        }
    }

    public DistributedTransaction commit(String txId) {
        DistributedTransaction tx = require(txId);
        if (tx.getState() == DistributedTransaction.State.COMMITTED) {
            return tx;
        }
        if (tx.getState() == DistributedTransaction.State.ROLLED_BACK) {
            throw new IllegalStateException("Cannot commit rolled back transaction: " + txId);
        }
        if (tx.getState() == DistributedTransaction.State.ACTIVE) {
            prepare(txId);
        }

        RuntimeException commitError = null;
        if (branchManager != null) {
            try {
                branchManager.commit(txId);
                for (String p : tx.getParticipants()) {
                    if (isLocalBranchParticipant(p)) {
                        tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.COMMITTED);
                    }
                }
            } catch (RuntimeException e) {
                commitError = e;
            }
        }

        Map<String, DistributedTransaction.ParticipantStatus> states = tx.getParticipantStates();
        for (String participant : tx.getParticipants()) {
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
                }
            } else {
                tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.COMMITTED);
            }
        }

        if (commitError != null) {
            throw commitError;
        }
        tx.markCommitted();
        if (eventBus != null) {
            eventBus.publish("TX_COMMITTED", null, null, null, null, txId);
        }
        return tx;
    }

    public DistributedTransaction rollback(String txId) {
        DistributedTransaction tx = require(txId);
        if (tx.getState() == DistributedTransaction.State.ROLLED_BACK) {
            return tx;
        }
        if (branchManager != null) {
            branchManager.rollback(txId);
        }
        for (String participant : tx.getParticipants()) {
            if (!isLocalParticipant(participant) && peerClient != null) {
                try {
                    peerClient.sendTxParticipantPhase(participant, txId, "rollback");
                } catch (Exception e) {
                    log.warn("Error rolling back participant '{}' for tx '{}': {}", participant, txId, e.getMessage());
                }
            }
            tx.setParticipantState(participant, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
        }
        tx.markRolledBack();
        if (eventBus != null) {
            eventBus.publish("TX_ROLLED_BACK", null, null, null, null, txId);
        }
        return tx;
    }

    // ==================== Participant-side 2PC Callbacks ====================

    public Map<String, Object> prepareParticipant(String txId) {
        String vote = "READ_ONLY";
        if (branchManager != null) {
            boolean hasWrites = branchManager.prepare(txId);
            vote = hasWrites ? "PREPARED" : "READ_ONLY";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("txId", txId);
        out.put("cellId", cellId);
        out.put("vote", vote);
        out.put("status", vote);
        return out;
    }

    public Map<String, Object> commitParticipant(String txId) {
        boolean hadBranches = branchManager != null && branchManager.hasBranches(txId);
        if (branchManager != null) {
            branchManager.commit(txId);
        }
        if (hadBranches && eventBus != null) {
            eventBus.publish("TX_COMMITTED", null, null, null, null, txId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("txId", txId);
        out.put("cellId", cellId);
        out.put("status", "COMMITTED");
        out.put("vote", "COMMITTED");
        return out;
    }

    public Map<String, Object> rollbackParticipant(String txId) {
        if (branchManager != null) {
            branchManager.rollback(txId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("txId", txId);
        out.put("cellId", cellId);
        out.put("status", "ROLLED_BACK");
        out.put("vote", "ROLLED_BACK");
        return out;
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
        if (branchManager != null && (localPrepared || branchManager.hasBranches(txId))) {
            try {
                branchManager.rollback(txId);
            } catch (Exception e) {
                log.warn("Cleanup rollback failed for local tx '{}': {}", txId, e.getMessage());
            }
            for (String p : tx.getParticipants()) {
                if (isLocalBranchParticipant(p) && tx.getParticipantStates().get(p) != DistributedTransaction.ParticipantStatus.FAILED) {
                    tx.setParticipantState(p, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                }
            }
        }
        if (peerClient != null) {
            for (String remote : preparedRemote) {
                try {
                    peerClient.sendTxParticipantPhase(remote, txId, "rollback");
                    tx.setParticipantState(remote, DistributedTransaction.ParticipantStatus.ROLLED_BACK);
                } catch (Exception e) {
                    log.warn("Cleanup rollback failed on peer '{}' for tx '{}': {}", remote, txId, e.getMessage());
                }
            }
        }
        tx.markRolledBack(reason);
        if (eventBus != null) {
            eventBus.publish("TX_ROLLED_BACK", null, null, null, null, txId);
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
