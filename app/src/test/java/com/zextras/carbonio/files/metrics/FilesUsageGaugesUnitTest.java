// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.files.dal.repositories.impl.Transactions;
import com.zextras.carbonio.files.dal.repositories.interfaces.FileVersionRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.LinkRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.LinkRepository.LinkCount;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.ShareRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.ShareRepository.ShareCount;
import com.zextras.carbonio.quarkus.extensions.metrics.core.UsageGauges;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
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
            public <T> T inNewTransaction(Callable<T> work) {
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

    Map<List<String>, Long> shares = shares();

    Assertions.assertThat(shares).hasSize(8).containsEntry(List.of("read_and_share", "invite"), 0L);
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

    Map<List<String>, Long> shares = shares();

    Assertions.assertThat(shares).hasSize(8);
    Assertions.assertThat(shares.get(List.of("read_only", "share"))).isEqualTo(4);
    Assertions.assertThat(shares.get(List.of("read_and_write", "invite"))).isEqualTo(3);
    Assertions.assertThat(shares.get(List.of("read_and_share", "share"))).isEqualTo(2);
    Assertions.assertThat(shares.get(List.of("read_write_and_share", "invite"))).isEqualTo(1);
    Assertions.assertThat(shares.get(List.of("read_write_and_share", "share"))).isEqualTo(6);
    Assertions.assertThat(shares.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(16);
    Assertions.assertThat(shares.get(List.of("read_only", "invite"))).isZero();
  }

  @Test
  void givenLinksTheLinksGaugeShouldPublishAllFourCombinationsZeroFilled() {
    when(linkRepository.countByStateAndProtection(anyLong()))
        .thenReturn(List.of(new LinkCount(true, true, 2), new LinkCount(false, false, 5)));

    Map<List<String>, Long> links = links();

    Assertions.assertThat(links)
        .containsOnlyKeys(
            List.of("active", "false"),
            List.of("active", "true"),
            List.of("expired", "false"),
            List.of("expired", "true"));
    Assertions.assertThat(links.get(List.of("expired", "true"))).isEqualTo(2);
    Assertions.assertThat(links.get(List.of("active", "false"))).isEqualTo(5);
    Assertions.assertThat(links.get(List.of("active", "true"))).isZero();
    Assertions.assertThat(links.get(List.of("expired", "false"))).isZero();
  }

  @Test
  void givenDefinitionsTheSimpleGaugesShouldDelegateToTheRepositories() {
    when(fileVersionRepository.sumSizes()).thenReturn(1234L);
    when(nodeRepository.countFileOwners()).thenReturn(3L);
    when(fileVersionRepository.countEditorsSince(anyLong())).thenReturn(2L);
    Map<String, Supplier<?>> suppliers = definitions();

    Assertions.assertThat(suppliers.get("carbonio.usage.files.bytes").get()).isEqualTo(1234L);
    Assertions.assertThat(suppliers.get("carbonio.usage.files.owners").get()).isEqualTo(3L);
    Assertions.assertThat(suppliers.get("carbonio.usage.files.active.users.last30d").get())
        .isEqualTo(2L);
    Assertions.assertThat(suppliers)
        .containsOnlyKeys(
            "carbonio.usage.files.nodes",
            "carbonio.usage.files.bytes",
            "carbonio.usage.files.owners",
            "carbonio.usage.files.active.users.last30d",
            "carbonio.usage.files.shares",
            "carbonio.usage.files.public.links");
  }

  @SuppressWarnings("unchecked")
  private Map<List<String>, Long> shares() {
    return (Map<List<String>, Long>) definitions().get("carbonio.usage.files.shares").get();
  }

  @SuppressWarnings("unchecked")
  private Map<List<String>, Long> links() {
    return (Map<List<String>, Long>) definitions().get("carbonio.usage.files.public.links").get();
  }

  private Map<String, Supplier<?>> definitions() {
    Map<String, Supplier<?>> suppliers = new HashMap<>();
    metrics.define(
        new UsageGauges() {
          @Override
          public void gauge(String name, Supplier<? extends Number> supplier) {
            suppliers.put(name, supplier);
          }

          @Override
          public void byLabel(
              String name,
              String label,
              Supplier<? extends Map<String, ? extends Number>> supplier) {
            suppliers.put(name, supplier);
          }

          @Override
          public void byLabels(
              String name,
              List<String> labels,
              Supplier<? extends Map<List<String>, ? extends Number>> supplier) {
            suppliers.put(name, supplier);
          }
        });
    return suppliers;
  }
}
