package com.zdt.blue.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Identifies which deployment answered the request. The dashboard polls this
 * through Nginx to show, live, where traffic is currently landing - and the
 * uptime figure is the proof that this process was never restarted.
 */
@RestController
@RequestMapping("/api")
public class VersionController {

    private static final Instant STARTED_AT = Instant.now();

    private final String port;

    public VersionController(@Value("${server.port:8081}") String port) {
        this.port = port;
    }

    @GetMapping("/version")
    public Map<String, Object> version() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("application", "order-service");
        body.put("version", "1.0.0");
        body.put("label", "v1");
        body.put("color", "BLUE");
        body.put("port", port);
        body.put("startedAt", STARTED_AT.toString());
        body.put("uptimeSeconds", Duration.between(STARTED_AT, Instant.now()).toSeconds());
        body.put("knowsCustomerName", true);
        body.put("knowsCustomerId", false);
        body.put("dualWrite", false);
        body.put("schemaAware", false);
        body.put("description", "Legacy deployment. Reads and writes orders.customer_name only.");
        return body;
    }
}
