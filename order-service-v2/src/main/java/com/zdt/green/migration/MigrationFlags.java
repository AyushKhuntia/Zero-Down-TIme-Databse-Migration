package com.zdt.green.migration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runtime switches for the migration. They are deliberately not application
 * properties you restart to change: turning dual-write off is a step in the
 * cutover, and a step that needs a restart is a step that risks downtime.
 */
@Component
public class MigrationFlags {

    private static final Logger log = LoggerFactory.getLogger(MigrationFlags.class);

    private volatile boolean dualWriteEnabled;
    private volatile ReadSource readSource;

    public MigrationFlags(
            @Value("${migration.dual-write-enabled:true}") boolean dualWriteEnabled,
            @Value("${migration.read-source:LEGACY}") ReadSource readSource) {
        this.dualWriteEnabled = dualWriteEnabled;
        this.readSource = readSource;
    }

    public boolean isDualWriteEnabled() {
        return dualWriteEnabled;
    }

    public void setDualWriteEnabled(boolean dualWriteEnabled) {
        if (this.dualWriteEnabled != dualWriteEnabled) {
            log.warn("Dual-write {} - new orders will {} populate orders.customer_name",
                    dualWriteEnabled ? "ENABLED" : "DISABLED",
                    dualWriteEnabled ? "still" : "no longer");
        }
        this.dualWriteEnabled = dualWriteEnabled;
    }

    public ReadSource getReadSource() {
        return readSource;
    }

    public void setReadSource(ReadSource readSource) {
        if (readSource != null && this.readSource != readSource) {
            log.warn("Read source switched to {}", readSource);
            this.readSource = readSource;
        }
    }

    public Map<String, Object> asMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dualWriteEnabled", dualWriteEnabled);
        map.put("readSource", readSource.name());
        return map;
    }
}
