package org.reldb.datasheet.tx;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Represents a distributed Two-Phase Commit (2PC) transaction coordinated by or participating on a Site.
 */
public final class DistributedTransaction {

    public enum Role {
        COORDINATOR,
        PARTICIPANT
    }

    public enum State {
        ACTIVE,
        PREPARING,
        PREPARED,
        COMMITTING,
        COMMITTED,
        ROLLING_BACK,
        ROLLED_BACK;

        public boolean isTerminal() {
            return this == COMMITTED || this == ROLLED_BACK;
        }
    }

    public enum ParticipantStatus {
        ENLISTED,
        PREPARED,
        READ_ONLY,
        COMMITTED,
        ROLLED_BACK,
        FAILED
    }

    @Getter
    @JsonProperty("txId")
    private final String txId;

    @Getter
    @JsonProperty("coordinatorSiteId")
    @JsonAlias("coordinatorCellId")
    private final String coordinatorSiteId;

    @Getter
    @JsonProperty("role")
    private volatile Role role;

    @Getter
    @Setter
    @JsonProperty("ownerSubject")
    private volatile String ownerSubject;

    @Getter
    @JsonProperty("createdAt")
    private final Instant createdAt;

    @Getter
    @JsonProperty("updatedAt")
    private volatile Instant updatedAt;

    private final Set<String> participants = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Map<String, ParticipantStatus> participantStates = Collections.synchronizedMap(new LinkedHashMap<>());
    private final List<XaBranchRecord> xaBranches = Collections.synchronizedList(new ArrayList<>());

    @Getter
    @JsonProperty("state")
    private volatile State state = State.ACTIVE;

    @Getter
    @JsonProperty("failureReason")
    private volatile String failureReason;

    @Getter
    @JsonProperty("recoveredFromWal")
    private volatile boolean recoveredFromWal;

    @Getter
    @JsonProperty("recoveryAttempts")
    private volatile int recoveryAttempts;

    public DistributedTransaction(String txId, String coordinatorSiteId) {
        this(txId, coordinatorSiteId, Role.COORDINATOR, Instant.now());
    }

    public DistributedTransaction(String txId, String coordinatorSiteId, Role role) {
        this(txId, coordinatorSiteId, role, Instant.now());
    }

    private DistributedTransaction(String txId, String coordinatorSiteId, Role role, Instant createdAt) {
        this.txId = Objects.requireNonNull(txId, "txId must not be null");
        this.coordinatorSiteId = coordinatorSiteId;
        this.role = role == null ? Role.COORDINATOR : role;
        this.createdAt = createdAt == null ? Instant.now() : createdAt;
        this.updatedAt = this.createdAt;
    }

    static DistributedTransaction reconstruct(TxWalRecord rec) {
        DistributedTransaction tx = new DistributedTransaction(
                rec.txId(),
                rec.coordinatorSiteId(),
                rec.role() == null ? Role.COORDINATOR : rec.role(),
                rec.createdAt() == null ? rec.timestamp() : rec.createdAt());
        tx.recoveredFromWal = true;
        tx.applyWalRecord(rec);
        return tx;
    }

    synchronized void applyWalRecord(TxWalRecord rec) {
        if (rec.role() != null) {
            this.role = rec.role();
        }
        if (rec.ownerSubject() != null && !rec.ownerSubject().isBlank()) {
            this.ownerSubject = rec.ownerSubject();
        }
        if (rec.state() != null) {
            this.state = rec.state();
        }
        if (rec.participants() != null) {
            synchronized (participants) {
                participants.clear();
                participants.addAll(rec.participants());
            }
        }
        if (rec.participantStates() != null) {
            synchronized (participantStates) {
                participantStates.clear();
                participantStates.putAll(rec.participantStates());
            }
        }
        if (rec.xaBranches() != null) {
            synchronized (xaBranches) {
                xaBranches.clear();
                xaBranches.addAll(rec.xaBranches());
            }
        }
        this.failureReason = rec.failureReason();
        this.recoveryAttempts = rec.recoveryAttempts();
        this.updatedAt = rec.timestamp() == null ? Instant.now() : rec.timestamp();
        this.recoveredFromWal = true;
    }

