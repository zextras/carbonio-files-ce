// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.repositories.impl.Transactions;
import com.zextras.carbonio.files.dal.repositories.interfaces.FileVersionRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.LinkRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.quarkus.extensions.metrics.core.UsageGauges;
import com.zextras.carbonio.quarkus.extensions.metrics.core.UsageMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@Startup
@ApplicationScoped
public class FilesMetrics implements UsageMetrics {

  public static final String UPLOADS = "carbonio.files.uploads";
  public static final String URI_UPLOAD = "/upload";
  public static final String URI_UPLOAD_VERSION = "/upload/version";

  private final NodeRepository nodeRepository;
  private final FileVersionRepository fileVersionRepository;
  private final LinkRepository linkRepository;
  private final Transactions transactions;
  private final Counter uploads;
  private final Counter versionUploads;

  @Inject
  public FilesMetrics(
      MeterRegistry meterRegistry,
      NodeRepository nodeRepository,
      FileVersionRepository fileVersionRepository,
      LinkRepository linkRepository,
      Transactions transactions) {
    this.nodeRepository = nodeRepository;
    this.fileVersionRepository = fileVersionRepository;
    this.linkRepository = linkRepository;
    this.transactions = transactions;
    this.uploads = meterRegistry.counter(UPLOADS, "uri", URI_UPLOAD);
    this.versionUploads = meterRegistry.counter(UPLOADS, "uri", URI_UPLOAD_VERSION);
  }

  public void recordUpload(String uri) {
    if (URI_UPLOAD_VERSION.equals(uri)) {
      versionUploads.increment();
    } else {
      uploads.increment();
    }
  }

  @Override
  public void define(UsageGauges gauges) {
    gauges.byLabel("carbonio.usage.files.nodes", "type", Duration.ofHours(6), this::nodesByType);
    gauges.gauge(
        "carbonio.usage.files.bytes",
        Duration.ofHours(6),
        () -> transactions.inNewTransaction(fileVersionRepository::sumSizes));
    gauges.byLabel(
        "carbonio.usage.files.public.links",
        "state",
        Duration.ofHours(1),
        () ->
            transactions.inNewTransaction(
                () -> linkRepository.countByState(System.currentTimeMillis())));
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
}
