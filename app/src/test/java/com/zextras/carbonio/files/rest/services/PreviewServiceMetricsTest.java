// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.files.rest.types.PreviewQueryParameters;
import com.zextras.carbonio.preview.sdk.PreviewClient;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PreviewServiceMetricsTest {

  private PreviewClient client;
  private MeterRegistry registry;
  private PreviewService service;

  @BeforeEach
  void setUp() {
    client = mock(PreviewClient.class);
    registry = new SimpleMeterRegistry();
    service = new PreviewService(mock(NodeRepository.class), client, registry);
  }

  private long count(String operation, String outcome) {
    return registry
        .get("carbonio.files.dependency.requests")
        .tag("dependency", "preview")
        .tag("operation", operation)
        .tag("outcome", outcome)
        .timer()
        .count();
  }

  @Test
  void everyPreviewKindIsRegisteredAtZero() {
    for (String operation : PreviewService.OPERATIONS) {
      assertThat(count(operation, "success")).isZero();
      assertThat(count(operation, "failure")).isZero();
    }
    assertThat(PreviewService.OPERATIONS).hasSize(6);
  }

  @Test
  void aFailedCallIsTimedAsErrorUnderItsKindAndStaysAFailedTry() throws Exception {
    when(client.getThumbnailOfPdf(any())).thenThrow(new RuntimeException("preview down"));

    assertThat(
            service
                .getThumbnailOfPdf("owner", "node", 1, "100x100", new PreviewQueryParameters())
                .isFailure())
        .isTrue();

    assertThat(count("pdf_thumbnail", "failure")).isEqualTo(1);
    assertThat(count("pdf_thumbnail", "success")).isZero();
    assertThat(count("pdf_preview", "failure")).isZero();
  }
}
