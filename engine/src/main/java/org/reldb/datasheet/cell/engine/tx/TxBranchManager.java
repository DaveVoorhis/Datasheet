package org.reldb.datasheet.cell.engine.tx;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;

import javax.sql.XAConnection;
import javax.transaction.xa.XAException;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages per-transaction JDBC ({@code setAutoCommit(false)}) and {@link XAResource}
 * transaction branches across local datasources for true Two-Phase Commit (2PC)
 * prepare / commit / rollback semantics.
 */
@Slf4j
@RequiredArgsConstructor
public class TxBranchManager implements AutoCloseable {

    private static final int FORMAT_ID = 0x44535458; // "DSTX"

    private static final class Branch {
        final String datasourceId;
        final Connection connection;
        final XAConnection xaConnection;
        final XAResource xaResource;
        final Xid xid;
        boolean writePerformed;
        boolean xaEnded;
        boolean prepared;
        boolean xaReadOnly;

        Branch(
                String datasourceId,
                Connection connection,
                XAConnection xaConnection,
                XAResource xaResource,
                Xid xid,
                boolean writePerformed) {
            this.datasourceId = datasourceId;
            this.connection = connection;
            this.xaConnection = xaConnection;
            this.xaResource = xaResource;
            this.xid = xid;
            this.writePerformed = writePerformed;
        }
    }

    private record SimpleXid(int formatId, byte[] globalTransactionId, byte[] branchQualifier) implements Xid {
        @Override
        public int getFormatId() {
            return formatId;
        }

        @Override
        public byte[] getGlobalTransactionId() {
            return globalTransactionId.clone();
        }

        @Override
        public byte[] getBranchQualifier() {
            return branchQualifier.clone();
        }
    }

    private final DatasourceCatalog catalog;
    private final Map<String, Map<String, Branch>> activeBranches = new ConcurrentHashMap<>();
    private final Map<String, String> failedTransactions = new ConcurrentHashMap<>();
    private final Map<String, Object> txLocks = new ConcurrentHashMap<>();

    private Object lockFor(String txId) {
        return txLocks.computeIfAbsent(txId, ignored -> new Object());
    }

