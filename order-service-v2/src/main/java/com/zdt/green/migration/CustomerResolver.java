package com.zdt.green.migration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turns a customer name into a customer id, creating the customer if this is the
 * first time anyone has seen the name.
 *
 * <p>Two details matter more than they look.
 *
 * <p><b>ON CONFLICT DO NOTHING, not catch-the-exception.</b> Under load, two
 * requests for a brand new customer race. The obvious implementation - select,
 * then insert, then catch the unique violation and re-select - poisons the
 * surrounding transaction: PostgreSQL marks it rollback-only, so the recovery
 * select fails too. Letting the database absorb the conflict keeps the
 * transaction clean and needs no retry logic at all.
 *
 * <p><b>The cache.</b> The backfill resolves the same handful of names millions
 * of times. Without the map, every batch is a fresh round trip per row.
 */
@Component
public class CustomerResolver {

    private static final Logger log = LoggerFactory.getLogger(CustomerResolver.class);

    private final JdbcTemplate jdbc;
    private final ConcurrentHashMap<String, Long> cache = new ConcurrentHashMap<>();

    public CustomerResolver(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @return the customer id, or null if the name is unusable. */
    public Long resolve(String rawName) {
        if (rawName == null) {
            return null;
        }
        String name = rawName.trim();
        if (name.isEmpty()) {
            return null;
        }

        String key = name.toLowerCase(Locale.ROOT);
        Long cached = cache.get(key);
        if (cached != null) {
            return cached;
        }

        Long id = selectId(name);
        if (id == null) {
            jdbc.update("insert into customers (name, email) values (?, ?) on conflict do nothing",
                    name, syntheticEmail(name));
            id = selectId(name);
            if (id == null) {
                log.warn("Could not resolve or create a customer for name '{}'", name);
                return null;
            }
        }

        cache.put(key, id);
        return id;
    }

    private Long selectId(String name) {
        List<Long> ids = jdbc.queryForList(
                "select id from customers where lower(name) = lower(?)", Long.class, name);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /**
     * v1 never captured an email, so there is nothing to migrate. A placeholder
     * is honest about that and keeps the column usable for new signups.
     */
    private static String syntheticEmail(String name) {
        String local = name.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", ".")
                .replaceAll("^\\.+", "")
                .replaceAll("\\.+$", "");
        return (local.isEmpty() ? "customer" : local) + "@orders.invalid";
    }

    public int cacheSize() {
        return cache.size();
    }

    public void clearCache() {
        cache.clear();
    }
}
