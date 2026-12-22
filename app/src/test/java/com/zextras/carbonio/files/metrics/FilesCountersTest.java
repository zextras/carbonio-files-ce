// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import com.zextras.carbonio.files.metrics.FilesCounters.DownloadScope;
import com.zextras.carbonio.files.metrics.FilesCounters.DownloadSource;
import com.zextras.carbonio.files.metrics.FilesCounters.UploadKind;
import com.zextras.carbonio.files.metrics.FilesCounters.UploadSource;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class FilesCountersTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final FilesCounters counters = new FilesCounters(registry);

  private Counter counter(String name, String... tags) {
    return registry.get(name).tags(tags).counter();
  }

  @Test
  void givenAFreshRegistryCreationShouldRegisterEveryCounterSeriesAtZero() {
    for (String kind : List.of("new", "version", "overwrite")) {
      for (String source : List.of("user", "internal")) {
        Assertions.assertThat(counter("carbonio.files.uploads", "kind", kind, "source", source))
            .extracting(Counter::count)
            .isEqualTo(0.0);
        Assertions.assertThat(counter("carbonio.files.uploaded", "kind", kind, "source", source))
            .extracting(Counter::count)
            .isEqualTo(0.0);
      }
    }
    for (List<String> reachable :
        List.of(
            List.of("user", "single"),
            List.of("user", "zip"),
            List.of("public_link", "single"),
            List.of("public_link", "zip"),
            List.of("internal", "single"))) {
      Assertions.assertThat(
              counter(
                  "carbonio.files.downloads",
                  "source",
                  reachable.get(0),
                  "scope",
                  reachable.get(1)))
          .extracting(Counter::count)
          .isEqualTo(0.0);
    }
    Assertions.assertThat(counter("carbonio.files.invites.accepted").count()).isZero();
    Assertions.assertThat(registry.getMeters()).hasSize(12 + 5 + 1);
  }

  @Test
  void givenAFreshRegistryEveryCounterShouldHaveADescription() {
    Assertions.assertThat(registry.getMeters())
        .extracting(Meter::getId)
        .allSatisfy(id -> Assertions.assertThat(id.getDescription()).isNotBlank());
  }

  @Test
  void givenAnUploadRecordUploadShouldIncrementOnlyThatSeriesAndAddTheBytes() {
    counters.recordUpload(UploadKind.NEW, UploadSource.USER, 10);
    counters.recordUpload(UploadKind.NEW, UploadSource.USER, 5);
    counters.recordUpload(UploadKind.OVERWRITE, UploadSource.INTERNAL, 7);

    Assertions.assertThat(
            counter("carbonio.files.uploads", "kind", "new", "source", "user").count())
        .isEqualTo(2);
    Assertions.assertThat(
            counter("carbonio.files.uploaded", "kind", "new", "source", "user").count())
        .isEqualTo(15);
    Assertions.assertThat(
            counter("carbonio.files.uploads", "kind", "overwrite", "source", "internal").count())
        .isEqualTo(1);
    Assertions.assertThat(
            counter("carbonio.files.uploaded", "kind", "overwrite", "source", "internal").count())
        .isEqualTo(7);
    Assertions.assertThat(
            counter("carbonio.files.uploads", "kind", "version", "source", "user").count())
        .isZero();
    Assertions.assertThat(
            counter("carbonio.files.uploaded", "kind", "new", "source", "user")
                .getId()
                .getBaseUnit())
        .isEqualTo("bytes");
  }

  @Test
  void givenADownloadRecordDownloadShouldIncrementOnlyThatSeries() {
    counters.recordDownload(DownloadSource.PUBLIC_LINK, DownloadScope.ZIP);

    Assertions.assertThat(
            counter("carbonio.files.downloads", "source", "public_link", "scope", "zip").count())
        .isEqualTo(1);
    Assertions.assertThat(
            counter("carbonio.files.downloads", "source", "user", "scope", "zip").count())
        .isZero();
  }

  @Test
  void givenAnAcceptedInviteRecordInviteAcceptedShouldIncrementTheCounter() {
    counters.recordInviteAccepted();
    counters.recordInviteAccepted();

    Assertions.assertThat(counter("carbonio.files.invites.accepted").count()).isEqualTo(2);
  }
}
