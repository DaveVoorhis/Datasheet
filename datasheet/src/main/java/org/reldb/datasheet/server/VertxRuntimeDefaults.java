package org.reldb.datasheet.server;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Configures Vert.x and Netty system properties before any Netty or Vert.x classes load.
 *
 * <p>Avoids JDK 24+ {@code sun.misc.Unsafe::allocateMemory} deprecation warnings from Netty and
 * macOS native DNS resolver fallback warnings when no explicit override has been supplied.</p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class VertxRuntimeDefaults {

    public static void configure() {
        if (System.getProperty("io.netty.noUnsafe") == null) {
            System.setProperty("io.netty.noUnsafe", "true");
        }
        if (System.getProperty("vertx.disableDnsResolver") == null) {
            System.setProperty("vertx.disableDnsResolver", "true");
        }
    }
}
