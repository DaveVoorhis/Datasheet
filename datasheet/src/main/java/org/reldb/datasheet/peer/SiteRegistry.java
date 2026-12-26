package org.reldb.datasheet.peer;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Discovery directory mapping Uniform Site IDs to their HTTP(S) base URLs.
 *
 * <p>Because local and shared Sites are conceptually identical, any Site can register
 * peers and resolve {@code ds://<site-id>/...} URIs uniformly.</p>
 */
public class SiteRegistry {

    public record PeerSite(
            @JsonProperty("siteId") @JsonAlias("cellId") String siteId,
            @JsonProperty("baseUrl") String baseUrl) {
        @JsonCreator
        public PeerSite {
        }
    }

    private final Map<String, String> peers = new ConcurrentHashMap<>();

    public void register(String siteId, String baseUrl) {
        if (siteId == null || siteId.isBlank() || baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("siteId and baseUrl must not be blank");
        }
        String normalized = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        peers.put(siteId, normalized);
    }

    public Optional<String> resolveBaseUrl(String siteId) {
        return Optional.ofNullable(peers.get(siteId));
    }

    public boolean remove(String siteId) {
        if (siteId == null || siteId.isBlank()) {
            return false;
        }
        return peers.remove(siteId) != null;
    }

    public List<PeerSite> listPeers() {
        return peers.entrySet().stream()
                .map(e -> new PeerSite(e.getKey(), e.getValue()))
                .sorted((a, b) -> a.siteId().compareToIgnoreCase(b.siteId()))
                .toList();
    }

    public List<PeerSite> listPeersExcluding(String selfSiteId) {
        return peers.entrySet().stream()
                .filter(e -> !e.getKey().equals(selfSiteId))
                .map(e -> new PeerSite(e.getKey(), e.getValue()))
                .sorted((a, b) -> a.siteId().compareToIgnoreCase(b.siteId()))
                .toList();
    }
}
