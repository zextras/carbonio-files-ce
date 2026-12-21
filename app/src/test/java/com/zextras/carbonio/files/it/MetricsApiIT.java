// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.it;

import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.api.utilities.GraphqlCommandBuilder;
import com.zextras.carbonio.files.it.support.AbstractFilesIT;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@code GET /internal/metrics} is an unauthenticated route served by the
 * carbonio-quarkus-extensions metrics extension. Prometheus 3.x refuses a scrape whose Content-Type
 * is not the text format 0.0.4 (or OpenMetrics), so the header is asserted for requests with and
 * without an {@code Accept} header.
 */
class MetricsApiIT extends AbstractFilesIT {

  private static final String USER_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final String COOKIE = "ZM_AUTH_TOKEN=fake-token";

  private static final Pattern VALID_CONTENT_TYPE =
      Pattern.compile("^text/plain;\\s*version=0\\.0\\.4(;.*)?$");

  private static final Pattern UPLOADS_SERIES =
      Pattern.compile("^carbonio_files_uploads_total\\{[^}]*uri=\"%s\"[^}]*\\}\\s+\\d+(\\.\\d+)?$");

  @BeforeAll
  static void registerUser() {
    FilesStackTestResource.getUserManagementService().registerToken("fake-token", USER_ID);
  }

  @Test
  void givenNoAuthenticationTheMetricsEndpointShouldServeTheCarbonioMetrics() {
    // When
    Response response = RestAssured.given().get("/internal/metrics");

    // Then
    Assertions.assertThat(response.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(response.getContentType()).matches(VALID_CONTENT_TYPE);

    String body = response.getBody().asString();
    Assertions.assertThat(body.lines())
        .anyMatch(line -> matchesUploadsSeries(line, "/upload"))
        .anyMatch(line -> matchesUploadsSeries(line, "/upload/version"))
        .anyMatch(line -> line.startsWith("process_resident_memory_bytes"))
        .anyMatch(line -> line.startsWith("jvm_memory_used_bytes"))
        .anyMatch(line -> line.startsWith("jvm_threads_live_threads"))
        .anyMatch(line -> line.startsWith("agroal_active_count{datasource=\"default\""))
        .anyMatch(line -> line.startsWith("agroal_acquire_count_total{datasource=\"default\""));
    Assertions.assertThat(body.lines())
        .filteredOn(line -> line.startsWith("carbonio_files_uploads_total"))
        .allMatch(line -> line.contains("service=\"carbonio-files\""));
    Assertions.assertThat(body).doesNotContain("files_upload_total");
  }

  @Test
  void givenTheFirstBackgroundRefreshTheUsageGaugesShouldBeExposed() throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    AssertionError last;
    do {
      try {
        assertUsageGauges(RestAssured.given().get("/internal/metrics").getBody().asString());
        return;
      } catch (AssertionError e) {
        last = e;
        Thread.sleep(200);
      }
    } while (System.nanoTime() < deadline);
    throw last;
  }

  private static void assertUsageGauges(String body) {
    Assertions.assertThat(body.lines())
        .anyMatch(
            line ->
                line.startsWith("carbonio_usage_files_nodes{") && line.contains("type=\"text\""));
  }

  @Test
  void givenASuccessfulAndAFailedQueryTheGraphqlOperationsShouldBeCountedWithTheirOutcome()
      throws Exception {
    // Given
    String nodeId = seedFolder("metricsFolder", LOCAL_ROOT, COOKIE);
    String missingId = UUID.randomUUID().toString();

    // When
    Response success = getNode(nodeId);
    Response failure = getNode(missingId);

    // Then
    Assertions.assertThat(success.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(success.jsonPath().getString("data.getNode.id")).isEqualTo(nodeId);
    Assertions.assertThat(failure.getStatusCode()).isEqualTo(200);
    String errorCode = failure.jsonPath().getString("errors[0].extensions.errorCode");
    Assertions.assertThat(errorCode).isEqualTo("NODE_NOT_FOUND");

    String body = RestAssured.given().get("/internal/metrics").getBody().asString();
    Assertions.assertThat(body.lines())
        .anyMatch(operationsSeries("getNode", "SUCCESS", "none"))
        .anyMatch(operationsSeries("getNode", "CLIENT_ERROR", errorCode));
  }

  private static Response getNode(String nodeId) {
    String query =
        GraphqlCommandBuilder.aQueryBuilder("getNode")
            .withString("node_id", nodeId)
            .withWantedResultFormat("{ id }")
            .build();
    return graphql(query, COOKIE);
  }

  private static Predicate<String> operationsSeries(
      String operation, String outcome, String error) {
    return line ->
        line.startsWith("carbonio_graphql_operations_seconds_count{")
            && line.contains("operation=\"" + operation + "\"")
            && line.contains("type=\"query\"")
            && line.contains("outcome=\"" + outcome + "\"")
            && line.contains("error=\"" + error + "\"")
            && line.contains("service=\"carbonio-files\"");
  }

  @Test
  void givenNoAcceptHeaderTheMetricsEndpointShouldStillServeAValidContentType() throws Exception {
    // When
    HttpRequest request =
        HttpRequest.newBuilder(
                URI.create(RestAssured.baseURI + ":" + RestAssured.port + "/internal/metrics"))
            .GET()
            .build();
    HttpResponse<String> response =
        HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

    // Then
    Assertions.assertThat(response.statusCode()).isEqualTo(200);
    Assertions.assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(
            contentType -> Assertions.assertThat(contentType).matches(VALID_CONTENT_TYPE));
  }

  private static boolean matchesUploadsSeries(String line, String uri) {
    return Pattern.compile(UPLOADS_SERIES.pattern().replace("%s", Pattern.quote(uri)))
        .matcher(line)
        .matches();
  }
}
