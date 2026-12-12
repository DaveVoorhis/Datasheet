package org.reldb.datasheet.cell.sdk;

/**
 * Capability interface for a {@link CellPlugin} that serves custom RESTful endpoints
 * ({@code GET}, {@code POST}, {@code PUT}, {@code PATCH}, {@code DELETE}) hosted by a Cell.
 *
 * <p>Because {@code RestEndpointPlugin} extends {@link CellPlugin}, implementations are
 * discovered via the same {@code ServiceLoader<CellPlugin>} mechanism, versioned in Git,
 * and executed either in-process or inside isolated worker containers with the exact same
 * {@link CellContext} membrane.</p>
 */
public interface RestEndpointPlugin extends CellPlugin {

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
