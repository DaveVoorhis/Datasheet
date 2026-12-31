package org.reldb.datasheet.provider;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Resolves the appropriate {@link GridDataProvider} (JDBC, Git, external REST, etc.)
 * for any Cell datasource identifier.
 */
public class DataProviderRegistry {

    private final List<GridDataProvider> providers = new CopyOnWriteArrayList<>();
    private final boolean coreOnly;

    public DataProviderRegistry() {
        this(false);
    }

    public DataProviderRegistry(boolean coreOnly) {
        this.coreOnly = coreOnly;
    }

    public static boolean isTier3VirtualDatasource(String datasourceId) {
        if (datasourceId == null) {
            return false;
        }
        String lower = datasourceId.trim().toLowerCase(Locale.ROOT);
        return "forms".equals(lower)
                || lower.startsWith("form:")
                || "reports".equals(lower)
                || lower.startsWith("report:")
                || "applications".equals(lower)
                || lower.startsWith("app:");
    }

    public void register(GridDataProvider provider) {
        providers.add(provider);
    }

    public GridDataProvider resolve(String datasourceId) {
        if (coreOnly && isTier3VirtualDatasource(datasourceId)) {
            throw new SecurityException("Datasource '" + datasourceId + "' is disabled in --core-only mode");
        }
        for (GridDataProvider provider : providers) {
            if (provider.supportsDatasource(datasourceId)) {
                return provider;
            }
        }
        throw new IllegalArgumentException("No data provider registered for datasource: " + datasourceId);
    }
}
