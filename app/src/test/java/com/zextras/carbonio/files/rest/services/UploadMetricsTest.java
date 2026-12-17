// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.services;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class UploadMetricsTest {

  @Test
  void givenAFreshRegistryStartupShouldRegisterBothUploadSeriesAtZero() {
    // Given
    SimpleMeterRegistry registry = new SimpleMeterRegistry();

    // When
    new UploadMetrics(registry).registerAtStartup(null);

    // Then
    Assertions.assertThat(
            registry.get("carbonio.files.uploads").tag("uri", "/upload").counter().count())
        .isZero();
    Assertions.assertThat(
            registry.get("carbonio.files.uploads").tag("uri", "/upload/version").counter().count())
        .isZero();
    Assertions.assertThat(registry.getMeters()).hasSize(2);
  }
}
