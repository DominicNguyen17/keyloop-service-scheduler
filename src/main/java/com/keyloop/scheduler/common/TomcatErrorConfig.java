package com.keyloop.scheduler.common;

import java.io.IOException;
import java.io.PrintWriter;

import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ErrorReportValve;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/**
 * Tomcat refuses some requests itself, for example a URL with an encoded slash, so {@link ApiExceptionHandler} never
 * sees them. This replaces Tomcat's HTML page with the same problem format. There is no {@code traceId}, because
 * tracing starts later, and the URL is not repeated, because it may contain a booking reference.
 */
@Configuration(proxyBeanMethods = false)
class TomcatErrorConfig {

	@Bean
	WebServerFactoryCustomizer<TomcatServletWebServerFactory> problemDetailForRequestsTomcatRefuses() {
		return factory -> factory.addContextCustomizers(
				context -> context.getParent().getPipeline().addValve(new ProblemDetailValve()));
	}

	@Slf4j
	static class ProblemDetailValve extends ErrorReportValve {

		@Override
		protected void report(Request request, Response response, Throwable throwable) {
			HttpStatus status = HttpStatus.resolve(response.getStatus());
			if (status == null || !status.isError() || response.getContentWritten() > 0 || !response.setErrorReported()) {
				return;
			}
			String code = status == HttpStatus.BAD_REQUEST ? "MALFORMED_REQUEST" : status.name();
			String detail = "The server cannot process this request's URL or headers";
			if (status.is5xxServerError()) {
				code = "INTERNAL_ERROR";
				detail = "An unexpected error occurred";
			}
			try {
				response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
				PrintWriter writer = response.getReporter();
				if (writer != null) {
					writer.write("{\"title\":\"%s\",\"status\":%d,\"code\":\"%s\",\"detail\":\"%s\"}"
						.formatted(status.getReasonPhrase(), status.value(), code, detail));
					response.finishResponse();
				}
			}
			catch (IOException ex) {
				log.debug("Could not write the error response", ex);
			}
		}

	}

}
