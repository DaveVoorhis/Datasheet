package org.reldb.datasheet.tx;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.store.DatasheetContext;

import javax.sql.XAConnection;
import javax.transaction.xa.XAException;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Manages per-transaction JDBC ({@code setAutoCommit(false)}) and {@link XAResource}
 * transaction branches across local datasources for true Two-Phase Commit (2PC)
 * prepare / commit / rollback semantics.
 */
@Slf4j
public class TxBranchManager implements AutoCloseable {

    static final int FORMAT_ID = 0x44535458; // "DSTX"

    public record RecoveryBranchOutcome(
            List<String> resolvedDatasources,
            Map<String, String> failedDatasources) {
        public boolean hasFailures() {
            return !failedDatasources.isEmpty();
        }
    }

    private static final class Branch {
        final String datasheetId;
        final String datasourceId;
        final String branchKey;
        final Connection connection;
        final XAConnection xaConnection;
        final XAResource xaResource;
        final Xid xid;
        boolean writePerformed;
        boolean xaEnded;
        boolean prepared;
        boolean xaReadOnly;

        Branch(
                String datasheetId,
                String datasourceId,
                Connection connection,
                XAConnection xaConnection,
                XAResource xaResource,
                Xid xid,
                boolean writePerformed) {
            this.datasheetId = datasheetId;
            this.datasourceId = datasourceId;
            this.branchKey = datasheetId + ":" + datasourceId;
            this.connection = connection;
            this.xaConnection = xaConnection;
            this.xaResource = xaResource;
            this.xid = xid;
            this.writePerformed = writePerformed;
        }
    }

    record SimpleXid(int formatId, byte[] globalTransactionId, byte[] branchQualifier) implements Xid {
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

        @Override
        public boolean equals(Object obj) {
            return obj instanceof Xid other && xidEquals(this, other);
        }

        @Override
        public int hashCode() {
            int result = Integer.hashCode(formatId);
            result = 31 * result + Arrays.hashCode(globalTransactionId);
            result = 31 * result + Arrays.hashCode(branchQualifier);
            return result;
        }
    }

    static boolean xidEquals(Xid a, Xid b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.getFormatId() == b.getFormatId()
                && Arrays.equals(a.getGlobalTransactionId(), b.getGlobalTransactionId())
                && Arrays.equals(a.getBranchQualifier(), b.getBranchQualifier());
    }

    private final Function<String, DatasourceCatalog> catalogResolver;
    private final Supplier<Collection<String>> scanDatasheetIdsSupplier;
    private final Map<String, Map<String, Branch>> activeBranches = new ConcurrentHashMap<>();
    private final Map<String, String> failedTransactions = new ConcurrentHashMap<>();
    private final Map<String, Object> txLocks = new ConcurrentHashMap<>();

    public TxBranchManager(DatasourceCatalog singleCatalog) {
        Objects.requireNonNull(singleCatalog, "catalog must not be null");
        this.catalogResolver = _ -> singleCatalog;
        this.scanDatasheetIdsSupplier = () -> List.of("default");
    }

    public TxBranchManager(
            Function<String, DatasourceCatalog> catalogResolver,
            Supplier<Collection<String>> scanDatasheetIdsSupplier) {
        this.catalogResolver = Objects.requireNonNull(catalogResolver, "catalogResolver must not be null");
        this.scanDatasheetIdsSupplier = scanDatasheetIdsSupplier == null ? List::of : scanDatasheetIdsSupplier;
    }

    private Object lockFor(String txId) {
        return txLocks.computeIfAbsent(txId, ignored -> new Object());
    }

    public Connection getOrEnlist(String txId, String datasourceId, boolean forWrite) throws SQLException {
        return getOrEnlist(txId, DatasheetContext.currentIdOrDefault("default"), datasourceId, forWrite);
    }

