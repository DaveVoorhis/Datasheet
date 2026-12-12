package org.reldb.datasheet.cell.engine.provider;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Resolves the appropriate {@link GridDataProvider} (JDBC, Git, external REST, etc.)
 * for any Cell datasource identifier.
 */
public class DataProviderRegistry {

    private final List<GridDataProvider> providers = new CopyOnWriteArrayList<>();

    public void register(GridDataProvider provider) {
        providers.add(provider);
    }

    public GridDataProvider resolve(String datasourceId) {
        for (GridDataProvider provider : providers) {
            if (provider.supportsDatasource(datasourceId)) {
                return provider;
            }
        }
        throw new IllegalArgumentException("No data provider registered for datasource: " + datasourceId);
    }
}
