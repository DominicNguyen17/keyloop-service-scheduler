package com.keyloop.scheduler;

import java.util.TimeZone;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@Import(TestcontainersConfiguration.class)
class ServiceSchedulerApplicationIT {

	@Autowired
	RestTestClient client;

	@Autowired
	Environment environment;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void healthIsUp() {
		assertUp("/actuator/health");
	}

	@Test
	void livenessProbeIsUp() {
		assertUp("/actuator/health/liveness");
	}

	@Test
	void readinessProbeIsUp() {
		assertUp("/actuator/health/readiness");
	}

	@Test
	void openInViewIsDisabled() {
		assertThat(environment.getProperty("spring.jpa.open-in-view", Boolean.class)).isFalse();
	}

	@Test
	void databaseSessionRunsInUtc() {
		assertThat(jdbcTemplate.queryForObject("SHOW TimeZone", String.class)).isEqualTo("UTC");
	}

	@Test
	void jvmDefaultTimeZoneIsUtc() {
		assertThat(TimeZone.getDefault().getID()).isEqualTo("UTC");
	}

	private void assertUp(String path) {
		client.get().uri(path).exchange()
			.expectStatus().isOk()
			.expectBody().jsonPath("$.status").isEqualTo("UP");
	}

}
