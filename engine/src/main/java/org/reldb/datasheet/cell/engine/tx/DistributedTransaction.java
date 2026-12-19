package org.reldb.datasheet.cell.engine.tx;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Represents a distributed Two-Phase Commit (2PC) transaction coordinated by a Cell.
 */
@RequiredArgsConstructor
public final class DistributedTransaction {

    public enum State {
        ACTIVE,
        PREPARED,
        COMMITTED,
        ROLLED_BACK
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
    @JsonProperty("coordinatorCellId")
    private final String coordinatorCellId;

    @Getter
    @Setter
    @JsonProperty("ownerSubject")
    private volatile String ownerSubject;

    @Getter
    @JsonProperty("createdAt")
    private final Instant createdAt = Instant.now();

    private final Set<String> participants = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Map<String, ParticipantStatus> participantStates = Collections.synchronizedMap(new LinkedHashMap<>());

    @Getter
    @JsonProperty("state")
    private volatile State state = State.ACTIVE;

    @Getter
    @JsonProperty("failureReason")
    private volatile String failureReason;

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

    public synchronized void addParticipant(String participantUri) {
        if (state != State.ACTIVE) {
            throw new IllegalStateException("Cannot enlist participant when transaction is " + state);
        }
        participants.add(participantUri);
        participantStates.putIfAbsent(participantUri, ParticipantStatus.ENLISTED);
    }

    public synchronized void setParticipantState(String participantUri, ParticipantStatus status) {
        participants.add(participantUri);
        participantStates.put(participantUri, status);
    }

    public synchronized void markPrepared() {
        if (state != State.ACTIVE) {
            throw new IllegalStateException("Cannot prepare transaction in state " + state);
        }
        this.state = State.PREPARED;
    }

    public synchronized void markCommitted() {
        if (state != State.ACTIVE && state != State.PREPARED) {
            throw new IllegalStateException("Cannot commit transaction in state " + state);
        }
        this.state = State.COMMITTED;
    }

    public synchronized void markRolledBack() {
        markRolledBack(null);
    }

    public synchronized void markRolledBack(String reason) {
        if (state == State.COMMITTED) {
            throw new IllegalStateException("Cannot rollback an already committed transaction");
        }
        if (reason != null && !reason.isBlank()) {
            this.failureReason = reason;
        }
        this.state = State.ROLLED_BACK;
    }
}
