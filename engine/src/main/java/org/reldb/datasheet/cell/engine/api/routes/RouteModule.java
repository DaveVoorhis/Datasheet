package org.reldb.datasheet.cell.engine.api.routes;

import io.vertx.ext.web.Router;

/**
 * Cohesive group of HTTP routes registered on the Cell Engine {@link Router}.
 */
public interface RouteModule {
    void register(Router router);
}
