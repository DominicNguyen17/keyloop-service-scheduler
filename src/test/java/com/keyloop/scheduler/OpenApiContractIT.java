package com.keyloop.scheduler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.booking.Guest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 7 (design §8, API contract): springdoc publishes the OpenAPI document and Swagger UI, and the committed
 * {@code docs/openapi.yaml} cannot drift from what the code generates.
 * <p>
 * To regenerate the committed file after an intended API change, run this test with
 * {@code -Dopenapi.write=true}; it writes the generated YAML to {@code docs/openapi.yaml} and then compares.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OpenApiContractIT {

	private static final Path COMMITTED = Path.of("docs", "openapi.yaml");
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final String REGENERATE = "./mvnw verify -Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false "
			+ "-Dit.test=OpenApiContractIT -Dopenapi.write=true";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void shouldDocumentEveryEndpointOfTheApi() throws Exception {
		// When
		String doc = apiDocs();

		// Then — each path with its method
		Map<String, Map<String, Object>> paths = JsonPath.read(doc, "$.paths");
		assertThat(paths).containsKeys("/api/v1/appointments", "/api/v1/appointments/{reference}",
				"/api/v1/appointments/{reference}/cancel", "/api/v1/dealerships/{dealershipId}/availability",
				"/api/v1/dealerships", "/api/v1/service-types");
		assertThat(paths.get("/api/v1/appointments")).containsKeys("post", "get");
		assertThat(paths.get("/api/v1/appointments/{reference}")).containsKey("get");
		assertThat(paths.get("/api/v1/appointments/{reference}/cancel")).containsKey("post");
		assertThat(paths.get("/api/v1/dealerships/{dealershipId}/availability")).containsKey("get");
		assertThat(paths.get("/api/v1/dealerships")).containsKey("get");
		assertThat(paths.get("/api/v1/service-types")).containsKey("get");
	}

	@Test
	void shouldDescribeTheBookingRequestConfirmationAndAvailabilitySchemas() throws Exception {
		// When
		String doc = apiDocs();

		// Then — the request body of POST /appointments, with its nested customer and vehicle
		String request = schemaName(JsonPath.read(doc,
				"$.paths['/api/v1/appointments'].post.requestBody.content['application/json'].schema['$ref']"));
		Map<String, Object> requestProperties = JsonPath.read(doc, "$.components.schemas." + request + ".properties");
		assertThat(requestProperties).containsKeys("dealershipId", "serviceTypeId", "startTime", "customer", "vehicle");
		assertThat(properties(doc, request, "customer")).containsKeys("name", "phone", "email");
		assertThat(properties(doc, request, "vehicle")).containsKeys("registration", "make", "model", "vin");

		// Then — the response types
		Map<String, Object> schemas = JsonPath.read(doc, "$.components.schemas");
		assertThat(schemas).containsKeys("BookingConfirmation", "AvailabilityResponse");
		assertThat(JsonPath.<Map<String, Object>>read(doc, "$.components.schemas.BookingConfirmation.properties"))
			.containsKeys("bookingReference", "status", "dealership", "vehicle", "serviceType", "startTime", "endTime");
		assertThat(JsonPath.<Map<String, Object>>read(doc, "$.components.schemas.AvailabilityResponse.properties"))
			.containsKeys("dealershipId", "serviceTypeId", "date", "timeZone", "durationMinutes", "slots");
	}

	@Test
	void shouldServeSwaggerUi() throws Exception {
		// When
		MvcResult result = mvc.perform(get("/swagger-ui.html")).andReturn();

		// Then — the page itself, or a redirect to it
		int status = result.getResponse().getStatus();
		assertThat(status).as(result.getResponse().getContentAsString()).isIn(200, 301, 302, 303, 307, 308);
		if (status != 200) {
			assertThat(result.getResponse().getHeader("Location")).contains("swagger-ui");
		}
	}

	@Test
	void shouldMatchTheCommittedOpenApiFileIgnoringServers() throws Exception {
		// Given — what the running code generates
		String generated = mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		if (Boolean.getBoolean("openapi.write")) {
			Files.writeString(COMMITTED, generated, StandardCharsets.UTF_8);
		}

		// When
		assertThat(COMMITTED).as("%s is missing; generate it with: %s", COMMITTED, REGENERATE).exists();
		Map<String, Object> committed = withoutServers(Files.readString(COMMITTED, StandardCharsets.UTF_8));

		// Then
		assertThat(committed).as("%s differs from the generated contract. If the API change is intended, "
				+ "regenerate the file with: %s", COMMITTED, REGENERATE).isEqualTo(withoutServers(generated));
	}

	// ── round 2: responses as the API really answers ───────────────────────

	@Test
	void shouldDocumentBookingAs201WithALocationHeaderAndJson() throws Exception {
		// When
		Map<String, Object> responses = JsonPath.read(apiDocs(), "$.paths['/api/v1/appointments'].post.responses");

		// Then
		assertThat(responses).containsKey("201").doesNotContainKey("200");
		Map<String, Object> created = JsonPath.read(apiDocs(), "$.paths['/api/v1/appointments'].post.responses.201");
		assertThat(created).containsKey("headers");
		assertThat(JsonPath.<Map<String, Object>>read(apiDocs(),
				"$.paths['/api/v1/appointments'].post.responses.201.headers")).containsKey("Location");
		assertThat(JsonPath.<Map<String, Object>>read(apiDocs(),
				"$.paths['/api/v1/appointments'].post.responses.201.content")).containsOnlyKeys("application/json");
	}

	@Test
	void shouldUseApplicationJsonForEverySuccessAndNeverAWildcard() throws Exception {
		// Given
		String doc = apiDocs();

		// When — every response of every operation
		List<Map.Entry<String, Map<String, Object>>> responses = responses(doc);

		// Then
		assertThat(responses).isNotEmpty().allSatisfy(response -> {
			Map<String, Object> content = contentOf(response.getValue());
			assertThat(content).as(response.getKey()).doesNotContainKey("*/*");
			if (response.getKey().matches(".* 2\\d\\d")) {
				assertThat(content).as(response.getKey()).containsOnlyKeys("application/json");
			}
		});
	}

	@Test
	void shouldDocumentEveryErrorStatusAsOneProblemSchema() throws Exception {
		// Given
		String doc = apiDocs();
		Map<String, List<String>> errors = Map.of(
				"post /api/v1/appointments", List.of("400", "404", "409", "422"),
				"get /api/v1/appointments/{reference}", List.of("404"),
				"post /api/v1/appointments/{reference}/cancel", List.of("404", "409", "422"),
				"get /api/v1/dealerships/{dealershipId}/availability", List.of("400", "404", "422"),
				"get /api/v1/appointments", List.of("400", "404"));

		// When — the schema each error response refers to under application/problem+json
		Set<String> problemSchemas = new TreeSet<>();
		errors.forEach((operation, statuses) -> {
			String method = operation.substring(0, operation.indexOf(' '));
			String path = operation.substring(operation.indexOf(' ') + 1);
			Map<String, Object> documented = JsonPath.read(doc, "$.paths['" + path + "']." + method + ".responses");
			for (String status : statuses) {
				assertThat(documented).as("%s documents %s", operation, status).containsKey(status);
				Map<String, Object> content = contentOf(documented.get(status));
				assertThat(content).as("%s %s content", operation, status).containsOnlyKeys("application/problem+json");
				@SuppressWarnings("unchecked")
				Map<String, Object> schema = (Map<String, Object>) ((Map<?, ?>) content.get("application/problem+json")).get("schema");
				assertThat(schema).as("%s %s schema", operation, status).containsKey("$ref");
				problemSchemas.add(schemaName((String) schema.get("$ref")));
			}
		});

		// Then — one shared problem schema, with the extension members at the top level
		assertThat(problemSchemas).hasSize(1);
		String problem = problemSchemas.iterator().next();
		Map<String, Object> properties = JsonPath.read(doc, "$.components.schemas." + problem + ".properties");
		assertThat(properties).containsKeys("type", "title", "status", "detail", "code", "traceId", "errors")
			.doesNotContainKey("properties");
		assertThat(JsonPath.<String>read(doc, "$.components.schemas." + problem + ".properties.errors.type"))
			.isEqualTo("array");
		Map<String, Object> items = JsonPath.read(doc, "$.components.schemas." + problem + ".properties.errors.items");
		Map<String, Object> error = items.containsKey("$ref")
				? JsonPath.read(doc, "$.components.schemas." + schemaName((String) items.get("$ref")) + ".properties")
				: JsonPath.read(doc, "$.components.schemas." + problem + ".properties.errors.items.properties");
		assertThat(error).containsKeys("field", "message");
	}

	@Test
	void shouldHaveUniqueOperationIdsWithoutNumericSuffixes() throws Exception {
		// When
		List<String> ids = JsonPath.read(apiDocs(), "$.paths.*.*.operationId");

		// Then
		assertThat(ids).isNotEmpty().doesNotHaveDuplicates().noneMatch(id -> id.matches(".*_\\d+$"));
	}

	@Test
	void shouldDocumentAVinPatternThatAcceptsLowerCaseLikeTheServer() throws Exception {
		// Given — the request's vehicle schema
		String doc = apiDocs();
		String request = schemaName(JsonPath.read(doc,
				"$.paths['/api/v1/appointments'].post.requestBody.content['application/json'].schema['$ref']"));
		String vehicle = schemaName(JsonPath.read(doc, "$.components.schemas." + request + ".properties.vehicle['$ref']"));

		// When
		String pattern = JsonPath.read(doc, "$.components.schemas." + vehicle + ".properties.vin.pattern");

		// Then — the server accepts any case and stores upper case
		assertThat(Pattern.compile(pattern).matcher("1m8gdm9axkp042788").matches()).as(pattern).isTrue();
		assertThat(Pattern.compile(pattern).matcher("1M8GDM9AXKP042788").matches()).as(pattern).isTrue();
	}

	@Test
	void shouldDocumentABookingExampleThatActuallyBooks() throws Exception {
		// Given — the request example Swagger UI pre-fills for POST /appointments
		Map<String, Object> media = JsonPath.read(apiDocs(),
				"$.paths['/api/v1/appointments'].post.requestBody.content['application/json']");
		Object example = media.get("example");
		if (example == null && media.get("examples") instanceof Map<?, ?> examples && !examples.isEmpty()) {
			example = ((Map<?, ?>) examples.values().iterator().next()).get("value");
		}
		assertThat(example).as("request example (example or examples) in %s", media).isNotNull();
		Guest.deleteBookingsAndGuests(jdbc);

		try {
			// When — sent unchanged
			MvcResult result = mvc.perform(post("/api/v1/appointments").contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(example))).andReturn();

			// Then
			assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
		}
		finally {
			Guest.deleteBookingsAndGuests(jdbc);
		}
	}

	/** "METHOD /path STATUS" to the response object, for every documented response. */
	private static List<Map.Entry<String, Map<String, Object>>> responses(String doc) {
		Map<String, Map<String, Map<String, Object>>> paths = JsonPath.read(doc, "$.paths");
		List<Map.Entry<String, Map<String, Object>>> all = new ArrayList<>();
		paths.forEach((path, operations) -> operations.forEach((method, operation) -> {
			@SuppressWarnings("unchecked")
			Map<String, Map<String, Object>> responses = (Map<String, Map<String, Object>>) ((Map<String, Object>) operation)
				.get("responses");
			responses.forEach((status, response) -> all.add(Map.entry(method + " " + path + " " + status, response)));
		}));
		return all;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> contentOf(Object response) {
		Object content = ((Map<String, Object>) response).get("content");
		return content == null ? Map.of() : (Map<String, Object>) content;
	}

	// ── helpers ────────────────────────────────────────────────────────────

	private String apiDocs() throws Exception {
		return mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	/** The properties of the schema that {@code property} of {@code schema} refers to. */
	private static Map<String, Object> properties(String doc, String schema, String property) {
		String nested = schemaName(
				JsonPath.read(doc, "$.components.schemas." + schema + ".properties." + property + "['$ref']"));
		return JsonPath.read(doc, "$.components.schemas." + nested + ".properties");
	}

	private static String schemaName(String ref) {
		assertThat(ref).startsWith("#/components/schemas/");
		return ref.substring("#/components/schemas/".length());
	}

	private static Map<String, Object> withoutServers(String yaml) {
		Map<String, Object> document = new Yaml().load(yaml);
		document.remove("servers");
		return document;
	}

}
