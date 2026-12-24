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
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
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
 * is not one it can parse. The assertions that parse the exposition send {@code Accept:
 * text/plain;version=0.0.4}, as a scrape does; a request without {@code Accept} gets OpenMetrics.
 */
class MetricsApiIT extends AbstractFilesIT {

  private static final String USER_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final String COOKIE = "ZM_AUTH_TOKEN=fake-token";
  private static final String INVITEE_COOKIE = "ZM_AUTH_TOKEN=fake-token-b";

  private static final Pattern VALID_CONTENT_TYPE =
      Pattern.compile("^text/plain;\\s*version=0\\.0\\.4(;.*)?$");

  @BeforeAll
  static void registerUser() {
    FilesStackTestResource.getUserManagementService().registerToken("fake-token", USER_ID);
    FilesStackTestResource.getUserManagementService()
        .registerToken("fake-token-b", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
  }

  @Test
  void givenNoAuthenticationTheMetricsEndpointShouldServeTheCarbonioMetrics() {
    // When
    Response response =
        RestAssured.given().header("Accept", PROMETHEUS_TEXT).get("/internal/metrics");

    // Then
    Assertions.assertThat(response.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(response.getContentType()).matches(VALID_CONTENT_TYPE);

    String body = response.getBody().asString();
    Assertions.assertThat(body.lines())
        .anyMatch(
            line ->
                isSeries(line, "carbonio_files_uploads_total", "kind=\"new\"", "source=\"user\""))
        .anyMatch(
            line ->
                isSeries(
                    line,
                    "carbonio_files_uploads_total",
                    "kind=\"version\"",
                    "source=\"internal\""))
        .anyMatch(
            line ->
                isSeries(
                    line, "carbonio_files_uploads_total", "kind=\"overwrite\"", "source=\"user\""))
        .anyMatch(
            line ->
                isSeries(
                    line,
                    "carbonio_files_uploaded_bytes_total",
                    "kind=\"new\"",
                    "source=\"internal\""))
        .anyMatch(
            line ->
                isSeries(
                    line, "carbonio_files_downloads_total", "source=\"user\"", "scope=\"zip\""))
        .anyMatch(
            line ->
                isSeries(
                    line,
                    "carbonio_files_downloads_total",
                    "source=\"public_link\"",
                    "scope=\"single\""))
        .anyMatch(
            line ->
                isSeries(
                    line,
                    "carbonio_files_downloads_total",
                    "source=\"internal\"",
                    "scope=\"single\""))
        .noneMatch(
            line ->
                isSeries(
                    line, "carbonio_files_downloads_total", "source=\"internal\"", "scope=\"zip\""))
        .anyMatch(line -> line.startsWith("carbonio_files_invites_accepted_total{"))
        .noneMatch(line -> line.startsWith("carbonio_files_shares_granted_total"))
        .anyMatch(line -> line.startsWith("process_resident_memory_bytes"))
        .anyMatch(line -> line.startsWith("jvm_memory_used_bytes"))
        .anyMatch(line -> line.startsWith("jvm_threads_live_threads"))
        .anyMatch(line -> line.startsWith("agroal_active_count{datasource=\"default\""))
        .anyMatch(line -> line.startsWith("agroal_acquire_count_total{datasource=\"default\""));
    Assertions.assertThat(body.lines())
        .filteredOn(line -> line.startsWith("carbonio_files_uploads_total"))
        .allMatch(line -> line.contains("service=\"carbonio-files\""));
    Assertions.assertThat(body).doesNotContain("files_upload_total");
    Assertions.assertThat(body.lines())
        .filteredOn(line -> line.startsWith("carbonio_files_uploads_total"))
        .noneMatch(line -> line.contains("uri="));
  }

  @Test
  void givenTheFirstBackgroundRefreshTheUsageGaugesShouldBeExposed() throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    AssertionError last;
    do {
      try {
        assertUsageGauges(
            RestAssured.given()
                .header("Accept", PROMETHEUS_TEXT)
                .get("/internal/metrics")
                .getBody()
                .asString());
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
                isSeries(line, "carbonio_usage_files_nodes", "type=\"text\"", "state=\"active\""))
        .anyMatch(
            line ->
                isSeries(
                    line, "carbonio_usage_files_nodes", "type=\"folder\"", "state=\"trashed\""))
        .anyMatch(line -> line.startsWith("carbonio_usage_files_bytes{"))
        .anyMatch(line -> line.startsWith("carbonio_usage_files_owners{"))
        .anyMatch(line -> line.startsWith("carbonio_usage_files_active_users_last1d{"))
        .anyMatch(line -> line.startsWith("carbonio_usage_files_active_users_last7d{"))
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
                    "permission=\"read_and_share\"",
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
    String nodeId =
        seedFile("versions.txt", LOCAL_ROOT, "v1".getBytes(StandardCharsets.UTF_8), COOKIE);
    double versions = uploads("version", "user");
    double overwrites = uploads("overwrite", "user");

    Response version =
        uploadVersion(nodeId, "v2".getBytes(StandardCharsets.UTF_8), "versions.txt", false, COOKIE);
    Response overwrite =
        uploadVersion(nodeId, "v3".getBytes(StandardCharsets.UTF_8), "versions.txt", true, COOKIE);

    Assertions.assertThat(version.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(overwrite.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(uploads("version", "user")).isEqualTo(versions + 1);
    Assertions.assertThat(uploads("overwrite", "user")).isEqualTo(overwrites + 1);
  }

  @Test
  void givenADownloadOnlyTheUserSingleSeriesShouldGrow() {
    String nodeId =
        seedFile("download.txt", LOCAL_ROOT, "content".getBytes(StandardCharsets.UTF_8), COOKIE);
    double single = downloads("user", "single");
    double zip = downloads("user", "zip");

    Response response = download(nodeId, COOKIE);
    Response check =
        RestAssured.given().header("Cookie", COOKIE).get("/download/" + nodeId + "/check");
    Response emptyZip = downloadMultiple(List.of(UUID.randomUUID().toString()), COOKIE);
    Response missing = download(UUID.randomUUID().toString(), COOKIE);

    Assertions.assertThat(response.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(check.getStatusCode()).isEqualTo(204);
    Assertions.assertThat(missing.getStatusCode()).isEqualTo(404);
    Assertions.assertThat(emptyZip.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(downloads("user", "single")).isEqualTo(single + 1);
    Assertions.assertThat(downloads("user", "zip")).isEqualTo(zip);
  }

  @Test
  void givenACreatedShareTheInviteCounterShouldNotGrow() {
    String nodeId = seedFolder("sharedForMetrics", LOCAL_ROOT, COOKIE);
    double invited = invitesAccepted();

    seedShare(
        nodeId, "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", ACL.SharePermission.READ_ONLY, COOKIE);

    Assertions.assertThat(invitesAccepted()).isEqualTo(invited);
  }

  @Test
  void givenCollaborationLinkClicksOnlyThoseThatCreateOrChangeAShareShouldBeCounted() {
    String nodeId = seedFolder("invitedFolder", LOCAL_ROOT, COOKIE);
    String readOnly = createCollaborationLinkId(nodeId, "READ_ONLY");
    String readAndWrite = createCollaborationLinkId(nodeId, "READ_AND_WRITE");
    double invited = invitesAccepted();

    Assertions.assertThat(click(readOnly, COOKIE).getStatusCode()).isEqualTo(307);
    Assertions.assertThat(invitesAccepted()).as("owner click").isEqualTo(invited);

    Assertions.assertThat(click(readOnly, INVITEE_COOKIE).getStatusCode()).isEqualTo(307);
    Assertions.assertThat(invitesAccepted()).as("first invitee click").isEqualTo(invited + 1);

    Assertions.assertThat(click(readOnly, INVITEE_COOKIE).getStatusCode()).isEqualTo(307);
    Assertions.assertThat(invitesAccepted()).as("identical second click").isEqualTo(invited + 1);

    Assertions.assertThat(click(readAndWrite, INVITEE_COOKIE).getStatusCode()).isEqualTo(307);
    Assertions.assertThat(invitesAccepted()).as("permission change").isEqualTo(invited + 2);

    Assertions.assertThat(click(readAndWrite, INVITEE_COOKIE).getStatusCode()).isEqualTo(307);
    Assertions.assertThat(invitesAccepted()).as("repeated permission").isEqualTo(invited + 2);
  }

  @Test
  void givenInternalAndPublicTransfersTheirOwnSeriesShouldGrow() {
    double internalUploads = uploads("new", "internal");
    double internalDownloads = downloads("internal", "single");
    double publicDownloads = downloads("public_link", "single");
    double userDownloads = downloads("user", "single");

    Response internalUpload =
        RestAssured.given()
            .header(
                "Filename",
                Base64.getEncoder().encodeToString("internal.txt".getBytes(StandardCharsets.UTF_8)))
            .body("internal".getBytes(StandardCharsets.UTF_8))
            .post("/internal/accounts/" + USER_ID + "/upload");
    Assertions.assertThat(internalUpload.getStatusCode()).isEqualTo(200);
    String nodeId = internalUpload.jsonPath().getString("nodeId");
    Assertions.assertThat(
            RestAssured.given()
                .get("/internal/accounts/" + USER_ID + "/download/" + nodeId)
                .getStatusCode())
        .isEqualTo(200);

    String mutation =
        GraphqlCommandBuilder.aMutationBuilder("createLink")
            .withString("node_id", nodeId)
            .withWantedResultFormat("{ url }")
            .build();
    String url = graphql(mutation, COOKIE).jsonPath().getString("data.createLink.url");
    String publicId = url.substring(url.length() - 50);
    Assertions.assertThat(RestAssured.given().get("/link/" + publicId).getStatusCode())
        .isEqualTo(200);

    Assertions.assertThat(uploads("new", "internal")).isEqualTo(internalUploads + 1);
    Assertions.assertThat(downloads("internal", "single")).isEqualTo(internalDownloads + 1);
    Assertions.assertThat(downloads("public_link", "single")).isEqualTo(publicDownloads + 1);
    Assertions.assertThat(downloads("user", "single")).isEqualTo(userDownloads);
  }

  @Test
  void givenAMultipleDownloadTheUserZipSeriesShouldGrow() {
    String nodeId = seedFile("zip.txt", LOCAL_ROOT, "zip".getBytes(StandardCharsets.UTF_8), COOKIE);
    double zip = downloads("user", "zip");
    double single = downloads("user", "single");

    Response response = downloadMultiple(List.of(nodeId), COOKIE);

    Assertions.assertThat(response.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(downloads("user", "zip")).isEqualTo(zip + 1);
    Assertions.assertThat(downloads("user", "single")).isEqualTo(single);
  }

  private static String createCollaborationLinkId(String nodeId, String permission) {
    String mutation =
        GraphqlCommandBuilder.aMutationBuilder("createCollaborationLink")
            .withString("node_id", nodeId)
            .withEnumLiteral("permission", permission)
            .withWantedResultFormat("{ url }")
            .build();
    String url = graphql(mutation, COOKIE).jsonPath().getString("data.createCollaborationLink.url");
    return url.substring(url.length() - 8);
  }

  private static Response click(String invitationId, String cookie) {
    return RestAssured.given()
        .redirects()
        .follow(false)
        .header("Cookie", cookie)
        .get("/invite/" + invitationId);
  }

  private static double uploads(String kind, String source) {
    return seriesValue(
        "carbonio_files_uploads_total", "kind=\"" + kind + "\"", "source=\"" + source + "\"");
  }

  private static double uploadedBytes(String kind, String source) {
    return seriesValue(
        "carbonio_files_uploaded_bytes_total",
        "kind=\"" + kind + "\"",
        "source=\"" + source + "\"");
  }

  private static double downloads(String source, String scope) {
    return seriesValue(
        "carbonio_files_downloads_total", "source=\"" + source + "\"", "scope=\"" + scope + "\"");
  }

  private static double invitesAccepted() {
    return seriesValue("carbonio_files_invites_accepted_total");
  }

  private static double seriesValue(String metric, String... labels) {
    String body =
        RestAssured.given()
            .header("Accept", PROMETHEUS_TEXT)
            .get("/internal/metrics")
            .getBody()
            .asString();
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

    String body =
        RestAssured.given()
            .header("Accept", PROMETHEUS_TEXT)
            .get("/internal/metrics")
            .getBody()
            .asString();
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

  private static Predicate<String> operationsSeries(String field, String outcome, String error) {
    return line ->
        line.startsWith("carbonio_graphql_operations_seconds_count{")
            && line.contains("field=\"" + field + "\"")
            && line.contains("type=\"query\"")
            && line.contains("outcome=\"" + outcome + "\"")
            && line.contains("error=\"" + error + "\"")
            && line.contains("service=\"carbonio-files\"");
  }

  @Test
  void givenPrometheusDefaultAcceptHeaderTheMetricsEndpointShouldServeTextFormat004() {
    Response response =
        RestAssured.given()
            .header(
                "Accept",
                "application/vnd.google.protobuf;proto=io.prometheus.client.MetricFamily;"
                    + "encoding=delimited;q=0.6,"
                    + "application/openmetrics-text;version=1.0.0;escaping=allow-utf-8;q=0.5,"
                    + "application/openmetrics-text;version=0.0.1;q=0.4,"
                    + "text/plain;version=1.0.0;escaping=allow-utf-8;q=0.3,"
                    + "text/plain;version=0.0.4;q=0.2,*/*;q=0.1")
            .get("/internal/metrics");

    Assertions.assertThat(response.getStatusCode()).isEqualTo(200);
    Assertions.assertThat(response.getContentType()).matches(VALID_CONTENT_TYPE);
    Assertions.assertThat(response.getBody().asString()).contains("carbonio_files_uploads_total");
  }

  @Test
  void givenNoAcceptHeaderTheMetricsEndpointShouldServeOpenMetrics() throws Exception {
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
            contentType ->
                Assertions.assertThat(contentType).startsWith("application/openmetrics-text"));
    Assertions.assertThat(response.body()).contains("carbonio_files_uploads_total{");
    Assertions.assertThat(response.body().stripTrailing()).endsWith("# EOF");
  }
}
