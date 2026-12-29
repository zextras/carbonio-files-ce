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
import io.micrometer.core.instrument.Tags;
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

  private enum NodeState {
    ACTIVE,
    TRASHED
  }

  private enum LinkState {
    ACTIVE,
    EXPIRED
  }

  private static final List<Integer> ACTIVE_WINDOW_DAYS = List.of(1, 7, 30);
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
    gauges
        .multiGauge("carbonio.usage.files.nodes")
        .description(
            "Nodes by type (root nodes excluded) and state: trashed is a trashed top node or any"
                + " of its descendants. Nodes of closed accounts are included")
        .tagKeys("type", "state")
        .rows(this::nodesByTypeAndState);
    gauges
        .gauge("carbonio.usage.files.bytes")
        .description(
            "Bytes of all stored file versions, trashed nodes and closed accounts included")
        .baseUnit("bytes")
        .value(() -> transactions.inUsageTransaction(fileVersionRepository::sumSizes));
    gauges
        .gauge("carbonio.usage.files.owners")
        .description("Distinct owners of at least one visible file (not hidden, not trashed)")
        .value(() -> transactions.inUsageTransaction(nodeRepository::countFileOwners));
    for (int days : ACTIVE_WINDOW_DAYS) {
      gauges
          .gauge("carbonio.usage.files.active.users.last" + days + "d")
          .description(
              "Active users: distinct users who wrote a file version in the last "
                  + days
                  + (days == 1 ? " day" : " days"))
          .value(() -> activeUsers(days));
    }
    gauges
        .multiGauge("carbonio.usage.files.shares")
        .description(
            "Direct shares by permission and origin (share, or invite created via a"
                + " collaboration link)")
        .tagKeys("permission", "origin")
        .rows(this::sharesByLabels);
    gauges
        .multiGauge("carbonio.usage.files.public.links")
        .description(
            "Public links of nodes that are not trashed, by expiration state and by presence of"
                + " an access code")
        .tagKeys("state", "protected")
        .rows(this::linksByLabels);
  }

  private Map<Tags, Long> nodesByTypeAndState() {
    List<NodeRepository.NodeCount> counts =
        transactions.inUsageTransaction(nodeRepository::countByTypeAndState);
    Map<Tags, Long> rows = new LinkedHashMap<>();
    for (NodeType type : NodeType.values()) {
      if (type != NodeType.ROOT) {
        for (NodeState state : NodeState.values()) {
          rows.put(Tags.of("type", label(type), "state", label(state)), 0L);
        }
      }
    }
    for (NodeRepository.NodeCount count : counts) {
      if (count.type() != NodeType.ROOT) {
        NodeState state = count.trashed() ? NodeState.TRASHED : NodeState.ACTIVE;
        rows.merge(
            Tags.of("type", label(count.type()), "state", label(state)), count.count(), Long::sum);
      }
    }
    return rows;
  }

  private long activeUsers(int days) {
    long since = System.currentTimeMillis() - Duration.ofDays(days).toMillis();
    return transactions.inUsageTransaction(() -> fileVersionRepository.countEditorsSince(since));
  }

  private Map<Tags, Long> sharesByLabels() {
    List<ShareRepository.ShareCount> counts =
        transactions.inUsageTransaction(shareRepository::countDirectByRightsAndOrigin);
    Map<Tags, Long> byLabels = new LinkedHashMap<>();
    for (SharePermission permission : PERMISSIONS.values()) {
      for (ShareOrigin origin : ShareOrigin.values()) {
        byLabels.put(Tags.of("permission", label(permission), "origin", label(origin)), 0L);
      }
    }
    for (ShareRepository.ShareCount count : counts) {
      SharePermission permission = PERMISSIONS.get(count.rights());
      if (permission != null) {
        ShareOrigin origin = count.createdViaLink() ? ShareOrigin.INVITE : ShareOrigin.SHARE;
        byLabels.merge(
            Tags.of("permission", label(permission), "origin", label(origin)),
            count.count(),
            Long::sum);
      }
    }
    return byLabels;
  }

  private Map<Tags, Long> linksByLabels() {
    long now = System.currentTimeMillis();
    List<LinkRepository.LinkCount> counts =
        transactions.inUsageTransaction(() -> linkRepository.countByStateAndProtection(now));
    Map<Tags, Long> byLabels = new LinkedHashMap<>();
    for (LinkState state : LinkState.values()) {
      for (boolean protectedByCode : List.of(false, true)) {
        byLabels.put(
            Tags.of("state", label(state), "protected", String.valueOf(protectedByCode)), 0L);
      }
    }
    for (LinkRepository.LinkCount count : counts) {
      LinkState state = count.expired() ? LinkState.EXPIRED : LinkState.ACTIVE;
      byLabels.merge(
          Tags.of("state", label(state), "protected", String.valueOf(count.protectedByCode())),
          count.count(),
          Long::sum);
    }
    return byLabels;
  }

  private static String label(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
