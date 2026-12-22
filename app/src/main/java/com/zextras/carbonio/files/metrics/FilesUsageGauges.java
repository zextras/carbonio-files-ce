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
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@ApplicationScoped
public class FilesUsageGauges implements UsageMetrics {

  private enum ShareOrigin {
    SHARE,
    INVITE
  }

  private enum LinkState {
    ACTIVE,
    EXPIRED
  }

  private static final long ACTIVE_WINDOW_MILLIS = Duration.ofDays(30).toMillis();
  private static final Map<Short, SharePermission> PERMISSIONS = permissionsByRights();

  private final NodeRepository nodeRepository;
  private final FileVersionRepository fileVersionRepository;
  private final ShareRepository shareRepository;
  private final LinkRepository linkRepository;
  private final Transactions transactions;

  @Inject
  public FilesUsageGauges(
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
  }

  private static Map<Short, SharePermission> permissionsByRights() {
    Map<Short, SharePermission> byRights = new HashMap<>();
    for (SharePermission permission : SharePermission.values()) {
      if (permission != SharePermission.NONE) {
        byRights.put(permission.encode(), permission);
      }
    }
    return Map.copyOf(byRights);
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
    for (SharePermission permission : PERMISSIONS.values()) {
      for (ShareOrigin origin : ShareOrigin.values()) {
        byLabels.put(List.of(label(permission), label(origin)), 0L);
      }
    }
    for (ShareRepository.ShareCount count : counts) {
      SharePermission permission = PERMISSIONS.get(count.rights());
      if (permission != null) {
        ShareOrigin origin = count.createdViaLink() ? ShareOrigin.INVITE : ShareOrigin.SHARE;
        byLabels.merge(List.of(label(permission), label(origin)), count.count(), Long::sum);
      }
    }
    return byLabels;
  }

  private Map<List<String>, Long> linksByLabels() {
    long now = System.currentTimeMillis();
    List<LinkRepository.LinkCount> counts =
        transactions.inNewTransaction(() -> linkRepository.countByStateAndProtection(now));
    Map<List<String>, Long> byLabels = new LinkedHashMap<>();
    for (LinkState state : LinkState.values()) {
      for (boolean protectedByCode : List.of(false, true)) {
        byLabels.put(List.of(label(state), String.valueOf(protectedByCode)), 0L);
      }
    }
    for (LinkRepository.LinkCount count : counts) {
      LinkState state = count.expired() ? LinkState.EXPIRED : LinkState.ACTIVE;
      byLabels.merge(
          List.of(label(state), String.valueOf(count.protectedByCode())), count.count(), Long::sum);
    }
    return byLabels;
  }

  private static String label(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
