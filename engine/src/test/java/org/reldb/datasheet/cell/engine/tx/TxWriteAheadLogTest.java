package org.reldb.datasheet.cell.engine.tx;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.transaction.xa.Xid;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TxWriteAheadLogTest {

    @Test
    void appendsReplaysRoundTripsXaBranchesAndHandlesXidEquality(@TempDir Path tempDir) throws Exception {
        DistributedTransaction tx = new DistributedTransaction("tx-roundtrip", "coord-a", DistributedTransaction.Role.COORDINATOR);
        tx.setOwnerSubject("alice");
        tx.addParticipant("local:xa-ledger");
        tx.addParticipant("ds://part-cell");
        Xid originalXid = TxBranchManager.createXid("tx-roundtrip", "xa-ledger");
        tx.setXaBranches(List.of(XaBranchRecord.from("xa-ledger", originalXid, false, true)));
        tx.markPreparing();
        tx.markPrepared();

        try (TxWriteAheadLog wal = new TxWriteAheadLog(tempDir)) {
            TxWriteAheadLog.ReplayResult init = wal.openAndReplay();
            assertTrue(init.records().isEmpty());
            assertEquals(0L, init.lastSequence());

            TxWalRecord r1 = wal.append(TxWalRecord.RecordType.TX_PREPARED, tx);
            assertEquals(1L, r1.seq());
            tx.markCommitting();
            TxWalRecord r2 = wal.append(TxWalRecord.RecordType.TX_COMMITTING, tx);
            assertEquals(2L, r2.seq());
        }

        try (TxWriteAheadLog reopened = new TxWriteAheadLog(tempDir)) {
            TxWriteAheadLog.ReplayResult replay = reopened.openAndReplay();
            assertEquals(2, replay.records().size());
            assertEquals(2L, replay.lastSequence());
            assertEquals(0L, replay.corruptedTailBytesTruncated());
            assertEquals(0, replay.skippedCorruptRecords());

            TxWalRecord first = replay.records().getFirst();
            assertEquals(TxWalRecord.RecordType.TX_PREPARED, first.type());
            assertEquals("tx-roundtrip", first.txId());
            assertEquals(DistributedTransaction.Role.COORDINATOR, first.role());
            assertEquals("alice", first.ownerSubject());
            assertEquals(DistributedTransaction.State.PREPARED, first.state());
            assertEquals(1, first.xaBranches().size());

            Xid restoredXid = first.xaBranches().getFirst().toXid();
            assertTrue(TxBranchManager.xidEquals(originalXid, restoredXid));
            assertEquals(originalXid, restoredXid);
            assertEquals(originalXid.hashCode(), restoredXid.hashCode());

            TxWalRecord second = replay.records().get(1);
            assertEquals(DistributedTransaction.State.COMMITTING, second.state());
        }
    }

    @Test
    void truncatesCorruptOrIncompleteTailAndContinuesAppending(@TempDir Path tempDir) throws Exception {
        DistributedTransaction tx = new DistributedTransaction("tx-tail", "coord-a");
        tx.addParticipant("ds://peer-b");

        Path walFile;
        try (TxWriteAheadLog wal = new TxWriteAheadLog(tempDir)) {
            wal.openAndReplay();
            wal.append(TxWalRecord.RecordType.TX_BEGIN, tx);
            tx.markPreparing();
            tx.markPrepared();
            wal.append(TxWalRecord.RecordType.TX_PREPARED, tx);
            walFile = wal.getWalFilePath();
        }

        long validSize = Files.size(walFile);
        byte[] garbage = "deadbeef|99|{\"seq\":99,\"txId\":\"truncated".getBytes(StandardCharsets.UTF_8);
        Files.write(walFile, garbage, StandardOpenOption.APPEND);
        assertEquals(validSize + garbage.length, Files.size(walFile));

        try (TxWriteAheadLog reopened = new TxWriteAheadLog(tempDir)) {
            TxWriteAheadLog.ReplayResult replay = reopened.openAndReplay();
            assertEquals(2, replay.records().size());
            assertEquals(garbage.length, replay.corruptedTailBytesTruncated());
            assertEquals(0, replay.skippedCorruptRecords());
            assertEquals(validSize, Files.size(walFile));

            tx.markCommitting();
            tx.markCommitted();
            TxWalRecord r3 = reopened.append(TxWalRecord.RecordType.TX_COMMITTED, tx);
            assertEquals(3L, r3.seq());
        }

        try (TxWriteAheadLog verify = new TxWriteAheadLog(tempDir)) {
            TxWriteAheadLog.ReplayResult replay = verify.openAndReplay();
            assertEquals(3, replay.records().size());
            assertEquals(0L, replay.corruptedTailBytesTruncated());
            assertEquals(DistributedTransaction.State.COMMITTED, replay.records().get(2).state());
        }
    }

    @Test
    void skipsIsolatedInteriorCorruptionAndPreservesValidRecordsAfterIt(@TempDir Path tempDir) throws Exception {
        DistributedTransaction tx1 = new DistributedTransaction("tx-1", "coord-a");
        DistributedTransaction tx2 = new DistributedTransaction("tx-2", "coord-a");

        // Create two valid framed records in separate WALs so we can sandwich a corrupt frame between them.
        Path tempDir2 = tempDir.resolve("tmp-src");
        Path walFile;
        try (TxWriteAheadLog wal = new TxWriteAheadLog(tempDir)) {
            wal.openAndReplay();
            wal.append(TxWalRecord.RecordType.TX_BEGIN, tx1);
            walFile = wal.getWalFilePath();
        }
        String validSecondFrame;
        try (TxWriteAheadLog wal2 = new TxWriteAheadLog(tempDir2)) {
            wal2.openAndReplay();
            wal2.append(TxWalRecord.RecordType.TX_BEGIN, tx2);
            validSecondFrame = Files.readString(wal2.getWalFilePath(), StandardCharsets.UTF_8);
        }

        // Write corrupt interior frame (seq 2) followed by a valid frame (seq 1)
        Files.writeString(walFile,
                "00000000|2|{\"seq\":2,\"txId\":\"corrupt\"}\n" + validSecondFrame,
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        try (TxWriteAheadLog verify = new TxWriteAheadLog(tempDir)) {
            TxWriteAheadLog.ReplayResult replay = verify.openAndReplay();
            assertEquals(2, replay.records().size());
            assertEquals(0L, replay.corruptedTailBytesTruncated());
            assertEquals(1, replay.skippedCorruptRecords());
            assertEquals("tx-1", replay.records().get(0).txId());
            assertEquals("tx-2", replay.records().get(1).txId());
        }
    }

    @Test
    void compactsAtomicallyRetainsSnapshotsAndCleansStaleTempFile(@TempDir Path tempDir) throws Exception {
        Path staleTmp = tempDir.resolve(TxWriteAheadLog.COMPACT_TMP_NAME);
        Files.writeString(staleTmp, "leftover-from-crash", StandardCharsets.UTF_8);

        DistributedTransaction inDoubt = new DistributedTransaction("tx-indoubt", "coord-a");
        inDoubt.addParticipant("ds://peer-b");
        inDoubt.markPreparing();
        inDoubt.markPrepared();
        inDoubt.markCommitting();

        DistributedTransaction completed = new DistributedTransaction("tx-done", "coord-a");
        completed.markPreparing();
        completed.markPrepared();
        completed.markCommitting();
        completed.markCommitted();

        long sizeBefore;
        try (TxWriteAheadLog wal = new TxWriteAheadLog(tempDir, 4, 1024L * 1024L)) {
            wal.openAndReplay();
            assertFalse(Files.exists(staleTmp), "Stale compaction temp file must be removed on open");

            for (int i = 0; i < 5; i++) {
                DistributedTransaction churn = new DistributedTransaction("tx-churn-" + i, "coord-a");
                wal.append(TxWalRecord.RecordType.TX_BEGIN, churn);
                churn.markPreparing();
                wal.append(TxWalRecord.RecordType.TX_PREPARING, churn);
                churn.markPrepared();
                wal.append(TxWalRecord.RecordType.TX_PREPARED, churn);
                churn.markCommitting();
                wal.append(TxWalRecord.RecordType.TX_COMMITTING, churn);
                churn.markCommitted();
                wal.append(TxWalRecord.RecordType.TX_COMMITTED, churn);
            }
            wal.append(TxWalRecord.RecordType.TX_COMMITTING, inDoubt);
            wal.append(TxWalRecord.RecordType.TX_COMMITTED, completed);

            assertTrue(wal.shouldCompact());
            sizeBefore = wal.stats().fileSizeBytes();

            TxWriteAheadLog.WalStats after = wal.compact(List.of(inDoubt, completed));
            assertEquals(2L, after.recordCount());
            assertTrue(after.fileSizeBytes() < sizeBefore,
                    "Expected compacted WAL (" + after.fileSizeBytes() + ") to shrink below " + sizeBefore);
            assertFalse(Files.exists(staleTmp));
            assertFalse(wal.shouldCompact());
        }

        try (TxWriteAheadLog reopened = new TxWriteAheadLog(tempDir)) {
            TxWriteAheadLog.ReplayResult replay = reopened.openAndReplay();
            assertEquals(2, replay.records().size());
            assertTrue(replay.records().stream().allMatch(r -> r.type() == TxWalRecord.RecordType.TX_SNAPSHOT));
            assertTrue(replay.records().stream().anyMatch(r -> "tx-indoubt".equals(r.txId())
                    && r.state() == DistributedTransaction.State.COMMITTING));
            assertTrue(replay.records().stream().anyMatch(r -> "tx-done".equals(r.txId())
                    && r.state() == DistributedTransaction.State.COMMITTED));
        }
    }
}
