// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Startup
@ApplicationScoped
public class FilesCounters {

  private static final String UPLOADS = "carbonio.files.uploads";
  private static final String UPLOADED = "carbonio.files.uploaded";
  private static final String DOWNLOADS = "carbonio.files.downloads";
  private static final String INVITES_ACCEPTED = "carbonio.files.invites.accepted";

  public enum UploadKind {
    NEW,
    VERSION,
    OVERWRITE
  }

  public enum UploadSource {
    USER,
    INTERNAL
  }

  public enum DownloadSource {
    USER,
    PUBLIC_LINK,
    INTERNAL
  }

  public enum DownloadScope {
    SINGLE,
    ZIP
  }

  private static final Map<DownloadSource, Set<DownloadScope>> REACHABLE_DOWNLOADS =
      Map.of(
          DownloadSource.USER, EnumSet.allOf(DownloadScope.class),
          DownloadSource.PUBLIC_LINK, EnumSet.allOf(DownloadScope.class),
          DownloadSource.INTERNAL, EnumSet.of(DownloadScope.SINGLE));

  private final Map<UploadKind, Map<UploadSource, Counter>> uploads =
      new EnumMap<>(UploadKind.class);
  private final Map<UploadKind, Map<UploadSource, Counter>> uploadedBytes =
      new EnumMap<>(UploadKind.class);
  private final Map<DownloadSource, Map<DownloadScope, Counter>> downloads =
      new EnumMap<>(DownloadSource.class);
  private final Counter invitesAccepted;

  @Inject
  public FilesCounters(MeterRegistry meterRegistry) {
    for (UploadKind kind : UploadKind.values()) {
      for (UploadSource source : UploadSource.values()) {
        uploads
            .computeIfAbsent(kind, k -> new EnumMap<>(UploadSource.class))
            .put(
                source,
                Counter.builder(UPLOADS)
                    .description("Completed uploads, by kind and source")
                    .tag("kind", label(kind))
                    .tag("source", label(source))
                    .register(meterRegistry));
        uploadedBytes
            .computeIfAbsent(kind, k -> new EnumMap<>(UploadSource.class))
            .put(
                source,
                Counter.builder(UPLOADED)
                    .description("Bytes stored by completed uploads, by kind and source")
                    .baseUnit("bytes")
                    .tag("kind", label(kind))
                    .tag("source", label(source))
                    .register(meterRegistry));
      }
    }
    REACHABLE_DOWNLOADS.forEach(
        (source, scopes) ->
            scopes.forEach(
                scope ->
                    downloads
                        .computeIfAbsent(source, s -> new EnumMap<>(DownloadScope.class))
                        .put(
                            scope,
                            Counter.builder(DOWNLOADS)
                                .description(
                                    "Downloads whose content stream was opened, by source and"
                                        + " scope")
                                .tag("source", label(source))
                                .tag("scope", label(scope))
                                .register(meterRegistry))));
    invitesAccepted =
        Counter.builder(INVITES_ACCEPTED)
            .description(
                "Collaboration link clicks that created a direct share or changed an existing"
                    + " one")
            .register(meterRegistry);
  }

  public void recordUpload(UploadKind kind, UploadSource source, long bytes) {
    uploads.get(kind).get(source).increment();
    uploadedBytes.get(kind).get(source).increment(Math.max(bytes, 0));
  }

  public void recordDownload(DownloadSource source, DownloadScope scope) {
    downloads.get(source).get(scope).increment();
  }

  public void recordInviteAccepted() {
    invitesAccepted.increment();
  }

  private static String label(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
