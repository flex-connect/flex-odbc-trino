package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * A page provider over a catalog snapshot computed on demand. The supplier
 * builds the snapshot for each request, so the provider retains no rows.
 */
public final class CatalogPageProvider implements PageProvider {
    private final Supplier<List<DataRow>> rows;
    private int total = -1;

    public CatalogPageProvider(Supplier<List<DataRow>> rows) {
        this.rows = rows;
    }

    @Override
    public int rowCount() {
        if (total < 0) {
            total = rows.get().size();
        }
        return total;
    }

    @Override
    public DataPage fetchPage(long start, int size, CancelToken cancel) {
        List<DataRow> all = rows.get();
        int count = all.size();
        int from = (int) Math.min(start, count);
        int to = Math.min(from + size, count);
        List<DataRow> page = new ArrayList<>();
        for (int index = from; index < to; index++) {
            if (cancel.isCancelled()) {
                return null;
            }
            page.add(all.get(index));
        }
        if (cancel.isCancelled()) {
            return null;
        }
        return new DataPage(page, to < count);
    }

    @Override
    public void close() {
    }
}
