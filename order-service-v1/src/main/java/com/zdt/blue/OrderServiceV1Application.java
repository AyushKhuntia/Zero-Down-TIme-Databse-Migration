package com.zdt.blue;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * BLUE - order-service v1, listening on 8081.
 *
 * <p>This application is the "before" picture. It maps exactly one representation
 * of a customer: the {@code orders.customer_name} text column. It contains no
 * reference to {@code customer_id} anywhere, and that is the property the whole
 * demo rests on - an additive schema change is invisible to code that does not
 * mention the new column, so this process survives the expand migration without
 * a restart.
 *
 * <p>It also does not run Flyway. Schema changes arrive from outside the
 * application, which is what allows two versions to share one database.
 */
@SpringBootApplication
public class OrderServiceV1Application {

    public static void main(String[] args) {
        SpringApplication.run(OrderServiceV1Application.class, args);
    }
}
