package com.keyloop.scheduler.common;

import java.time.Instant;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.ext.javatime.deser.InstantDeserializer;
import tools.jackson.databind.module.SimpleModule;

@Configuration(proxyBeanMethods = false)
class JacksonConfig {

	/**
	 * Timestamps must be ISO-8601 strings. Jackson reads a JSON number as epoch seconds and has no setting
	 * to turn that off, so numbers are rejected here before the standard deserializer runs.
	 */
	@Bean
	JsonMapperBuilderCustomizer isoInstantsOnly() {
		return builder -> builder.addModule(new SimpleModule().addDeserializer(Instant.class, new IsoInstantDeserializer()));
	}

	static class IsoInstantDeserializer extends StdDeserializer<Instant> {

		IsoInstantDeserializer() {
			super(Instant.class);
		}

		@Override
		public Instant deserialize(JsonParser parser, DeserializationContext context) {
			if (!parser.hasToken(JsonToken.VALUE_STRING)) {
				return (Instant) context.handleUnexpectedToken(Instant.class, parser);
			}
			return InstantDeserializer.INSTANT.deserialize(parser, context);
		}

	}

}
