package com.zdt.green.migration;

/**
 * Thrown when a request is valid but the current schema state will not accept it -
 * for example turning dual-write off while orders.customer_name is still NOT NULL.
 * Answered with 409 rather than 500, because nothing is broken: a migration step
 * is simply missing.
 */
public class MigrationStateException extends RuntimeException {

    private final String remedy;

    public MigrationStateException(String message, String remedy) {
        super(message);
        this.remedy = remedy;
    }

    public String getRemedy() {
        return remedy;
    }
}
