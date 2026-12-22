package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.datasource.DataSourceRecord;
import java.time.DateTimeException;
import java.time.ZoneId;
import org.springframework.http.HttpStatus;

public final class DataSourceTimeZone {

    private DataSourceTimeZone() {
    }

    public static ZoneId of(DataSourceRecord dataSource) {
        String timezone = dataSource.timezone();
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (DateTimeException ex) {
            throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "TYPE_UNSUPPORTED",
                "数据源时区配置无效");
        }
    }
}
