package com.myhealthinsure.adapter.neo4j;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Config;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;

public final class Neo4jDrivers {

    private Neo4jDrivers() {}

    public static Config config(Duration connectionTimeout) {
        return Config.builder()
                .withConnectionTimeout(connectionTimeout.toMillis(), TimeUnit.MILLISECONDS)
                // Managed transactions retry for 30 s by default; the handbook fallback must not wait.
                .withMaxTransactionRetryTime(0, TimeUnit.MILLISECONDS)
                .build();
    }

    /** Create the process-wide driver. It connects lazily, on first use. */
    public static Driver connect(String uri, String user, String password, Duration connectionTimeout) {
        return GraphDatabase.driver(uri, AuthTokens.basic(user, password), config(connectionTimeout));
    }
}
