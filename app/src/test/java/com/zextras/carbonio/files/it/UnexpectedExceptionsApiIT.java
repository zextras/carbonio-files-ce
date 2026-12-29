// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.it;

import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.it.support.AbstractFilesIT;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class UnexpectedExceptionsApiIT extends AbstractFilesIT {

  private static final String OWNER_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final String COOKIE = "ZM_AUTH_TOKEN=fake-token";
  private static final String COUNTER = "carbonio_unexpected_exceptions_total";

  @BeforeAll
  static void registerUsers() {
    FilesStackTestResource.getUserManagementService().registerToken("fake-token", OWNER_ID);
  }

  private static String scrape() {
    return RestAssured.given()
        .header("Accept", PROMETHEUS_TEXT)
        .get("/internal/metrics")
        .getBody()
        .asString();
  }

  private static double sum(String metric, String... labels) {
    return scrape()
        .lines()
        .filter(line -> line.startsWith(metric + "{"))
        .filter(
            line -> {
              for (String label : labels) {
                if (!line.contains(label)) {
                  return false;
                }
              }
              return true;
            })
        .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
        .sum();
  }

  private static double unexpected(String api, String call) {
    return sum(COUNTER, "api=\"" + api + "\"", "call=\"" + call + "\"");
  }

  private static Response gql(String operation, String query) {
    return RestAssured.given()
        .contentType("application/json")
        .header("Cookie", COOKIE)
        .body(Map.of("operationName", operation, "query", query))
        .post("/graphql/");
  }

  @Test
  void givenAnUnexpectedRestFailureThenItIsCountedWithTheRouteTemplateOfTheHttpServerMetric() {
    double before = unexpected("rest", "POST /upload-to");
    double serverErrorsBefore =
        sum(
            "http_server_requests_seconds_count",
            "uri=\"/upload-to\"",
            "method=\"POST\"",
            "status=\"500\"");

    Response response =
        RestAssured.given()
            .header("Cookie", COOKIE)
            .contentType("application/json")
            .body("{}")
            .post("/upload-to");

    Assertions.assertThat(response.getStatusCode()).isEqualTo(500);
    Assertions.assertThat(unexpected("rest", "POST /upload-to")).isEqualTo(before + 1);
    Assertions.assertThat(
            sum(
                COUNTER,
                "api=\"rest\"",
                "call=\"POST /upload-to\"",
                "exception=\"NullPointerException\""))
        .isGreaterThanOrEqualTo(before + 1);
    Assertions.assertThat(
            sum(
                "http_server_requests_seconds_count",
                "uri=\"/upload-to\"",
                "method=\"POST\"",
                "status=\"500\""))
        .isEqualTo(serverErrorsBefore + 1);
  }

  @Test
  void givenExpectedRestFailuresThenNothingIsCounted() {
    double before = sum(COUNTER, "api=\"rest\"");

    Response wrongVerb =
        RestAssured.given()
            .header("Cookie", COOKIE)
            .contentType("application/json")
            .body("{}")
            .get("/upload-to");
    Response missingNode =
        RestAssured.given().header("Cookie", COOKIE).get("/download/" + UUID.randomUUID());

    Assertions.assertThat(wrongVerb.getStatusCode()).isEqualTo(400);
    Assertions.assertThat(missingNode.getStatusCode()).isEqualTo(404);
    Assertions.assertThat(sum(COUNTER, "api=\"rest\"")).isEqualTo(before);
  }

  @Test
  void givenAnUnexpectedFailureInAGraphqlFieldThenItIsCountedOncePerRootField() throws Exception {
    String keyword = "unexpected-counter";
    String parentId = seedFolder(keyword + "-parent", LOCAL_ROOT, COOKIE);
    seedFolder(keyword + "-one", parentId, COOKIE);
    seedFolder(keyword + "-two", parentId, COOKIE);
    double before = unexpected("graphql", "findNodes");
    double timerBefore =
        sum(
            "carbonio_graphql_operations_seconds_count",
            "field=\"findNodes\"",
            "outcome=\"SERVER_ERROR\"");
    StringBuilder fields = new StringBuilder();
    for (int i = 0; i < 3; i++) {
      fields
          .append("a")
          .append(i)
          .append(": findNodes(keywords: [\"")
          .append(keyword)
          .append("\"], limit: 10) { nodes { id parent { id } } } ");
    }

    Response response;
    try (Connection connection = jdbcConnection();
        Statement statement = connection.createStatement()) {
      statement.execute(
          "UPDATE node SET node_type = 'R06_BOGUS' WHERE node_id = '" + parentId + "'");
      try {
        response = gql("UnexpectedCounter", "query UnexpectedCounter { " + fields + "}");
      } finally {
        statement.execute(
            "UPDATE node SET node_type = 'FOLDER' WHERE node_id = '" + parentId + "'");
      }
    }

    Assertions.assertThat(response.jsonPath().getList("errors")).hasSize(3);
    Assertions.assertThat(unexpected("graphql", "findNodes")).isEqualTo(before + 3);
    Assertions.assertThat(
            sum(
                "carbonio_graphql_operations_seconds_count",
                "field=\"findNodes\"",
                "outcome=\"SERVER_ERROR\""))
        .isEqualTo(timerBefore + 3);
  }

  @Test
  void givenAnUnparsableIdThenTheGraphqlCallIsCountedWithTheExceptionClass() {
    double before =
        sum(
            COUNTER,
            "api=\"graphql\"",
            "call=\"deleteCollaborationLinks\"",
            "exception=\"NumberFormatException\"");

    Response response =
        gql(
            "UnparsableId",
            "mutation UnparsableId { deleteCollaborationLinks(collaboration_link_ids:"
                + " [\"zzzzzzzz-zzzz-zzzz-zzzz-zzzzzzzzzzzz\"]) }");

    Assertions.assertThat(response.jsonPath().getString("errors[0].message"))
        .isEqualTo("System error");
    Assertions.assertThat(
            sum(
                COUNTER,
                "api=\"graphql\"",
                "call=\"deleteCollaborationLinks\"",
                "exception=\"NumberFormatException\""))
        .isEqualTo(before + 1);
  }

  @Test
  void givenAnExpectedGraphqlFailureThenNothingIsCounted() throws Exception {
    double before = sum(COUNTER, "api=\"graphql\"");

    Response response =
        gql(
            "ExpectedFailure",
            "query ExpectedFailure { getNode(node_id: \"" + UUID.randomUUID() + "\") { id } }");

    Assertions.assertThat(response.jsonPath().getString("errors[0].extensions.errorCode"))
        .isEqualTo("NODE_NOT_FOUND");
    Assertions.assertThat(sum(COUNTER, "api=\"graphql\"")).isEqualTo(before);
  }
}
