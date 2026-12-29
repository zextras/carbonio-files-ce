// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.repositories.impl.Transactions;
import com.zextras.carbonio.files.dal.repositories.interfaces.FileVersionRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.LinkRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.LinkRepository.LinkCount;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository.NodeCount;
import com.zextras.carbonio.files.dal.repositories.interfaces.ShareRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.ShareRepository.ShareCount;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class FilesUsageGaugesUnitTest {

  private final NodeRepository nodeRepository = mock(NodeRepository.class);
  private final FileVersionRepository fileVersionRepository = mock(FileVersionRepository.class);
  private final ShareRepository shareRepository = mock(ShareRepository.class);
  private final LinkRepository linkRepository = mock(LinkRepository.class);
  private final FilesUsageGauges metrics =
      new FilesUsageGauges(
          nodeRepository,
          fileVersionRepository,
          shareRepository,
          linkRepository,
          new Transactions() {
            @Override
            public <T> T inUsageTransaction(Callable<T> work) {
              try {
                return work.call();
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            }
          });

  @Test
  void givenNoSharesTheSharesGaugeShouldPublishEveryCombinationAtZero() {
    when(shareRepository.countDirectByRightsAndOrigin()).thenReturn(List.of());

    Map<Map<String, String>, Long> shares = rows("carbonio.usage.files.shares");

    Assertions.assertThat(shares).hasSize(8).containsEntry(share("read_and_share", "invite"), 0L);
    Assertions.assertThat(shares.values()).containsOnly(0L);
  }

  @Test
  void givenSharesTheSharesGaugeShouldMapRightsToPermissionAndOrigin() {
    when(shareRepository.countDirectByRightsAndOrigin())
        .thenReturn(
            List.of(
                new ShareCount((short) 1, false, 4),
                new ShareCount((short) 3, true, 3),
                new ShareCount((short) 5, false, 2),
                new ShareCount((short) 7, true, 1),
                new ShareCount((short) 7, false, 6),
                new ShareCount((short) 2, false, 5),
                new ShareCount((short) 0, false, 1),
                new ShareCount((short) -1, false, 2)));

    Map<Map<String, String>, Long> shares = rows("carbonio.usage.files.shares");

    Assertions.assertThat(shares).hasSize(8);
    Assertions.assertThat(shares.get(share("read_only", "share"))).isEqualTo(4);
    Assertions.assertThat(shares.get(share("read_and_write", "invite"))).isEqualTo(3);
    Assertions.assertThat(shares.get(share("read_and_share", "share"))).isEqualTo(2);
    Assertions.assertThat(shares.get(share("read_write_and_share", "invite"))).isEqualTo(1);
    Assertions.assertThat(shares.get(share("read_write_and_share", "share"))).isEqualTo(6);
    Assertions.assertThat(shares.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(16);
    Assertions.assertThat(shares.get(share("read_only", "invite"))).isZero();
  }

  @Test
  void givenLinksTheLinksGaugeShouldPublishAllFourCombinationsZeroFilled() {
    when(linkRepository.countByStateAndProtection(anyLong()))
        .thenReturn(List.of(new LinkCount(true, true, 2), new LinkCount(false, false, 5)));

    Map<Map<String, String>, Long> links = rows("carbonio.usage.files.public.links");

    Assertions.assertThat(links)
        .containsOnlyKeys(
            link("active", "false"),
            link("active", "true"),
            link("expired", "false"),
            link("expired", "true"));
    Assertions.assertThat(links.get(link("expired", "true"))).isEqualTo(2);
    Assertions.assertThat(links.get(link("active", "false"))).isEqualTo(5);
    Assertions.assertThat(links.get(link("active", "true"))).isZero();
    Assertions.assertThat(links.get(link("expired", "false"))).isZero();
  }

  @Test
  void givenDefinitionsTheSimpleGaugesShouldDelegateToTheRepositories() {
    when(fileVersionRepository.sumSizes()).thenReturn(1234L);
    when(nodeRepository.countFileOwners()).thenReturn(3L);
    when(fileVersionRepository.countEditorsSince(anyLong())).thenReturn(2L);
    CapturingUsageGauges gauges = new CapturingUsageGauges();
    metrics.define(gauges);

    Assertions.assertThat(gauges.value("carbonio.usage.files.bytes")).isEqualTo(1234L);
    Assertions.assertThat(gauges.value("carbonio.usage.files.owners")).isEqualTo(3L);
    for (String window : List.of("1d", "7d", "30d")) {
      Assertions.assertThat(gauges.value("carbonio.usage.files.active.users.last" + window))
          .isEqualTo(2L);
    }
    Assertions.assertThat(gauges.definitions())
        .containsOnlyKeys(
            "carbonio.usage.files.nodes",
            "carbonio.usage.files.bytes",
            "carbonio.usage.files.owners",
            "carbonio.usage.files.active.users.last1d",
            "carbonio.usage.files.active.users.last7d",
            "carbonio.usage.files.active.users.last30d",
            "carbonio.usage.files.shares",
            "carbonio.usage.files.public.links");
  }

  @Test
  void everyGaugeShouldHaveADescriptionAndOnlyBytesShouldHaveAUnit() {
    CapturingUsageGauges gauges = new CapturingUsageGauges();
    metrics.define(gauges);

    gauges
        .definitions()
        .forEach(
            (name, definition) ->
                Assertions.assertThat(definition.description()).as(name).isNotBlank());
    Assertions.assertThat(gauges.definitions().get("carbonio.usage.files.bytes").baseUnit())
        .isEqualTo("bytes");
    Assertions.assertThat(gauges.definitions().get("carbonio.usage.files.nodes").tagKeys())
        .containsExactly("type", "state");
    Assertions.assertThat(gauges.definitions().get("carbonio.usage.files.shares").tagKeys())
        .containsExactly("permission", "origin");
    Assertions.assertThat(gauges.definitions().get("carbonio.usage.files.public.links").tagKeys())
        .containsExactly("state", "protected");
  }

  @Test
  void givenNoNodesTheNodesGaugeShouldPublishEveryTypeAndStateAtZeroWithoutRoot() {
    when(nodeRepository.countByTypeAndState()).thenReturn(List.of());

    Map<Map<String, String>, Long> nodes = rows("carbonio.usage.files.nodes");

    Assertions.assertThat(nodes).hasSize((NodeType.values().length - 1) * 2);
    Assertions.assertThat(nodes.values()).containsOnly(0L);
    Assertions.assertThat(nodes).containsKeys(node("text", "active"), node("folder", "trashed"));
    Assertions.assertThat(nodes.keySet()).noneMatch(tags -> "root".equals(tags.get("type")));
  }

  @Test
  void givenNodeCountsTheNodesGaugeShouldMapThemToTypeAndState() {
    when(nodeRepository.countByTypeAndState())
        .thenReturn(
            List.of(
                new NodeCount(NodeType.TEXT, false, 7),
                new NodeCount(NodeType.TEXT, true, 2),
                new NodeCount(NodeType.FOLDER, true, 4),
                new NodeCount(NodeType.ROOT, false, 3)));

    Map<Map<String, String>, Long> nodes = rows("carbonio.usage.files.nodes");

    Assertions.assertThat(nodes.get(node("text", "active"))).isEqualTo(7);
    Assertions.assertThat(nodes.get(node("text", "trashed"))).isEqualTo(2);
    Assertions.assertThat(nodes.get(node("folder", "trashed"))).isEqualTo(4);
    Assertions.assertThat(nodes.get(node("folder", "active"))).isZero();
    Assertions.assertThat(nodes).hasSize((NodeType.values().length - 1) * 2);
  }

  private Map<Map<String, String>, Long> rows(String name) {
    CapturingUsageGauges gauges = new CapturingUsageGauges();
    metrics.define(gauges);
    return gauges.rowsByTags(name);
  }

  private static Map<String, String> share(String permission, String origin) {
    return CapturingUsageGauges.tags("permission", permission, "origin", origin);
  }

  private static Map<String, String> link(String state, String protectedByCode) {
    return CapturingUsageGauges.tags("state", state, "protected", protectedByCode);
  }

  private static Map<String, String> node(String type, String state) {
    return CapturingUsageGauges.tags("type", type, "state", state);
  }
}
