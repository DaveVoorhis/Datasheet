package org.reldb.datasheet.tx;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Single durable entry written to the 2PC Write-Ahead Recovery Log (WAL).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TxWalRecord(
        long seq,
        Instant timestamp,
        RecordType type,
        String txId,
        DistributedTransaction.Role role,
        @JsonProperty("coordinatorSiteId") @JsonAlias("coordinatorCellId") String coordinatorSiteId,
        String ownerSubject,
        Instant createdAt,
        DistributedTransaction.State state,
        List<String> participants,
        Map<String, DistributedTransaction.ParticipantStatus> participantStates,
        List<XaBranchRecord> xaBranches,
        String failureReason,
        int recoveryAttempts) {

    public enum RecordType {
        TX_BEGIN,
        TX_ENLIST,
        TX_PREPARING,
        TX_PREPARED,
        TX_COMMITTING,
        TX_COMMITTED,
        TX_ROLLING_BACK,
        TX_ROLLED_BACK,
        TX_PARTICIPANT_UPDATE,
        TX_SNAPSHOT
    }

    public static TxWalRecord fromTransaction(long seq, RecordType type, DistributedTransaction tx) {
        return tx.toWalRecord(seq, type);
    }
}
