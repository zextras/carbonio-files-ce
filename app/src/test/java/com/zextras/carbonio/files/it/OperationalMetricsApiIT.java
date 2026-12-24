// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.it;

import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.it.support.AbstractFilesIT;
import io.restassured.RestAssured;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class OperationalMetricsApiIT extends AbstractFilesIT {

  private static final String USER_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final String COOKIE = "ZM_AUTH_TOKEN=fake-token";
  private static final String REQUESTS = "carbonio_files_dependency_requests_seconds_count";

  @BeforeAll
  static void registerUser() {
    FilesStackTestResource.getUserManagementService().registerToken("fake-token", USER_ID);
  }

  private static String scrape() {
    return RestAssured.given()
        .header("Accept", PROMETHEUS_TEXT)
        .get("/internal/metrics")
        .getBody()
        .asString();
  }

  @Test
  void everyDependencyRequestSeriesShouldBeExposedFromStartup() {
    String body = scrape();

    for (String operation :
        List.of("upload", "download", "copy", "delete", "bulk_delete", "liveness")) {
      for (String outcome : List.of("success", "failure")) {
        Assertions.assertThat(body.lines())
            .as("storage %s %s", operation, outcome)
            .anyMatch(line -> isRequests(line, "storage", operation, outcome));
      }
    }
    for (String operation :
        List.of(
            "image_preview",
            "image_thumbnail",
            "pdf_preview",
            "pdf_thumbnail",
            "document_preview",
            "document_thumbnail")) {
      for (String outcome : List.of("success", "failure")) {
        Assertions.assertThat(body.lines())
            .as("preview %s %s", operation, outcome)
            .anyMatch(line -> isRequests(line, "preview", operation, outcome));
      }
    }
  }

  @Test
  void theBlobDeletionAndTransferPoolSeriesShouldBeExposedFromStartup() {
    String body = scrape();

    for (String outcome : List.of("success", "failure", "unknown", "abandoned")) {
      Assertions.assertThat(body.lines())
          .as("blobs deleted %s", outcome)
          .anyMatch(
              line ->
                  line.startsWith("carbonio_files_blobs_deleted_total{")
                      && line.contains("outcome=\"" + outcome + "\""));
    }
    Assertions.assertThat(body.lines())
        .anyMatch(line -> line.startsWith("carbonio_files_transfer_rejected_total{"))
        .anyMatch(
            line ->
                line.startsWith("executor_pool_max_threads{")
                    && line.contains("name=\"carbonio.files.transfer\""))
        .anyMatch(
            line ->
                line.startsWith("executor_queued_tasks{")
                    && line.contains("name=\"carbonio.files.transfer\""));
  }

  @Test
  void anUploadAndADownloadShouldMoveTheStorageTimers() {
    double uploads = requests("upload", "success");
    double downloads = requests("download", "success");

    String nodeId =
        seedFile(
            "operational.txt", LOCAL_ROOT, "operational".getBytes(StandardCharsets.UTF_8), COOKIE);
    Assertions.assertThat(download(nodeId, COOKIE).getStatusCode()).isEqualTo(200);

    Assertions.assertThat(requests("upload", "success")).isGreaterThan(uploads);
    Assertions.assertThat(requests("download", "success")).isGreaterThan(downloads);
  }

  private static double requests(String operation, String outcome) {
    return scrape()
        .lines()
        .filter(line -> isRequests(line, "storage", operation, outcome))
        .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
        .findFirst()
        .orElseThrow(() -> new AssertionError("Series not found: " + operation));
  }

  private static boolean isRequests(
      String line, String dependency, String operation, String outcome) {
    return line.startsWith(REQUESTS + "{")
        && line.contains("dependency=\"" + dependency + "\"")
        && line.contains("operation=\"" + operation + "\"")
        && line.contains("outcome=\"" + outcome + "\"");
  }
}
