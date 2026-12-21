// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import com.zextras.carbonio.files.dal.dao.ebean.ACL.SharePermission;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.repositories.impl.Transactions;
import com.zextras.carbonio.files.dal.repositories.interfaces.FileVersionRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.LinkRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.ShareRepository;
import com.zextras.carbonio.quarkus.extensions.metrics.core.UsageGauges;
import com.zextras.carbonio.quarkus.extensions.metrics.core.UsageMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Startup
@ApplicationScoped
public class FilesMetrics implements UsageMetrics {

  public static final String UPLOADS = "carbonio.files.uploads";
  public static final String UPLOADED = "carbonio.files.uploaded";
  public static final String DOWNLOADS = "carbonio.files.downloads";
  public static final String SHARES_GRANTED = "carbonio.files.shares.granted";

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

  public enum ShareOrigin {
    SHARE,
    INVITE
  }

  private static final long ACTIVE_WINDOW_MILLIS = Duration.ofDays(30).toMillis();
  private static final String OTHER = "other";

  private final NodeRepository nodeRepository;
  private final FileVersionRepository fileVersionRepository;
  private final ShareRepository shareRepository;
  private final LinkRepository linkRepository;
  private final Transactions transactions;
  private final Map<UploadKind, Map<UploadSource, Counter>> uploads =
      new EnumMap<>(UploadKind.class);
  private final Map<UploadKind, Map<UploadSource, Counter>> uploadedBytes =
      new EnumMap<>(UploadKind.class);
  private final Map<DownloadSource, Map<DownloadScope, Counter>> downloads =
      new EnumMap<>(DownloadSource.class);
  private final Map<ShareOrigin, Counter> sharesGranted = new EnumMap<>(ShareOrigin.class);

  @Inject
  public FilesMetrics(
      MeterRegistry meterRegistry,
      NodeRepository nodeRepository,
      FileVersionRepository fileVersionRepository,
      ShareRepository shareRepository,
      LinkRepository linkRepository,
      Transactions transactions) {
    this.nodeRepository = nodeRepository;
    this.fileVersionRepository = fileVersionRepository;
    this.shareRepository = shareRepository;
    this.linkRepository = linkRepository;
    this.transactions = transactions;
    for (UploadKind kind : UploadKind.values()) {
      for (UploadSource source : UploadSource.values()) {
        uploads
            .computeIfAbsent(kind, k -> new EnumMap<>(UploadSource.class))
            .put(
                source,
                meterRegistry.counter(UPLOADS, "kind", label(kind), "source", label(source)));
        uploadedBytes
            .computeIfAbsent(kind, k -> new EnumMap<>(UploadSource.class))
            .put(
                source,
                Counter.builder(UPLOADED)
                    .baseUnit("bytes")
                    .tag("kind", label(kind))
                    .tag("source", label(source))
                    .register(meterRegistry));
      }
    }
    for (DownloadSource source : DownloadSource.values()) {
      for (DownloadScope scope : DownloadScope.values()) {
        downloads
            .computeIfAbsent(source, s -> new EnumMap<>(DownloadScope.class))
            .put(
                scope,
                meterRegistry.counter(
                    DOWNLOADS, "source", label(source), "scope", label(scope)));
      }
    }
    for (ShareOrigin origin : ShareOrigin.values()) {
      sharesGranted.put(origin, meterRegistry.counter(SHARES_GRANTED, "origin", label(origin)));
    }
  }

  public void recordUpload(UploadKind kind, UploadSource source, long bytes) {
    uploads.get(kind).get(source).increment();
    uploadedBytes.get(kind).get(source).increment(Math.max(bytes, 0));
  }

  public void recordDownload(DownloadSource source, DownloadScope scope) {
    downloads.get(source).get(scope).increment();
  }

  public void recordShareGranted(ShareOrigin origin) {
    sharesGranted.get(origin).increment();
  }

  @Override
  public void define(UsageGauges gauges) {
    gauges.byLabel("carbonio.usage.files.nodes", "type", this::nodesByType);
    gauges.gauge(
        "carbonio.usage.files.bytes",
        () -> transactions.inNewTransaction(fileVersionRepository::sumSizes));
    gauges.gauge(
        "carbonio.usage.files.owners",
        () -> transactions.inNewTransaction(nodeRepository::countFileOwners));
    gauges.gauge("carbonio.usage.files.active.users.last30d", this::activeUsers);
    gauges.byLabels(
        "carbonio.usage.files.shares", List.of("permission", "origin"), this::sharesByLabels);
    gauges.byLabels(
        "carbonio.usage.files.public.links", List.of("state", "protected"), this::linksByLabels);
  }

  private Map<String, Long> nodesByType() {
    Map<NodeType, Long> counts = transactions.inNewTransaction(nodeRepository::countByType);
    Map<String, Long> byType = new LinkedHashMap<>();
    for (NodeType type : NodeType.values()) {
      if (type != NodeType.ROOT) {
        byType.put(type.name().toLowerCase(Locale.ROOT), counts.getOrDefault(type, 0L));
      }
    }
    return byType;
  }

  private long activeUsers() {
    long since = System.currentTimeMillis() - ACTIVE_WINDOW_MILLIS;
    return transactions.inNewTransaction(() -> fileVersionRepository.countEditorsSince(since));
  }

  private Map<List<String>, Long> sharesByLabels() {
    List<ShareRepository.ShareCount> counts =
        transactions.inNewTransaction(shareRepository::countDirectByRightsAndOrigin);
    Map<List<String>, Long> byLabels = new LinkedHashMap<>();
    for (String permission :
        List.of("read_only", "read_and_write", "read_and_share", "read_write_and_share", OTHER)) {
      for (String origin : List.of("share", "invite")) {
        byLabels.put(List.of(permission, origin), 0L);
      }
    }
    for (ShareRepository.ShareCount count : counts) {
      byLabels.merge(
          List.of(permissionLabel(count.rights()), count.createdViaLink() ? "invite" : "share"),
          count.count(),
          Long::sum);
    }
    return byLabels;
  }

  private static String permissionLabel(short rights) {
    if (rights == SharePermission.READ_ONLY.mValue) {
      return "read_only";
    }
    if (rights == SharePermission.READ_AND_WRITE.mValue) {
      return "read_and_write";
    }
    if (rights == SharePermission.READ_AND_SHARE.mValue) {
      return "read_and_share";
    }
    if (rights == SharePermission.READ_WRITE_AND_SHARE.mValue) {
      return "read_write_and_share";
    }
    return OTHER;
  }

  private Map<List<String>, Long> linksByLabels() {
    long now = System.currentTimeMillis();
    List<LinkRepository.LinkCount> counts =
        transactions.inNewTransaction(() -> linkRepository.countByStateAndProtection(now));
    Map<List<String>, Long> byLabels = new LinkedHashMap<>();
    for (String state : List.of("active", "expired")) {
      for (String protectedLabel : List.of("false", "true")) {
        byLabels.put(List.of(state, protectedLabel), 0L);
      }
    }
    for (LinkRepository.LinkCount count : counts) {
      byLabels.merge(
          List.of(
              count.expired() ? "expired" : "active", String.valueOf(count.protectedByCode())),
          count.count(),
          Long::sum);
    }
    return byLabels;
  }

  private static String label(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