    @JsonProperty("participants")
    public Set<String> getParticipants() {
        synchronized (participants) {
            return Set.copyOf(participants);
        }
    }

    @JsonProperty("participantStates")
    public Map<String, ParticipantStatus> getParticipantStates() {
        synchronized (participantStates) {
            return Map.copyOf(participantStates);
        }
    }

    @JsonProperty("xaBranches")
    public List<XaBranchRecord> getXaBranches() {
        synchronized (xaBranches) {
            return List.copyOf(xaBranches);
        }
    }

    public synchronized void setXaBranches(List<XaBranchRecord> branches) {
        synchronized (xaBranches) {
            xaBranches.clear();
            if (branches != null && !branches.isEmpty()) {
                xaBranches.addAll(branches);
            }
        }
        touch();
    }

    public synchronized void setFailureReason(String reason) {
        this.failureReason = reason;
        touch();
    }

    public synchronized void incrementRecoveryAttempts() {
        this.recoveryAttempts++;
        touch();
    }

    public synchronized boolean addParticipant(String participantUri) {
        if (state != State.ACTIVE) {
            throw new IllegalStateException("Cannot enlist participant when transaction is " + state);
        }
        boolean added = participants.add(participantUri);
        participantStates.putIfAbsent(participantUri, ParticipantStatus.ENLISTED);
        if (added) {
            touch();
        }
        return added;
    }

    public synchronized void setParticipantState(String participantUri, ParticipantStatus status) {
        participants.add(participantUri);
        participantStates.put(participantUri, status);
        touch();
    }

    public synchronized void markPreparing() {
        if (state == State.PREPARING) {
            return;
        }
        if (state != State.ACTIVE) {
            throw new IllegalStateException("Cannot start preparing transaction in state " + state);
        }
        this.state = State.PREPARING;
        touch();
    }

    public synchronized void markPrepared() {
        if (state == State.PREPARED) {
            return;
        }
        if (state != State.ACTIVE && state != State.PREPARING) {
            throw new IllegalStateException("Cannot prepare transaction in state " + state);
        }
        this.state = State.PREPARED;
        touch();
    }

    public synchronized void markCommitting() {
        if (state == State.COMMITTING) {
            return;
        }
        if (state != State.ACTIVE && state != State.PREPARED) {
            throw new IllegalStateException("Cannot start committing transaction in state " + state);
        }
        this.state = State.COMMITTING;
        touch();
    }

    public synchronized void markCommitted() {
        if (state == State.COMMITTED) {
            return;
        }
        if (state != State.ACTIVE && state != State.PREPARED && state != State.COMMITTING) {
            throw new IllegalStateException("Cannot commit transaction in state " + state);
        }
        this.failureReason = null;
        this.state = State.COMMITTED;
        touch();
    }

    public synchronized void markRollingBack(String reason) {
        if (state == State.COMMITTED || state == State.COMMITTING) {
            throw new IllegalStateException("Cannot rollback transaction in state " + state);
        }
        if (state == State.ROLLED_BACK) {
            throw new IllegalStateException("Transaction is already rolled back");
        }
        if (reason != null && !reason.isBlank()) {
            this.failureReason = reason;
        }
        this.state = State.ROLLING_BACK;
        touch();
    }

    public synchronized void markRolledBack(String reason) {
        if (state == State.COMMITTED || state == State.COMMITTING) {
            throw new IllegalStateException("Cannot rollback transaction in state " + state);
        }
        if (reason != null && !reason.isBlank()) {
            this.failureReason = reason;
        }
        this.state = State.ROLLED_BACK;
        touch();
    }

    synchronized TxWalRecord toWalRecord(long seq, TxWalRecord.RecordType type) {
        return new TxWalRecord(
                seq,
                Instant.now(),
                type,
                txId,
                role,
                coordinatorSiteId,
                ownerSubject,
                createdAt,
                state,
                List.copyOf(getParticipants()),
                getParticipantStates(),
                getXaBranches(),
                failureReason,
                recoveryAttempts);
    }

    private void touch() {
        this.updatedAt = Instant.now();
    }
}