    public Connection getOrEnlist(String txId, String datasheetId, String datasourceId, boolean forWrite) throws SQLException {
        if (txId == null || txId.isBlank()) {
            throw new IllegalArgumentException("txId must not be blank");
        }
        String dsScope = (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim();
        String branchKey = dsScope + ":" + datasourceId;
        DatasourceCatalog catalog = catalogResolver.apply(dsScope);
        if (catalog == null) {
            throw new SQLException("No catalog available for datasheet '" + dsScope + "'");
        }
        synchronized (lockFor(txId)) {
            String failure = failedTransactions.get(txId);
            if (failure != null) {
                throw new IllegalStateException("Transaction '" + txId + "' is marked aborted: " + failure);
            }
            Map<String, Branch> txBranches = activeBranches.computeIfAbsent(txId, ignored -> new LinkedHashMap<>());
            Branch existing = txBranches.get(branchKey);
            if (existing != null) {
                if (existing.prepared) {
                    throw new IllegalStateException(
                            "Transaction '" + txId + "' is already prepared and cannot accept further operations");
                }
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
                    Xid xid = createXid(txId, branchKey);
                    xaRes.start(xid, XAResource.TMNOFLAGS);
                    Branch branch = new Branch(dsScope, datasourceId, conn, xaConn, xaRes, xid, forWrite);
                    txBranches.put(branchKey, branch);
                    log.debug("Enlisted XA branch '{}' on tx '{}'", branchKey, txId);
                    return conn;
                } catch (XAException | SQLException | RuntimeException e) {
                    try {
                        xaConn.close();
                    } catch (SQLException ignored) {
                    }
                    throw new SQLException("Failed to enlist XA branch for datasource '" + branchKey + "': " + e.getMessage(), e);
                }
            }

            Connection conn = catalog.getConnection(datasourceId);
            try {
                if (conn.getAutoCommit()) {
                    conn.setAutoCommit(false);
                }
                Branch branch = new Branch(dsScope, datasourceId, conn, null, null, null, forWrite);
                txBranches.put(branchKey, branch);
                log.debug("Enlisted JDBC local-tx branch '{}' on tx '{}'", branchKey, txId);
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

    public List<String> listActiveDatasourceIds(String txId) {
        if (txId == null || txId.isBlank()) {
            return List.of();
        }
        synchronized (lockFor(txId)) {
            Map<String, Branch> branches = activeBranches.get(txId);
            if (branches == null || branches.isEmpty()) {
                return List.of();
            }
            return List.copyOf(branches.keySet());
        }
    }

    public List<XaBranchRecord> snapshotXaBranches(String txId) {
        if (txId == null || txId.isBlank()) {
            return List.of();
        }
        synchronized (lockFor(txId)) {
            Map<String, Branch> branches = activeBranches.get(txId);
            if (branches == null || branches.isEmpty()) {
                return List.of();
            }
            List<XaBranchRecord> out = new ArrayList<>();
            for (Branch branch : branches.values()) {
                if (branch.xaResource != null && branch.xid != null) {
                    out.add(XaBranchRecord.from(branch.datasheetId, branch.datasourceId, branch.xid, branch.xaReadOnly, branch.prepared));
                }
            }
            return List.copyOf(out);
        }
    }

    public RecoveryBranchOutcome commitRecoveredXaBranches(String txId, List<XaBranchRecord> xaBranches) {
        List<String> resolved = new ArrayList<>();
        Map<String, String> failed = new LinkedHashMap<>();
        if (xaBranches == null || xaBranches.isEmpty()) {
            return new RecoveryBranchOutcome(resolved, failed);
        }
        for (XaBranchRecord rec : xaBranches) {
            if (rec == null || rec.datasourceId() == null || rec.datasourceId().isBlank()) {
                continue;
            }
            String dsScope = rec.datasheetId();
            String dsId = rec.datasourceId();
            String branchKey = rec.branchKey();
            if (rec.readOnly()) {
                resolved.add(branchKey);
                continue;
            }
            DatasourceCatalog catalog = resolveCatalogQuietly(dsScope);
            if (catalog == null || !catalog.exists(dsId)) {
                failed.put(branchKey, "Datasource not currently registered: " + branchKey);
                continue;
            }
            XAConnection xaConn = null;
            try {
                Optional<XAConnection> xaOpt = catalog.openXAConnection(dsId);
                if (xaOpt.isEmpty()) {
                    failed.put(branchKey, "Datasource is not configured with an XADataSource: " + branchKey);
                    continue;
                }
                xaConn = xaOpt.get();
                XAResource xaRes = xaConn.getXAResource();
                Xid targetXid = rec.toXid();
                // Fresh recover() scan per branch so drivers like H2 recognize prepared state before commit.
                Xid[] inDoubt = xaRes.recover(XAResource.TMSTARTRSCAN | XAResource.TMENDRSCAN);
                Xid matched = findMatchingXid(inDoubt, targetXid);
                if (matched == null) {
                    log.debug("Recovered XA commit for tx '{}' on datasource '{}': Xid already resolved in RM", txId, branchKey);
                    resolved.add(branchKey);
                    continue;
                }
                try {
                    xaRes.commit(matched, false);
                    resolved.add(branchKey);
                } catch (XAException e) {
                    if (e.errorCode == XAException.XAER_NOTA) {
                        resolved.add(branchKey);
                    } else if (e.errorCode == XAException.XA_HEURCOM) {
                        forgetQuietly(xaRes, matched, branchKey, txId);
                        resolved.add(branchKey);
                    } else {
                        failed.put(branchKey, "XA commit recovery failed (code=" + e.errorCode + "): " + e.getMessage());
                    }
                }
            } catch (Exception e) {
                failed.put(branchKey, Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName()));
            } finally {
                if (xaConn != null) {
                    try {
                        xaConn.close();
                    } catch (SQLException ignored) {
                    }
                }
            }
        }
        return new RecoveryBranchOutcome(List.copyOf(resolved), Map.copyOf(failed));
    }

    public RecoveryBranchOutcome rollbackRecoveredXaBranches(String txId, List<XaBranchRecord> xaBranches) {
        List<String> resolved = new ArrayList<>();
        Map<String, String> failed = new LinkedHashMap<>();
        if (xaBranches == null || xaBranches.isEmpty()) {
            return new RecoveryBranchOutcome(resolved, failed);
        }
        for (XaBranchRecord rec : xaBranches) {
            if (rec == null || rec.datasourceId() == null || rec.datasourceId().isBlank()) {
                continue;
            }
            String dsScope = rec.datasheetId();
            String dsId = rec.datasourceId();
            String branchKey = rec.branchKey();
            if (rec.readOnly()) {
                resolved.add(branchKey);
                continue;
            }
            DatasourceCatalog catalog = resolveCatalogQuietly(dsScope);
            if (catalog == null || !catalog.exists(dsId)) {
                failed.put(branchKey, "Datasource not currently registered: " + branchKey);
                continue;
            }
            XAConnection xaConn = null;
            try {
                Optional<XAConnection> xaOpt = catalog.openXAConnection(dsId);
                if (xaOpt.isEmpty()) {
                    failed.put(branchKey, "Datasource is not configured with an XADataSource: " + branchKey);
                    continue;
                }
                xaConn = xaOpt.get();
                XAResource xaRes = xaConn.getXAResource();
                Xid targetXid = rec.toXid();
                // Fresh recover() scan per branch so drivers like H2 set internal prepared=true before rollback.
                Xid[] inDoubt = xaRes.recover(XAResource.TMSTARTRSCAN | XAResource.TMENDRSCAN);
                Xid matched = findMatchingXid(inDoubt, targetXid);
                if (matched == null) {
                    log.debug("Recovered XA rollback for tx '{}' on datasource '{}': Xid not in-doubt in RM", txId, branchKey);
                    resolved.add(branchKey);
                    continue;
                }
                try {
                    xaRes.rollback(matched);
                    resolved.add(branchKey);
                } catch (XAException e) {
                    if (e.errorCode == XAException.XAER_NOTA) {
                        resolved.add(branchKey);
                    } else if (e.errorCode == XAException.XA_HEURRB) {
                        forgetQuietly(xaRes, matched, branchKey, txId);
                        resolved.add(branchKey);
                    } else {
                        failed.put(branchKey, "XA rollback recovery failed (code=" + e.errorCode + "): " + e.getMessage());
                    }
                }
            } catch (Exception e) {
                failed.put(branchKey, Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName()));
            } finally {
                if (xaConn != null) {
                    try {
                        xaConn.close();
                    } catch (SQLException ignored) {
                    }
                }
            }
        }
        return new RecoveryBranchOutcome(List.copyOf(resolved), Map.copyOf(failed));
    }

    private DatasourceCatalog resolveCatalogQuietly(String datasheetId) {
        try {
            return catalogResolver.apply(datasheetId);
        } catch (Exception e) {
            log.debug("Unable to resolve catalog for datasheet '{}': {}", datasheetId, e.getMessage());
            return null;
        }
    }

    public Map<String, List<Xid>> scanInDoubtXaBranches() {
        Map<String, List<Xid>> out = new LinkedHashMap<>();
        Collection<String> dsIds = scanDatasheetIdsSupplier.get();
        if (dsIds == null || dsIds.isEmpty()) {
            return out;
        }
        for (String dsScope : dsIds) {
            DatasourceCatalog catalog = resolveCatalogQuietly(dsScope);
            if (catalog == null) {
                continue;
            }
            for (var cfg : catalog.listConfigs()) {
                if (cfg.xaDataSourceClassName() == null || cfg.xaDataSourceClassName().isBlank()) {
                    continue;
                }
                String dsId = cfg.id();
                String branchKey = dsScope + ":" + dsId;
                XAConnection xaConn = null;
                try {
                    Optional<XAConnection> xaOpt = catalog.openXAConnection(dsId);
                    if (xaOpt.isEmpty()) {
                        continue;
                    }
                    xaConn = xaOpt.get();
                    Xid[] inDoubt = xaConn.getXAResource().recover(XAResource.TMSTARTRSCAN | XAResource.TMENDRSCAN);
                    if (inDoubt == null || inDoubt.length == 0) {
                        continue;
                    }
                    List<Xid> matching = new ArrayList<>();
                    for (Xid xid : inDoubt) {
                        if (xid != null && xid.getFormatId() == FORMAT_ID) {
                            matching.add(xid);
                        }
                    }
                    if (!matching.isEmpty()) {
                        out.put(branchKey, List.copyOf(matching));
                    }
                } catch (Exception e) {
                    log.debug("Skipping in-doubt XA scan on datasource '{}': {}", branchKey, e.getMessage());
                } finally {
                    if (xaConn != null) {
                        try {
                            xaConn.close();
                        } catch (SQLException ignored) {
                        }
                    }
                }
            }
        }
        return out;
    }

    private static Xid findMatchingXid(Xid[] candidates, Xid target) {
        if (candidates == null || target == null) {
            return null;
        }
        for (Xid candidate : candidates) {
            if (xidEquals(candidate, target)) {
                return candidate;
            }
        }
        return null;
    }

    private static void forgetQuietly(XAResource xaRes, Xid xid, String dsId, String txId) {
        try {
            xaRes.forget(xid);
        } catch (XAException ignored) {
            log.debug("Best-effort xa forget ignored for tx '{}' on '{}'", txId, dsId);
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
        for (String txId : List.copyOf(activeBranches.keySet())) {
            closeTxBranchesOnShutdown(txId);
        }
        activeBranches.clear();
        failedTransactions.clear();
        txLocks.clear();
    }

    private void closeTxBranchesOnShutdown(String txId) {
        synchronized (lockFor(txId)) {
            Map<String, Branch> branches = activeBranches.remove(txId);
            failedTransactions.remove(txId);
            txLocks.remove(txId);
            if (branches == null || branches.isEmpty()) {
                return;
            }
            for (Branch branch : branches.values()) {
                try {
                    if (branch.xaResource != null) {
                        if (branch.prepared && !branch.xaReadOnly) {
                            // Leave prepared XA branches in-doubt in the resource manager for WAL recovery on restart.
                            log.debug("Leaving prepared XA branch '{}' for tx '{}' in-doubt on shutdown",
                                    branch.datasourceId, txId);
                        } else {
                            if (!branch.xaEnded) {
                                try {
                                    branch.xaResource.end(branch.xid, XAResource.TMFAIL);
                                } catch (XAException ignored) {
                                }
                                branch.xaEnded = true;
                            }
                            if (!branch.xaReadOnly) {
                                branch.xaResource.rollback(branch.xid);
                            }
                        }
                    } else {
                        branch.connection.rollback();
                    }
                } catch (Exception e) {
                    log.debug("Error cleaning up branch '{}' for tx '{}' on shutdown: {}",
                            branch.datasourceId, txId, e.getMessage());
                } finally {
                    closeBranchQuietly(branch);
                }
            }
        }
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

    static Xid createXid(String txId, String datasourceId) {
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
