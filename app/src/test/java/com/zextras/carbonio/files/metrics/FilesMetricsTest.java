// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import static org.mockito.Mockito.mock;

import com.zextras.carbonio.files.dal.repositories.impl.Transactions;
import com.zextras.carbonio.files.dal.repositories.interfaces.FileVersionRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.LinkRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class FilesMetricsTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final FilesMetrics metrics =
      new FilesMetrics(
          registry,
          mock(NodeRepository.class),
          mock(FileVersionRepository.class),
          mock(LinkRepository.class),
          new Transactions());

  @Test
  void givenAFreshRegistryCreationShouldRegisterBothUploadSeriesAtZero() {
    Assertions.assertThat(
            registry.get("carbonio.files.uploads").tag("uri", "/upload").counter().count())
        .isZero();
    Assertions.assertThat(
            registry.get("carbonio.files.uploads").tag("uri", "/upload/version").counter().count())
        .isZero();
    Assertions.assertThat(registry.getMeters()).hasSize(2);
  }

  @Test
  void givenAnUploadUriRecordUploadShouldIncrementOnlyThatSeries() {
    metrics.recordUpload("/upload");
    metrics.recordUpload("/upload/version");
    metrics.recordUpload("/upload/version");

    Assertions.assertThat(
            registry.get("carbonio.files.uploads").tag("uri", "/upload").counter().count())
        .isEqualTo(1);
    Assertions.assertThat(
            registry.get("carbonio.files.uploads").tag("uri", "/upload/version").counter().count())
        .isEqualTo(2);
  }
}
