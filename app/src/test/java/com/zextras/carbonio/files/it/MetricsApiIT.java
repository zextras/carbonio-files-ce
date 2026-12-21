// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.it;

import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.api.utilities.GraphqlCommandBuilder;
import com.zextras.carbonio.files.dal.dao.ebean.ACL;
import com.zextras.carbonio.files.it.support.AbstractFilesIT;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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
        .anyMatch(line -> isSeries(line, "carbonio_files_uploads_total", "kind=\"new\"", "source=\"user\""))
        .anyMatch(line -> isSeries(line, "carbonio_files_uploads_total", "kind=\"version\"", "source=\"internal\""))
        .anyMatch(line -> isSeries(line, "carbonio_files_uploads_total", "kind=\"overwrite\"", "source=\"user\""))
        .anyMatch(line -> isSeries(line, "carbonio_files_uploaded_bytes_total", "kind=\"new\"", "source=\"internal\""))
        .anyMatch(line -> isSeries(line, "carbonio_files_downloads_total", "source=\"user\"", "scope=\"zip\""))
        .anyMatch(line -> isSeries(line, "carbonio_files_downloads_total", "source=\"public_link\"", "scope=\"single\""))
        .anyMatch(line -> isSeries(line, "carbonio_files_downloads_total", "source=\"internal\"", "scope=\"zip\""))
        .anyMatch(line -> isSeries(line, "carbonio_files_shares_granted_total", "origin=\"share\""))
        .anyMatch(line -> isSeries(line, "carbonio_files_shares_granted_total", "origin=\"invite\""))
        .anyMatch(line -> line.startsWith("process_resident_memory_bytes"))
        .anyMatch(line -> line.startsWith("jvm_memory_used_bytes"))
        .anyMatch(line -> line.startsWith("jvm_threads_live_threads"))
        .anyMatch(line -> line.startsWith("agroal_active_count{datasource=\"default\""))
        .anyMatch(line -> line.startsWith("agroal_acquire_count_total{datasource=\"default\""));
    Assertions.assertThat(body.lines())
        .filteredOn(line -> line.startsWith("carbonio_files_uploads_total"))
        .allMatch(line -> line.contains("service=\"carbonio-files\""));
    Assertions.assertThat(body).doesNotContain("files_upload_total").doesNotContain("uri=\"/upload");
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
                line.startsWith("carbonio_usage_files_nodes{") && line.contains("type=\"text\""))
        .anyMatch(line -> line.startsWith("carbonio_usage_files_bytes{"))
        .anyMatch(line -> line.startsWith("carbonio_usage_files_owners{"))
        .anyMatch(line -> line.startsWith("carbonio_usage_files_active_users_last30d{"))
        .anyMatch(
            line ->
                isSeries(
                    line,
                    "carbonio_usage_files_shares",
                    "permission=\"read_write_and_share\"",
                    "origin=\"invite\""))
        .anyMatch(
            line ->
                isSeries(
                    line,
                    "carbonio_usage_files_shares",
                    "permission=\"other\"",
                    "origin=\"share\""))
        .anyMatch(
            line ->
                isSeries(
                    line,
                    "carbonio_usage_files_public_links",
                    "state=\"expired\"",
                    "protected=\"true\""))
        .anyMatch(
            line ->
                isSeries(
                    line,
                    "carbonio_usage_files_public_links",
                    "state=\"active\"",
                    "protected=\"false\""));
  }

  @Test
  void givenAnUploadTheUserNewUploadSeriesAndTheUploadedBytesShouldGrow() {
    double uploads = uploads("new", "user");
    double bytes = uploadedBytes("new", "user");
    byte[] content = "hello metrics".getBytes(StandardCharsets.UTF_8);

    Response response = upload(null, null, content, "metrics.txt", COOKIE);

    Assertions.assertThat(response.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(uploads("new", "user")).isEqualTo(uploads + 1);
    Assertions.assertThat(uploadedBytes("new", "user")).isEqualTo(bytes + content.length);
  }

  @Test
  void givenANewVersionAndAnOverwriteTheirUserSeriesShouldGrow() {
    String nodeId = seedFile("versions.txt", LOCAL_ROOT, "v1".getBytes(StandardCharsets.UTF_8), COOKIE);
    double versions = uploads("version", "user");
    double overwrites = uploads("overwrite", "user");

    Response version = uploadVersion(nodeId, "v2".getBytes(StandardCharsets.UTF_8), "versions.txt", false, COOKIE);
    Response overwrite = uploadVersion(nodeId, "v3".getBytes(StandardCharsets.UTF_8), "versions.txt", true, COOKIE);

    Assertions.assertThat(version.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(overwrite.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(uploads("version", "user")).isEqualTo(versions + 1);
    Assertions.assertThat(uploads("overwrite", "user")).isEqualTo(overwrites + 1);
  }

  @Test
  void givenADownloadOnlyTheUserSingleSeriesShouldGrow() {
    String nodeId = seedFile("download.txt", LOCAL_ROOT, "content".getBytes(StandardCharsets.UTF_8), COOKIE);
    double single = downloads("user", "single");
    double zip = downloads("user", "zip");

    Response response = download(nodeId, COOKIE);
    Response check = RestAssured.given().header("Cookie", COOKIE).get("/download/" + nodeId + "/check");
    Response missing = download(UUID.randomUUID().toString(), COOKIE);

    Assertions.assertThat(response.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(check.getStatusCode()).isEqualTo(204);
    Assertions.assertThat(missing.getStatusCode()).isEqualTo(404);
    Assertions.assertThat(downloads("user", "single")).isEqualTo(single + 1);
    Assertions.assertThat(downloads("user", "zip")).isEqualTo(zip);
  }

  @Test
  void givenACreatedShareTheShareOriginSeriesShouldGrow() {
    String nodeId = seedFolder("sharedForMetrics", LOCAL_ROOT, COOKIE);
    double granted = sharesGranted("share");
    double invited = sharesGranted("invite");

    seedShare(nodeId, "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", ACL.SharePermission.READ_ONLY, COOKIE);

    Assertions.assertThat(sharesGranted("share")).isEqualTo(granted + 1);
    Assertions.assertThat(sharesGranted("invite")).isEqualTo(invited);
  }

  private static double uploads(String kind, String source) {
    return seriesValue("carbonio_files_uploads_total", "kind=\"" + kind + "\"", "source=\"" + source + "\"");
  }

  private static double uploadedBytes(String kind, String source) {
    return seriesValue("carbonio_files_uploaded_bytes_total", "kind=\"" + kind + "\"", "source=\"" + source + "\"");
  }

  private static double downloads(String source, String scope) {
    return seriesValue("carbonio_files_downloads_total", "source=\"" + source + "\"", "scope=\"" + scope + "\"");
  }

  private static double sharesGranted(String origin) {
    return seriesValue("carbonio_files_shares_granted_total", "origin=\"" + origin + "\"");
  }

  private static double seriesValue(String metric, String... labels) {
    String body = RestAssured.given().get("/internal/metrics").getBody().asString();
    return body.lines()
        .filter(line -> isSeries(line, metric, labels))
        .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
        .findFirst()
        .orElseThrow(() -> new AssertionError("Series not found: " + metric));
  }

  private static boolean isSeries(String line, String metric, String... labels) {
    if (!line.startsWith(metric + "{")) {
      return false;
    }
    for (String label : labels) {
      if (!line.contains(label)) {
        return false;
      }
    }
    return true;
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
}
