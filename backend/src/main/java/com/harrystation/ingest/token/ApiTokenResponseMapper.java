package com.harrystation.ingest.token;

import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserRepository;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.grant.DataSourceGrantRecord;
import com.harrystation.ingest.grant.DataSourceGrantRepository;
import com.harrystation.ingest.input.InputPluginDescriptor;
import com.harrystation.ingest.input.InputPluginRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Builds the safe admin/user token response and display-only effective scope. */
@Component
public class ApiTokenResponseMapper {

    private final ApiTokenCodec codec;
    private final DataSourceRepository dataSourceRepository;
    private final UserRepository userRepository;
    private final DataSourceGrantRepository grantRepository;
    private final InputPluginRegistry pluginRegistry;
    private final Clock clock;

    public ApiTokenResponseMapper(
        ApiTokenCodec codec,
        DataSourceRepository dataSourceRepository,
        UserRepository userRepository,
        DataSourceGrantRepository grantRepository,
        InputPluginRegistry pluginRegistry,
        Clock clock
    ) {
        this.codec = codec;
        this.dataSourceRepository = dataSourceRepository;
        this.userRepository = userRepository;
        this.grantRepository = grantRepository;
        this.pluginRegistry = pluginRegistry;
        this.clock = clock;
    }

    public ApiTokenResponse toResponse(ApiTokenRecord record) {
        Instant now = clock.instant();
        DataSourceRecord dataSource = dataSourceRepository.findById(record.dataSourceId()).orElse(null);
        UserRecord owner = record.ownerUserId() == null
            ? null
            : userRepository.findById(record.ownerUserId()).orElse(null);
        DataSourceGrantRecord grant = record.grantId() == null
            ? null
            : grantRepository.findById(record.grantId()).orElse(null);
        InputPluginDescriptor plugin = null;
        try {
            plugin = pluginRegistry.require(record.inputPluginCode()).descriptor();
        } catch (ApiException ignored) {
            plugin = null;
        }

        boolean active = record.activeAt(now) && dataSource != null && dataSource.enabled() && plugin != null;
        if (record.isUserOwned()) {
            active = active
                && owner != null
                && owner.enabled()
                && grant != null
                && !grant.revoked()
                && grant.userId() == record.ownerUserId()
                && grant.dataSourceId() == record.dataSourceId()
                && record.grantVersion() != null
                && grant.version() == record.grantVersion()
                && grantRepository.findCurrentGrantId(record.ownerUserId(), record.dataSourceId())
                    .map(id -> java.util.Objects.equals(id, record.grantId()))
                    .orElse(false);
        }

        List<TableIdentity> tables = codec.readTables(record.allowedTablesJson());
        List<DataOperation> operations = codec.readOperations(record.allowedOperationsJson());
        List<TableIdentity> effectiveTables = new ArrayList<>();
        List<DataOperation> effectiveOperations = new ArrayList<>();
        Set<TableIdentity> grantTables = Set.of();
        Set<DataOperation> grantOperations = Set.of();
        if (active && record.isUserOwned()) {
            try {
                grantTables = new LinkedHashSet<>(codec.readTables(grant.allowedTablesJson()));
                grantOperations = new LinkedHashSet<>(codec.readOperations(grant.allowedOperationsJson()));
            } catch (ApiException ex) {
                active = false;
            }
        }
        if (active) {
            if (record.isUserOwned()) {
                for (TableIdentity table : tables) {
                    if (grantTables.contains(table)) {
                        effectiveTables.add(table);
                    }
                }
            } else {
                effectiveTables.addAll(tables);
            }
            for (DataOperation operation : operations) {
                if (dataSource.allowedOperations().contains(operation)
                    && plugin.operations().contains(operation)
                    && (!record.isUserOwned() || grantOperations.contains(operation))) {
                    effectiveOperations.add(operation);
                }
            }
        }
        boolean effectiveAllowTableInfo = active
            && record.allowTableInfo()
            && dataSource.allowTableInfo()
            && (!record.isUserOwned() || grant.allowTableInfo());

        return new ApiTokenResponse(
            Long.toString(record.id()),
            record.name(),
            Long.toString(record.dataSourceId()),
            record.inputPluginCode(),
            tables,
            operations,
            record.tokenPrefix(),
            record.enabled(),
            record.revokedAt() != null,
            record.expiredAt(now),
            record.expiresAt(),
            record.revokedAt(),
            record.lastUsedAt(),
            record.createdAt(),
            record.updatedAt(),
            record.ownerType(),
            record.ownerUserId() == null ? null : Long.toString(record.ownerUserId()),
            owner == null ? null : owner.username(),
            record.grantId() == null ? null : Long.toString(record.grantId()),
            record.grantVersion(),
            record.allowTableInfo(),
            List.copyOf(effectiveTables),
            List.copyOf(effectiveOperations),
            effectiveAllowTableInfo);
    }
}
