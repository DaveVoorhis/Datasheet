package org.reldb.datasheet.cell.engine.tx;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight Two-Phase Commit (2PC) coordinator hosted on each Cell.
 *
 * <p>Distributed transactions are opt-in: operations outside a transaction follow
 * eventual consistency across Cells, while enlisted operations coordinate prepare/commit/rollback
 * through this service.</p>
 */
public class TransactionCoordinator {

    private final String cellId;
    private final Map<String, DistributedTransaction> transactions = new ConcurrentHashMap<>();

    public TransactionCoordinator(String cellId) {
        this.cellId = cellId;
    }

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

    public DistributedTransaction prepare(String txId) {
        DistributedTransaction tx = require(txId);
        tx.markPrepared();
        return tx;
    }

    public DistributedTransaction commit(String txId) {
        DistributedTransaction tx = require(txId);
        tx.markCommitted();
        return tx;
    }

    public DistributedTransaction rollback(String txId) {
        DistributedTransaction tx = require(txId);
        tx.markRolledBack();
        return tx;
    }

    public DistributedTransaction get(String txId) {
        return require(txId);
    }

    public List<DistributedTransaction> listAll() {
        return List.copyOf(transactions.values());
    }

    private DistributedTransaction require(String txId) {
        DistributedTransaction tx = transactions.get(txId);
        if (tx == null) {
            throw new IllegalArgumentException("Unknown transaction: " + txId);
        }
        return tx;
    }
}
