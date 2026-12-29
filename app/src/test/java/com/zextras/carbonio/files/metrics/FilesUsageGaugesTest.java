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
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
  void givenNodesTheNodesGaugeShouldSeparateActiveFromTrashedPerType() {
    CapturingUsageGauges gauges = new CapturingUsageGauges();
    usageGauges.define(gauges);
    Map<Map<String, String>, Long> before = gauges.rowsByTags("carbonio.usage.files.nodes");
    String owner = UUID.randomUUID().toString();

    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              node(owner, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", false);
              node(owner, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", false);
              node(owner, NodeType.TEXT, "TRASH_ROOT", "TRASH_ROOT", false);
              node(owner, NodeType.IMAGE, "LOCAL_ROOT", "LOCAL_ROOT", true);
              String trashedFolder =
                  node(owner, NodeType.FOLDER, "TRASH_ROOT", "TRASH_ROOT", false);
              String deepFolder =
                  node(owner, NodeType.FOLDER, trashedFolder, "TRASH_ROOT," + trashedFolder, false);
              node(
                  owner,
                  NodeType.TEXT,
                  deepFolder,
                  "TRASH_ROOT," + trashedFolder + "," + deepFolder,
                  false);
              node(owner, NodeType.FOLDER, "LOCAL_ROOT", "LOCAL_ROOT", false);
            });

    Map<Map<String, String>, Long> after = gauges.rowsByTags("carbonio.usage.files.nodes");
    Assertions.assertThat(after).hasSize((NodeType.values().length - 1) * 2);
    Assertions.assertThat(after.keySet()).noneMatch(tags -> "root".equals(tags.get("type")));
    Assertions.assertThat(nodeDelta(after, before, "text", "active")).isEqualTo(2);
    Assertions.assertThat(nodeDelta(after, before, "text", "trashed")).isEqualTo(2);
    Assertions.assertThat(nodeDelta(after, before, "image", "active")).isEqualTo(1);
    Assertions.assertThat(nodeDelta(after, before, "image", "trashed")).isZero();
    Assertions.assertThat(nodeDelta(after, before, "folder", "active")).isEqualTo(1);
    Assertions.assertThat(nodeDelta(after, before, "folder", "trashed")).isEqualTo(2);
  }

  private static long nodeDelta(
      Map<Map<String, String>, Long> after,
      Map<Map<String, String>, Long> before,
      String type,
      String state) {
    Map<String, String> key = CapturingUsageGauges.tags("type", type, "state", state);
    return after.get(key) - before.get(key);
  }

  @Test
  void givenFilesVersionsSharesAndLinksTheUsageSuppliersShouldReportOnlyWhatIsStoredAndVisible() {
    CapturingUsageGauges suppliers = new CapturingUsageGauges();
    usageGauges.define(suppliers);
    long bytesBefore = suppliers.value("carbonio.usage.files.bytes").longValue();
    long ownersBefore = suppliers.value("carbonio.usage.files.owners").longValue();
    long activeBefore = suppliers.value("carbonio.usage.files.active.users.last30d").longValue();
    long active1dBefore = suppliers.value("carbonio.usage.files.active.users.last1d").longValue();
    long active7dBefore = suppliers.value("carbonio.usage.files.active.users.last7d").longValue();
    Map<Map<String, String>, Long> sharesBefore =
        suppliers.rowsByTags("carbonio.usage.files.shares");
    Map<Map<String, String>, Long> linksBefore =
        suppliers.rowsByTags("carbonio.usage.files.public.links");

    String visibleOwner = UUID.randomUUID().toString();
    String trashedTopOwner = UUID.randomUUID().toString();
    String trashedChildOwner = UUID.randomUUID().toString();
    String hiddenOwner = UUID.randomUUID().toString();
    String folderOnlyOwner = UUID.randomUUID().toString();
    String multiFileOwner = UUID.randomUUID().toString();
    String parentTrashedOwner = UUID.randomUUID().toString();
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
              node(multiFileOwner, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", false);
              node(multiFileOwner, NodeType.IMAGE, "LOCAL_ROOT", "LOCAL_ROOT", false);
              node(multiFileOwner, NodeType.TEXT, "TRASH_ROOT", "TRASH_ROOT", false);
              node(null, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", false);
              String parentTrashed =
                  node(parentTrashedOwner, NodeType.TEXT, "TRASH_ROOT", "LOCAL_ROOT", false);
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
              entityManager.persist(link(parentTrashed, null, null));
              entityManager.persist(link(parentTrashed, now - 3_600_000, "code"));
            });

    Assertions.assertThat(suppliers.value("carbonio.usage.files.bytes").longValue())
        .isEqualTo(bytesBefore + 1150);
    Assertions.assertThat(suppliers.value("carbonio.usage.files.owners").longValue())
        .isEqualTo(ownersBefore + 2);
    Assertions.assertThat(suppliers.value("carbonio.usage.files.active.users.last30d").longValue())
        .isEqualTo(activeBefore + 1);
    Assertions.assertThat(suppliers.value("carbonio.usage.files.active.users.last7d").longValue())
        .isEqualTo(active7dBefore + 1);
    Assertions.assertThat(suppliers.value("carbonio.usage.files.active.users.last1d").longValue())
        .isEqualTo(active1dBefore + 1);
    Map<Map<String, String>, Long> shares = suppliers.rowsByTags("carbonio.usage.files.shares");
    Assertions.assertThat(shares).hasSize(8);
    Assertions.assertThat(delta(shares, sharesBefore, "permission", "origin", "read_only", "share"))
        .isEqualTo(1);
    Assertions.assertThat(
            delta(shares, sharesBefore, "permission", "origin", "read_and_write", "invite"))
        .isEqualTo(1);
    Assertions.assertThat(
            shares.values().stream().mapToLong(Long::longValue).sum()
                - sharesBefore.values().stream().mapToLong(Long::longValue).sum())
        .isEqualTo(2);
    Map<Map<String, String>, Long> links =
        suppliers.rowsByTags("carbonio.usage.files.public.links");
    Assertions.assertThat(links).hasSize(4);
    Assertions.assertThat(delta(links, linksBefore, "state", "protected", "active", "false"))
        .isEqualTo(1);
    Assertions.assertThat(delta(links, linksBefore, "state", "protected", "active", "true"))
        .isEqualTo(1);
    Assertions.assertThat(delta(links, linksBefore, "state", "protected", "expired", "false"))
        .isEqualTo(1);
    Assertions.assertThat(delta(links, linksBefore, "state", "protected", "expired", "true"))
        .isZero();
  }

  @Test
  void givenMixedNodesTheRewrittenQueriesShouldMatchTheOriginalSemantics() {
    String owner = UUID.randomUUID().toString();
    String otherOwner = UUID.randomUUID().toString();
    long now = System.currentTimeMillis();
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              String active = node(owner, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", false);
              String activeFolder = node(owner, NodeType.FOLDER, "LOCAL_ROOT", "LOCAL_ROOT", false);
              String nested =
                  node(
                      otherOwner, NodeType.TEXT, activeFolder, "LOCAL_ROOT," + activeFolder, false);
              String trashedTop = node(owner, NodeType.TEXT, "TRASH_ROOT", "TRASH_ROOT", false);
              String trashedFolder =
                  node(owner, NodeType.FOLDER, "TRASH_ROOT", "TRASH_ROOT", false);
              String trashedDeep =
                  node(
                      otherOwner,
                      NodeType.TEXT,
                      trashedFolder,
                      "TRASH_ROOT," + trashedFolder,
                      false);
              node(null, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", false);
              node(otherOwner, NodeType.TEXT, "LOCAL_ROOT", "LOCAL_ROOT", true);
              String parentTrashed = node(owner, NodeType.TEXT, "TRASH_ROOT", "LOCAL_ROOT", false);
              entityManager.persist(version(active, owner, now, 1, 10));
              entityManager.persist(version(nested, otherOwner, now - 29L * 24 * 3_600_000, 1, 10));
              entityManager.persist(version(trashedDeep, otherOwner, now, 1, 10));
              entityManager.persist(version(trashedTop, UUID.randomUUID().toString(), now, 1, 10));
              entityManager.persist(
                  version(active, UUID.randomUUID().toString(), now - 31L * 24 * 3_600_000, 2, 10));
              for (String id :
                  List.of(active, nested, trashedTop, trashedFolder, trashedDeep, parentTrashed)) {
                entityManager.persist(link(id, null, null));
                entityManager.persist(link(id, now - 1_000, "code"));
              }
            });

    long oldOwners =
        entityManager
            .createQuery(
                "select count(distinct n.mOwnerId) from Node n where n.mNodeCategory = 2"
                    + " and n.mHidden = false and n.mParentId is distinct from 'TRASH_ROOT'"
                    + " and (n.mAncestorIds is null or (n.mAncestorIds <> 'TRASH_ROOT'"
                    + " and n.mAncestorIds not like 'TRASH!_ROOT,%' escape '!'))",
                Long.class)
            .getSingleResult();
    long since = now - 30L * 24 * 3_600_000;
    long oldWriters =
        entityManager
            .createQuery(
                "select count(distinct f.mLastEditorId) from FileVersion f"
                    + " where f.mUpdatedAt > :since",
                Long.class)
            .setParameter("since", since)
            .getSingleResult();
    Object[] oldLinks =
        entityManager
            .createQuery(
                "select sum(case when (l.expiresAt is null or l.expiresAt > :now)"
                    + " and l.accessCode is null then 1 else 0 end),"
                    + " sum(case when (l.expiresAt is null or l.expiresAt > :now)"
                    + " and l.accessCode is not null then 1 else 0 end),"
                    + " sum(case when l.expiresAt <= :now and l.accessCode is null"
                    + " then 1 else 0 end),"
                    + " sum(case when l.expiresAt <= :now and l.accessCode is not null"
                    + " then 1 else 0 end)"
                    + " from Link l, Node n where n.mId = l.nodeId"
                    + " and n.mParentId is distinct from 'TRASH_ROOT' and (n.mAncestorIds is null"
                    + " or (n.mAncestorIds <> 'TRASH_ROOT'"
                    + " and n.mAncestorIds not like 'TRASH!_ROOT,%' escape '!'))",
                Object[].class)
            .setParameter("now", now)
            .getSingleResult();

    CapturingUsageGauges suppliers = new CapturingUsageGauges();
    usageGauges.define(suppliers);
    Assertions.assertThat(suppliers.value("carbonio.usage.files.owners").longValue())
        .isEqualTo(oldOwners);
    Assertions.assertThat(suppliers.value("carbonio.usage.files.active.users.last30d").longValue())
        .isEqualTo(oldWriters);
    Map<Map<String, String>, Long> links =
        suppliers.rowsByTags("carbonio.usage.files.public.links");
    Assertions.assertThat(
            links.get(CapturingUsageGauges.tags("state", "active", "protected", "false")))
        .isEqualTo(((Number) oldLinks[0]).longValue());
    Assertions.assertThat(
            links.get(CapturingUsageGauges.tags("state", "active", "protected", "true")))
        .isEqualTo(((Number) oldLinks[1]).longValue());
    Assertions.assertThat(
            links.get(CapturingUsageGauges.tags("state", "expired", "protected", "false")))
        .isEqualTo(((Number) oldLinks[2]).longValue());
    Assertions.assertThat(
            links.get(CapturingUsageGauges.tags("state", "expired", "protected", "true")))
        .isEqualTo(((Number) oldLinks[3]).longValue());
  }

  private static long delta(
      Map<Map<String, String>, Long> after,
      Map<Map<String, String>, Long> before,
      String firstKey,
      String secondKey,
      String first,
      String second) {
    Map<String, String> key = CapturingUsageGauges.tags(firstKey, first, secondKey, second);
    return after.get(key) - before.get(key);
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
