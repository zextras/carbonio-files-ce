// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.dal.dao.ebean.ACL;
import com.zextras.carbonio.files.dal.dao.ebean.FileVersion;
import com.zextras.carbonio.files.dal.dao.ebean.Link;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.dao.ebean.Share;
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
  @Inject FilesUsageGauges usageGauges;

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
    usageGauges.define(capturing(suppliers));
    Assertions.assertThat(suppliers).containsKey("carbonio.usage.files.nodes");
    Map<String, Long> nodesBefore = nodes(suppliers);

    seed();

    Map<String, Long> nodes = nodes(suppliers);
    Assertions.assertThat(nodes).doesNotContainKey("root").hasSize(10);
    Assertions.assertThat(nodes.get("text")).isEqualTo(nodesBefore.get("text") + 2);
    Assertions.assertThat(nodes.get("image")).isEqualTo(nodesBefore.get("image") + 1);
    Assertions.assertThat(nodes.get("folder")).isEqualTo(nodesBefore.get("folder") + 1);
  }

  @Test
  void givenFilesVersionsSharesAndLinksTheUsageSuppliersShouldReportOnlyWhatIsStoredAndVisible() {
    Map<String, Supplier<?>> suppliers = new HashMap<>();
    usageGauges.define(capturing(suppliers));
    long bytesBefore = number(suppliers, "carbonio.usage.files.bytes");
    long ownersBefore = number(suppliers, "carbonio.usage.files.owners");
    long activeBefore = number(suppliers, "carbonio.usage.files.active.users.last30d");
    Map<List<String>, Long> sharesBefore = labelled(suppliers, "carbonio.usage.files.shares");
    Map<List<String>, Long> linksBefore = labelled(suppliers, "carbonio.usage.files.public.links");

    String visibleOwner = UUID.randomUUID().toString();
    String trashedTopOwner = UUID.randomUUID().toString();
    String trashedChildOwner = UUID.randomUUID().toString();
    String hiddenOwner = UUID.randomUUID().toString();
    String folderOnlyOwner = UUID.randomUUID().toString();
    String recentEditor = UUID.randomUUID().toString();
    String oldEditor = UUID.randomUUID().toString();
    long now = System.currentTimeMillis();
    long old = now - 31L * 24 * 3_600_000;

    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              String visible = node(visibleOwner, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", false);
              String trashedTop =
                  node(trashedTopOwner, NodeType.TEXT, "TRASH_ROOT", "TRASH_ROOT", false);
              String trashedFolder =
                  node(trashedChildOwner, NodeType.FOLDER, "TRASH_ROOT", "TRASH_ROOT", false);
              String trashedChild =
                  node(
                      trashedChildOwner,
                      NodeType.TEXT,
                      trashedFolder,
                      "TRASH_ROOT," + trashedFolder,
                      false);
              node(hiddenOwner, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", true);
              node(folderOnlyOwner, NodeType.FOLDER, "LOCAL_ROOT", "LOCAL_ROOT", false);
              entityManager.persist(version(visible, recentEditor, now, 1, 100));
              entityManager.persist(version(visible, oldEditor, old, 2, 50));
              entityManager.persist(version(visible, recentEditor, now, 3, 1000));
              entityManager.persist(
                  new Share(
                      visible,
                      "t1",
                      ACL.decode(ACL.SharePermission.READ_ONLY),
                      now,
                      true,
                      false,
                      null));
              entityManager.persist(
                  new Share(
                      visible,
                      "t2",
                      ACL.decode(ACL.SharePermission.READ_AND_WRITE),
                      now,
                      true,
                      true,
                      null));
              entityManager.persist(
                  new Share(visible, "t3", ACL.decode((short) 2), now, true, false, null));
              entityManager.persist(
                  new Share(
                      visible,
                      "t4",
                      ACL.decode(ACL.SharePermission.READ_ONLY),
                      now,
                      false,
                      false,
                      null));
              entityManager.persist(link(visible, null, null));
              entityManager.persist(link(visible, now + 3_600_000, "code"));
              entityManager.persist(link(visible, now - 3_600_000, null));
              entityManager.persist(link(trashedTop, null, null));
              entityManager.persist(link(trashedTop, now - 3_600_000, "code"));
              entityManager.persist(link(trashedFolder, now + 3_600_000, "code"));
              entityManager.persist(link(trashedChild, null, null));
              entityManager.persist(link(trashedChild, now - 3_600_000, null));
            });

    Assertions.assertThat(number(suppliers, "carbonio.usage.files.bytes"))
        .isEqualTo(bytesBefore + 1150);
    Assertions.assertThat(number(suppliers, "carbonio.usage.files.owners"))
        .isEqualTo(ownersBefore + 1);
    Assertions.assertThat(number(suppliers, "carbonio.usage.files.active.users.last30d"))
        .isEqualTo(activeBefore + 1);
    Map<List<String>, Long> shares = labelled(suppliers, "carbonio.usage.files.shares");
    Assertions.assertThat(shares).hasSize(8);
    Assertions.assertThat(delta(shares, sharesBefore, "read_only", "share")).isEqualTo(1);
    Assertions.assertThat(delta(shares, sharesBefore, "read_and_write", "invite")).isEqualTo(1);
    Assertions.assertThat(
            shares.values().stream().mapToLong(Long::longValue).sum()
                - sharesBefore.values().stream().mapToLong(Long::longValue).sum())
        .isEqualTo(2);
    Map<List<String>, Long> links = labelled(suppliers, "carbonio.usage.files.public.links");
    Assertions.assertThat(links).hasSize(4);
    Assertions.assertThat(delta(links, linksBefore, "active", "false")).isEqualTo(1);
    Assertions.assertThat(delta(links, linksBefore, "active", "true")).isEqualTo(1);
    Assertions.assertThat(delta(links, linksBefore, "expired", "false")).isEqualTo(1);
    Assertions.assertThat(delta(links, linksBefore, "expired", "true")).isZero();
  }

  private static long delta(
      Map<List<String>, Long> after, Map<List<String>, Long> before, String first, String second) {
    List<String> key = List.of(first, second);
    return after.get(key) - before.get(key);
  }

  private static long number(Map<String, Supplier<?>> suppliers, String name) {
    return ((Number) suppliers.get(name).get()).longValue();
  }

  @SuppressWarnings("unchecked")
  private static Map<List<String>, Long> labelled(Map<String, Supplier<?>> suppliers, String name) {
    return (Map<List<String>, Long>) suppliers.get(name).get();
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

      @Override
      public void byLabels(
          String name,
          List<String> labels,
          Supplier<? extends Map<List<String>, ? extends Number>> supplier) {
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
    node("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", type, "LOCAL_ROOT", "LOCAL_ROOT", false);
  }

  private String node(
      String owner, NodeType type, String parent, String ancestors, boolean hidden) {
    String id = UUID.randomUUID().toString();
    long now = System.currentTimeMillis();
    entityManager.persist(
        new Node(id, owner, owner, parent, now, now, id, "d", type, ancestors, 1L)
            .setHidden(hidden));
    seededNodes.add(id);
    return id;
  }

  private static FileVersion version(
      String nodeId, String editor, long timestamp, int version, long size) {
    return new FileVersion(nodeId, editor, timestamp, version, "text/plain", size, "d", false);
  }

  private static Link link(String nodeId, Long expiresAt, String accessCode) {
    Link link =
        new Link(
            UUID.randomUUID().toString(),
            nodeId,
            UUID.randomUUID().toString().replace("-", ""),
            1L,
            expiresAt,
            null);
    if (accessCode != null) {
      link.setAccessCode(accessCode);
    }
    return link;
  }
}