    public Connection getOrEnlist(String txId, String datasourceId, boolean forWrite) throws SQLException {
        if (txId == null || txId.isBlank()) {
            throw new IllegalArgumentException("txId must not be blank");
        }
        synchronized (lockFor(txId)) {
            String failure = failedTransactions.get(txId);
            if (failure != null) {
                throw new IllegalStateException("Transaction '" + txId + "' is marked aborted: " + failure);
            }
            Map<String, Branch> txBranches = activeBranches.computeIfAbsent(txId, ignored -> new LinkedHashMap<>());
            Branch existing = txBranches.get(datasourceId);
            if (existing != null) {
                if (forWrite) {
                    existing.writePerformed = true;
                }
                return existing.connection;
            }

            Optional<XAConnection> xaOpt = catalog.openXAConnection(datasourceId);
            if (xaOpt.isPresent()) {
                XAConnection xaConn = xaOpt.get();
                try {
                    XAResource xaRes = xaConn.getXAResource();
                    Connection conn = xaConn.getConnection();
                    Xid xid = createXid(txId, datasourceId);
                    xaRes.start(xid, XAResource.TMNOFLAGS);
                    Branch branch = new Branch(datasourceId, conn, xaConn, xaRes, xid, forWrite);
                    txBranches.put(datasourceId, branch);
                    log.debug("Enlisted XA branch datasource='{}' on tx '{}'", datasourceId, txId);
                    return conn;
                } catch (XAException | SQLException | RuntimeException e) {
                    try {
                        xaConn.close();
                    } catch (SQLException ignored) {
                    }
                    throw new SQLException("Failed to enlist XA branch for datasource '" + datasourceId + "': " + e.getMessage(), e);
                }
            }

            Connection conn = catalog.getConnection(datasourceId);
            try {
                if (conn.getAutoCommit()) {
                    conn.setAutoCommit(false);
                }
                Branch branch = new Branch(datasourceId, conn, null, null, null, forWrite);
                txBranches.put(datasourceId, branch);
                log.debug("Enlisted JDBC local-tx branch datasource='{}' on tx '{}'", datasourceId, txId);
                return conn;
            } catch (SQLException | RuntimeException e) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                }
                throw e;
            }
        }
    }

    public void markFailed(String txId, String reason) {
        if (txId != null && !txId.isBlank()) {
            failedTransactions.put(txId, reason == null || reason.isBlank() ? "Aborted" : reason);
        }
    }

    public boolean hasBranches(String txId) {
        if (txId == null || txId.isBlank()) {
            return false;
        }
        synchronized (lockFor(txId)) {
            Map<String, Branch> branches = activeBranches.get(txId);
            return branches != null && !branches.isEmpty();
        }
    }

    /**
     * Prepares all enlisted local/XA branches for {@code txId}.
     * On failure, rolls back all branches of {@code txId} immediately so no connections/locks leak.
     *
     * @return {@code true} if at least one branch has pending writes; {@code false} if read-only / no branches.
     */
    public boolean prepare(String txId) {
        synchronized (lockFor(txId)) {
            String failure = failedTransactions.get(txId);
            if (failure != null) {
                rollbackUnlocked(txId);
                throw new IllegalStateException("Participant aborted for tx '" + txId + "': " + failure);
            }
            Map<String, Branch> branches = activeBranches.get(txId);
            if (branches == null || branches.isEmpty()) {
                return false;
            }
            boolean hasWrites = false;
            for (Branch branch : branches.values()) {
                try {
                    if (branch.xaResource != null) {
                        if (!branch.xaEnded) {
                            branch.xaResource.end(branch.xid, XAResource.TMSUCCESS);
                            branch.xaEnded = true;
                        }
                        if (!branch.prepared) {
                            int vote = branch.xaResource.prepare(branch.xid);
                            branch.prepared = true;
                            if (vote == XAResource.XA_RDONLY) {
                                branch.xaReadOnly = true;
                            } else {
                                hasWrites = true;
                            }
                        } else if (!branch.xaReadOnly) {
                            hasWrites = true;
                        }
                    } else {
                        if (branch.connection.isClosed()) {
                            throw new SQLException("JDBC transaction branch connection closed prematurely for " + branch.datasourceId);
                        }
                        branch.prepared = true;
                        if (branch.writePerformed) {
                            hasWrites = true;
                        }
                    }
                } catch (Exception e) {
                    String msg = e.getMessage() == null ? "Prepare failed" : e.getMessage();
                    rollbackUnlocked(txId);
                    failedTransactions.put(txId, msg);
                    throw new IllegalStateException(
                            "2PC prepare failed on datasource '" + branch.datasourceId + "' for tx '" + txId + "': " + msg,
                            e);
                }
            }
            return hasWrites;
        }
    }

    public void commit(String txId) {
        synchronized (lockFor(txId)) {
            Map<String, Branch> branches = activeBranches.remove(txId);
            failedTransactions.remove(txId);
            txLocks.remove(txId);
            if (branches == null || branches.isEmpty()) {
                return;
            }
            RuntimeException firstFailure = null;
            for (Branch branch : branches.values()) {
                try {
                    if (branch.xaResource != null) {
                        if (!branch.xaEnded) {
                            branch.xaResource.end(branch.xid, XAResource.TMSUCCESS);
                            branch.xaEnded = true;
                        }
                        if (!branch.xaReadOnly) {
                            branch.xaResource.commit(branch.xid, !branch.prepared);
                        }
                    } else {
                        if (branch.writePerformed) {
                            branch.connection.commit();
                        } else {
                            branch.connection.rollback();
                        }
                    }
                } catch (Exception e) {
                    if (firstFailure == null) {
                        firstFailure = new IllegalStateException(
                                "2PC commit failed on datasource '" + branch.datasourceId + "' for tx '" + txId + "': " + e.getMessage(),
                                e);
                    }
                } finally {
                    closeBranchQuietly(branch);
                }
            }
            if (firstFailure != null) {
                throw firstFailure;
            }
        }
    }

    public void rollback(String txId) {
        synchronized (lockFor(txId)) {
            rollbackUnlocked(txId);
            txLocks.remove(txId);
        }
    }

    private void rollbackUnlocked(String txId) {
        Map<String, Branch> branches = activeBranches.remove(txId);
        failedTransactions.remove(txId);
        if (branches == null || branches.isEmpty()) {
            return;
        }
        for (Branch branch : branches.values()) {
            try {
                if (branch.xaResource != null) {
                    if (!branch.xaEnded) {
                        try {
                            branch.xaResource.end(branch.xid, XAResource.TMFAIL);
                        } catch (XAException ignored) {
                            // Best-effort end before rollback
                        }
                        branch.xaEnded = true;
                    }
                    if (!branch.xaReadOnly) {
                        branch.xaResource.rollback(branch.xid);
                    }
                } else {
                    branch.connection.rollback();
                }
            } catch (Exception e) {
                log.warn("Error rolling back branch '{}' for tx '{}': {}", branch.datasourceId, txId, e.getMessage());
            } finally {
                closeBranchQuietly(branch);
            }
        }
    }

    @Override
    public void close() {
        for (String txId : java.util.List.copyOf(activeBranches.keySet())) {
            rollback(txId);
        }
        activeBranches.clear();
        failedTransactions.clear();
        txLocks.clear();
    }

    private static void closeBranchQuietly(Branch branch) {
        if (branch.xaResource == null) {
            try {
                if (!branch.connection.isClosed() && !branch.connection.getAutoCommit()) {
                    branch.connection.setAutoCommit(true);
                }
            } catch (SQLException ignored) {
            }
        }
        try {
            branch.connection.close();
        } catch (SQLException ignored) {
        }
        if (branch.xaConnection != null) {
            try {
                branch.xaConnection.close();
            } catch (SQLException ignored) {
            }
        }
    }

    private static Xid createXid(String txId, String datasourceId) {
        return new SimpleXid(
                FORMAT_ID,
                toXidBytes(txId),
                toXidBytes(datasourceId));
    }

    private static byte[] toXidBytes(String input) {
        byte[] raw = input.getBytes(StandardCharsets.UTF_8);
        if (raw.length <= 64) {
            return raw;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw);
            return Arrays.copyOf(digest, 32);
        } catch (Exception e) {
            return Arrays.copyOf(raw, 64);
        }
    }
}
