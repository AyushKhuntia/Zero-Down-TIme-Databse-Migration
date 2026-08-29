package com.zdt.green;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * GREEN - order-service v2, listening on 8082.
 *
 * <p>This deployment is started while BLUE v1 is still serving every request. It
 * is designed to be correct in four different schema states, and it discovers
 * which one it is in by reading {@code information_schema} rather than by being
 * told:
 *
 * <ol>
 *   <li>before the expand migration - writes customer_name only</li>
 *   <li>after expand, backfill pending - writes both, reads the legacy column</li>
 *   <li>after backfill and verification - writes both, reads through customers</li>
 *   <li>after the contract migration - writes customer_id only</li>
 * </ol>
 *
 * <p>That is what makes the cutover a traffic decision instead of a code
 * decision: no state in this list requires a redeploy to reach the next one.
 *
 * <p>Scheduling is enabled for exactly one job: re-reading the live shape of the
 * orders table every few seconds.
 */
@SpringBootApplication
@EnableScheduling
public class OrderServiceV2Application {

    public static void main(String[] args) {
        SpringApplication.run(OrderServiceV2Application.class, args);
    }
}
