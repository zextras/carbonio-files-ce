// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.tasks;

import com.zextras.carbonio.files.FilesStackTestResource;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

@QuarkusTest
@QuarkusTestResource(FilesStackTestResource.class)
class SchedulerMetricsTest {

  private static final String PROMETHEUS_TEXT = "text/plain;version=0.0.4";

  @Inject PurgeService purgeService;

  @Test
  void givenAScheduledMethodRunTheSchedulerTimerShouldBeExported() {
    purgeService.scheduledReservationPurge();

    String body =
        RestAssured.given()
            .header("Accept", PROMETHEUS_TEXT)
            .get("/internal/metrics")
            .getBody()
            .asString();
    Assertions.assertThat(body.lines())
        .anyMatch(
            l ->
                l.startsWith("scheduled_methods_seconds_count")
                    && l.contains("method=\"scheduledReservationPurge\""));
  }
}
