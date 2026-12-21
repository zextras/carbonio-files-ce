// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.quarkus.extensions.metrics.core.UsageGauges;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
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
  void givenKnownNodesTheUsageSupplierShouldReportTheirAmounts() {
    Map<String, Supplier<?>> suppliers = new HashMap<>();
    filesMetrics.define(capturing(suppliers));
    Assertions.assertThat(suppliers).containsOnlyKeys("carbonio.usage.files.nodes");
    Map<String, Long> nodesBefore = nodes(suppliers);

    seed();

    Map<String, Long> nodes = nodes(suppliers);
    Assertions.assertThat(nodes).doesNotContainKey("root").hasSize(10);
    Assertions.assertThat(nodes.get("text")).isEqualTo(nodesBefore.get("text") + 2);
    Assertions.assertThat(nodes.get("image")).isEqualTo(nodesBefore.get("image") + 1);
    Assertions.assertThat(nodes.get("folder")).isEqualTo(nodesBefore.get("folder") + 1);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Long> nodes(Map<String, Supplier<?>> suppliers) {
    return (Map<String, Long>) suppliers.get("carbonio.usage.files.nodes").get();
  }

  private static UsageGauges capturing(Map<String, Supplier<?>> suppliers) {
    return new UsageGauges() {
      @Override
      public void gauge(String name, Supplier<? extends Number> supplier) {
        suppliers.put(name, supplier);
      }

      @Override
      public void byLabel(
          String name, String label, Supplier<? extends Map<String, ? extends Number>> supplier) {
        suppliers.put(name, supplier);
      }
    };
  }

  private void seed() {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              node(NodeType.TEXT);
              node(NodeType.TEXT);
              node(NodeType.IMAGE);
              node(NodeType.FOLDER);
            });
  }

  private void node(NodeType type) {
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
  }
}
