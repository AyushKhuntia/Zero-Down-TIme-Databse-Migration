package com.zdt.green.web;

import com.zdt.green.migration.MigrationFlags;
import com.zdt.green.migration.SchemaInspector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class VersionController {

    private static final Instant STARTED_AT = Instant.now();

    private final String port;
    private final MigrationFlags flags;
    private final SchemaInspector schema;

    public VersionController(@Value("${server.port:8082}") String port, MigrationFlags flags,
                             SchemaInspector schema) {
        this.port = port;
        this.flags = flags;
        this.schema = schema;
    }

    @GetMapping("/version")
    public Map<String, Object> version() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("application", "order-service");
        body.put("version", "2.0.0");
        body.put("label", "v2");
        body.put("color", "GREEN");
        body.put("port", port);
        body.put("startedAt", STARTED_AT.toString());
        body.put("uptimeSeconds", Duration.between(STARTED_AT, Instant.now()).toSeconds());
        body.put("knowsCustomerName", true);
        body.put("knowsCustomerId", true);
        body.put("dualWrite", flags.isDualWriteEnabled());
        body.put("readSource", flags.getReadSource().name());
        body.put("schemaAware", true);
        body.put("schemaVersion", schema.snapshot().schemaVersion());
        body.put("description", "New deployment. Understands both representations and adapts its column "
                + "list to the live schema.");
        return body;
    }
}
