package com.harrystation.ingest.datasource;

/**
 * Per-data-source write atomicity policy, frozen by V1.1.
 */
public enum WritePolicy {
    REQUIRE_TRANSACTION,
    ALLOW_NON_TRANSACTIONAL
}
