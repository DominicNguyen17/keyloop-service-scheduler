package com.keyloop.scheduler;

import java.util.TimeZone;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * Sets the JVM default time zone to UTC before logging starts and before any bean, so the first
 * JDBC connection already gets a UTC session (pgjdbc sends the JVM default zone at connect time).
 * Registered in {@code META-INF/spring.factories}, so it also runs under {@code @SpringBootTest}.
 */
class UtcTimeZoneEnvironmentPostProcessor implements EnvironmentPostProcessor {

	@Override
	public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
	}

}
