// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.dal.dao.ebean.FileVersion;
import com.zextras.carbonio.files.dal.dao.ebean.Link;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.quarkus.extensions.metrics.core.UsageGauges;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
@QuarkusTestResource(FilesStackTestResource.class)
class FilesUsageGaugesTest {

  @Inject EntityManager entityManager;
  @Inject FilesMetrics filesMetrics;

  private final List<String> seededNodes = new ArrayList<>();

  @AfterEach
  void cleanUp() {
    QuarkusTransaction.requiringNew()
        .run(
            () ->
                entityManager
                    .createQuery("delete from Node n where n.mId in :ids")
                    .setParameter("ids", seededNodes)
                    .executeUpdate());
  }

  @Test
  void givenKnownNodesVersionsAndLinksTheUsageSuppliersShouldReportTheirAmounts() {
    Map<String, Supplier<?>> suppliers = new HashMap<>();
    filesMetrics.define(capturing(suppliers));
    Assertions.assertThat(suppliers)
        .containsOnlyKeys(
            "carbonio.usage.files.nodes",
            "carbonio.usage.files.bytes",
            "carbonio.usage.files.public.links");
    Map<String, Long> nodesBefore = nodes(suppliers);
    long bytesBefore = ((Number) suppliers.get("carbonio.usage.files.bytes").get()).longValue();
    Map<String, Long> linksBefore = links(suppliers);

    seed();

    Map<String, Long> nodes = nodes(suppliers);
    Assertions.assertThat(nodes).doesNotContainKey("root").hasSize(10);
    Assertions.assertThat(nodes.get("text")).isEqualTo(nodesBefore.get("text") + 2);
    Assertions.assertThat(nodes.get("image")).isEqualTo(nodesBefore.get("image") + 1);
    Assertions.assertThat(nodes.get("folder")).isEqualTo(nodesBefore.get("folder") + 1);
    Assertions.assertThat(((Number) suppliers.get("carbonio.usage.files.bytes").get()).longValue())
        .isEqualTo(bytesBefore + 100 + 50 + 1000);
    Map<String, Long> links = links(suppliers);
    Assertions.assertThat(links.get("active")).isEqualTo(linksBefore.get("active") + 2);
    Assertions.assertThat(links.get("expired")).isEqualTo(linksBefore.get("expired") + 1);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Long> nodes(Map<String, Supplier<?>> suppliers) {
    return (Map<String, Long>) suppliers.get("carbonio.usage.files.nodes").get();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Long> links(Map<String, Supplier<?>> suppliers) {
    return (Map<String, Long>) suppliers.get("carbonio.usage.files.public.links").get();
  }

  private static UsageGauges capturing(Map<String, Supplier<?>> suppliers) {
    return new UsageGauges() {
      @Override
      public void gauge(String name, Supplier<? extends Number> supplier) {
        suppliers.put(name, supplier);
      }

      @Override
      public void gauge(String name, Duration refresh, Supplier<? extends Number> supplier) {
        suppliers.put(name, supplier);
      }

      @Override
      public void byLabel(
          String name, String label, Supplier<? extends Map<String, ? extends Number>> supplier) {
        suppliers.put(name, supplier);
      }

      @Override
      public void byLabel(
          String name,
          String label,
          Duration refresh,
          Supplier<? extends Map<String, ? extends Number>> supplier) {
        suppliers.put(name, supplier);
      }
    };
  }

  private void seed() {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              String text1 = node(NodeType.TEXT);
              String text2 = node(NodeType.TEXT);
              String image = node(NodeType.IMAGE);
              node(NodeType.FOLDER);
              entityManager.persist(version(text1, 1, 100));
              entityManager.persist(version(text1, 2, 50));
              entityManager.persist(version(image, 1, 1000));
              long now = System.currentTimeMillis();
              entityManager.persist(link(text2, null));
              entityManager.persist(link(text2, now + 3_600_000));
              entityManager.persist(link(image, now - 3_600_000));
            });
  }

  private String node(NodeType type) {
    String id = UUID.randomUUID().toString();
    long now = System.currentTimeMillis();
    entityManager.persist(
        new Node(
            id,
            "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
            "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
            "LOCAL_ROOT",
            now,
            now,
            id,
            "d",
            type,
            "LOCAL_ROOT",
            1L));
    seededNodes.add(id);
    return id;
  }

  private static FileVersion version(String nodeId, int version, long size) {
    return new FileVersion(
        nodeId,
        "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
        1L,
        version,
        "text/plain",
        size,
        "d",
        false);
  }

  private static Link link(String nodeId, Long expiresAt) {
    return new Link(
        UUID.randomUUID().toString(),
        nodeId,
        UUID.randomUUID().toString().replace("-", ""),
        1L,
        expiresAt,
        null);
  }
}
