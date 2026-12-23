package com.harrystation.ingest.data;

import com.harrystation.ingest.token.TableIdentity;
import java.util.List;

/**
 * A resolved authorized table plus the actual physical table set effective for
 * this credential after token/grant intersections.
 */
public record AuthorizedTableResolution(
    ResolvedTable table,
    List<TableIdentity> effectiveTables
) {
    public AuthorizedTableResolution {
        effectiveTables = List.copyOf(effectiveTables);
    }
}
