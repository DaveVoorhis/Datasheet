package org.reldb.datasheet.cell.engine.tx;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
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

    @Getter
    @JsonProperty("txId")
    private final String txId;

    @Getter
    @JsonProperty("coordinatorCellId")
    private final String coordinatorCellId;

    @Getter
    @JsonProperty("createdAt")
    private final Instant createdAt = Instant.now();

    private final Set<String> participants = Collections.synchronizedSet(new LinkedHashSet<>());

    @Getter
    @JsonProperty("state")
    private volatile State state = State.ACTIVE;

    @JsonProperty("participants")
    public Set<String> getParticipants() {
        synchronized (participants) {
            return Set.copyOf(participants);
        }
    }

    public void addParticipant(String participantUri) {
        if (state != State.ACTIVE) {
            throw new IllegalStateException("Cannot enlist participant when transaction is " + state);
        }
        participants.add(participantUri);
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
        if (state == State.COMMITTED) {
            throw new IllegalStateException("Cannot rollback an already committed transaction");
        }
        this.state = State.ROLLED_BACK;
    }
}
