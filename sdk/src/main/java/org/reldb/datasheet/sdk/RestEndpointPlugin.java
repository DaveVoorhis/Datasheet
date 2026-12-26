package org.reldb.datasheet.sdk;

/**
 * Capability interface for a {@link SitePlugin} that serves custom RESTful endpoints
 * ({@code GET}, {@code POST}, {@code PUT}, {@code PATCH}, {@code DELETE}) hosted by a Site.
 *
 * <p>Because {@code RestEndpointPlugin} extends {@link SitePlugin}, implementations are
 * discovered via the same {@code ServiceLoader<SitePlugin>} mechanism, versioned in Git,
 * and executed either in-process or inside isolated worker containers with the exact same
 * {@link SiteContext} membrane.</p>
 */
public interface RestEndpointPlugin extends SitePlugin {

    /**
     * Handles an inbound RESTful request routed to this plugin.
     *
     * @param request HTTP method, path/query parameters, headers, and JSON body
     * @return HTTP status code, headers, and JSON-serializable payload
     */
    EndpointResponse handleRequest(EndpointRequest request);

    @Override
    default ActionResponse handleTrigger(TriggerEvent event) {
        return ActionResponse.approve();
    }
}
