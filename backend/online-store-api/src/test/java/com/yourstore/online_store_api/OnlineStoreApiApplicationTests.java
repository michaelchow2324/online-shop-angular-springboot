package com.yourstore.online_store_api;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Full-context smoke needs Postgres (Flyway uses JSONB). CI has no DB;
 * slice / unit tests cover the app instead. Re-enable when a Testcontainers
 * Postgres job exists.
 */
@SpringBootTest
@Disabled("Requires Postgres; H2 cannot run Flyway migrations that use JSONB")
class OnlineStoreApiApplicationTests {

	@Test
	void contextLoads() {
	}

}
