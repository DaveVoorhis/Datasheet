package org.reldb.datasheet.cell.engine.peer;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Discovery directory mapping Uniform Cell IDs to their HTTP(S) base URLs.
 *
 * <p>Because local and shared Cells are conceptually identical, any Cell can register
 * peers and resolve {@code ds://<cell-id>/...} URIs uniformly.</p>
 */
public class CellRegistry {

    public record PeerCell(
            @JsonProperty("cellId") String cellId,
            @JsonProperty("baseUrl") String baseUrl) {
        @JsonCreator
        public PeerCell {
        }
    }

    private final Map<String, String> peers = new ConcurrentHashMap<>();

    public void register(String cellId, String baseUrl) {
        if (cellId == null || cellId.isBlank() || baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("cellId and baseUrl must not be blank");
        }
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        peers.put(cellId, normalized);
    }

    public Optional<String> resolveBaseUrl(String cellId) {
        return Optional.ofNullable(peers.get(cellId));
    }

    public boolean remove(String cellId) {
        if (cellId == null || cellId.isBlank()) {
            return false;
        }
        return peers.remove(cellId) != null;
    }

    public List<PeerCell> listPeers() {
        return peers.entrySet().stream()
                .map(e -> new PeerCell(e.getKey(), e.getValue()))
                .sorted((a, b) -> a.cellId().compareToIgnoreCase(b.cellId()))
                .toList();
    }

    public List<PeerCell> listPeersExcluding(String selfCellId) {
        return peers.entrySet().stream()
                .filter(e -> !e.getKey().equals(selfCellId))
                .map(e -> new PeerCell(e.getKey(), e.getValue()))
                .sorted((a, b) -> a.cellId().compareToIgnoreCase(b.cellId()))
                .toList();
    }

    public void clearNonSelf(String selfCellId) {
        peers.keySet().removeIf(id -> !id.equals(selfCellId));
    }
}
