// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.dal.repositories.impl;

import com.zextras.carbonio.files.dal.dao.ebean.FileVersion;
import com.zextras.carbonio.files.dal.dao.ebean.FileVersionPK;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.repositories.impl.ebean.utilities.FileVersionSort;
import com.zextras.carbonio.files.dal.repositories.impl.ebean.utilities.SortOrder;
import com.zextras.carbonio.files.dal.repositories.interfaces.FileVersionRepository;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Panache implementation of {@link FileVersionRepository}. Replaces the old Ebean-based {@code
 * FileVersionRepositoryEbean}.
 */
@ApplicationScoped
public class FileVersionRepositoryImpl
    implements FileVersionRepository, PanacheRepositoryBase<FileVersion, FileVersionPK> {

  @Override
  public Optional<FileVersion> getFileVersion(String nodeId, int version) {
    return findByIdOptional(new FileVersionPK(nodeId, version));
  }

  @Override
  @Transactional
  public Optional<FileVersion> createNewFileVersion(
      String nodeId,
      String lastEditorId,
      int version,
      String mimeType,
      long size,
      String digest,
      boolean autosave) {
    return persistIfNodeExists(
        new FileVersion(
            nodeId,
            lastEditorId,
            System.currentTimeMillis(),
            version,
            mimeType,
            size,
            digest,
            autosave));
  }

  @Override
  @Transactional
  public Optional<FileVersion> createFileVersionAt(
      String nodeId,
      String lastEditorId,
      int version,
      String mimeType,
      long size,
      String digest,
      long timestamp) {
    return persistIfNodeExists(
        new FileVersion(nodeId, lastEditorId, timestamp, version, mimeType, size, digest, false));
  }

  private Optional<FileVersion> persistIfNodeExists(FileVersion fileVersion) {
    if (getEntityManager().find(Node.class, fileVersion.getNodeId()) == null) {
      return Optional.empty();
    }
    persist(fileVersion);
    return Optional.of(fileVersion);
  }

  @Override
  @Transactional
  public List<FileVersion> getFileVersions(String nodeId, List<FileVersionSort> sorts) {
    String orderBy =
        sorts.isEmpty()
            ? ""
            : " order by mVersion "
                + (sorts.get(sorts.size() - 1).getOrder() == SortOrder.DESCENDING ? "desc" : "asc");
    return list("mComposedId.mNodeId = ?1" + orderBy, nodeId);
  }

  @Override
  public List<FileVersion> getFileVersions(String nodeId, Collection<Integer> versions) {
    return list("mComposedId.mNodeId = ?1 and mVersion in ?2", nodeId, versions);
  }

  @Override
  public Optional<FileVersion> getLastFileVersion(String nodeId) {
    return find("mComposedId.mNodeId = ?1 order by mVersion desc", nodeId).firstResultOptional();
  }

  @Override
  public Map<String, FileVersion> getLastFileVersions(Collection<String> nodeIds) {
    if (nodeIds.isEmpty()) {
      return Map.of();
    }
    return getEntityManager()
        .createQuery(
            "select fv from FileVersion fv where fv.mComposedId.mNodeId in :ids and fv.mVersion ="
                + " (select max(f.mVersion) from FileVersion f"
                + " where f.mComposedId.mNodeId = fv.mComposedId.mNodeId)",
            FileVersion.class)
        .setParameter("ids", nodeIds)
        .getResultStream()
        .collect(Collectors.toMap(FileVersion::getNodeId, fv -> fv));
  }

  @Override
  @Transactional
  public FileVersion updateFileVersion(FileVersion fileVersion) {
    return getEntityManager().merge(fileVersion);
  }

  @Override
  @Transactional
  public boolean deleteFileVersion(FileVersion fileVersion) {
    Optional<FileVersion> managed =
        findByIdOptional(new FileVersionPK(fileVersion.getNodeId(), fileVersion.getVersion()));
    managed.ifPresent(this::delete);
    return managed.isPresent();
  }

  @Override
  public Optional<Long> latestDateBelow(String nodeId, int version) {
    return Optional.ofNullable(
        getEntityManager()
            .createQuery(
                "select max(fv.mUpdatedAt) from FileVersion fv where fv.mComposedId.mNodeId = :id"
                    + " and fv.mVersion < :version",
                Long.class)
            .setParameter("id", nodeId)
            .setParameter("version", version)
            .getSingleResult());
  }

  @Override
  @Transactional
  public boolean removeFileVersion(String nodeId, int version) {
    return delete("mComposedId.mNodeId = ?1 and mVersion = ?2", nodeId, version) == 1;
  }

  @Override
  @Transactional
  public boolean removeVersionNotKeptForever(String nodeId, int version) {
    return delete(
            "mComposedId.mNodeId = ?1 and mVersion = ?2 and isKeptForever = false", nodeId, version)
        == 1;
  }

  @Override
  @Transactional
  public boolean existsAbove(String nodeId, int version) {
    return count("mComposedId.mNodeId = ?1 and mVersion > ?2", nodeId, version) > 0;
  }

  // Native: DELETE ... RETURNING reports exactly the versions this statement removed; reading them
  // before a JPQL delete would reopen the race with concurrent deleters.
  private static final String DELETE_NOT_KEPT_NOT_CURRENT_SQL =
      """
      DELETE FROM revision
      WHERE node_id = CAST(:nodeId AS CHARACTER(36))
        %s
        AND keep_forever = false
        AND version <> (SELECT current_version FROM node WHERE node_id = CAST(:nodeId AS CHARACTER(36)))
      RETURNING version
      """;

  @Override
  @Transactional
  @SuppressWarnings("unchecked")
  public List<Integer> deleteNotKeptForeverNorCurrent(String nodeId, Collection<Integer> versions) {
    getEntityManager().flush();
    String sql =
        DELETE_NOT_KEPT_NOT_CURRENT_SQL.formatted(
            versions == null ? "" : "AND version = ANY(CAST(:requested AS integer[]))");
    var query = getEntityManager().createNativeQuery(sql, Integer.class);
    query.setParameter("nodeId", nodeId.trim());
    if (versions != null) {
      query.setParameter("requested", versions.toArray(Integer[]::new));
    }
    List<Integer> deleted = new ArrayList<>(query.getResultList());
    getEntityManager().clear();
    deleted.sort(Comparator.reverseOrder());
    return deleted;
  }

  @Override
  @Transactional
  public Map<String, List<FileVersion>> getFileVersionsRelatedToNodesHavingVersionsGreaterThan(
      int maxNumberOfVersions) {
    // No ORM association from FileVersion to Node is used here on purpose (see the P5a comment on
    // the removed FileVersion.node field): a correlated subquery on the shared node id column
    // gives the identical result set without the Hibernate flush-time pitfall that association
    // carried.
    List<FileVersion> fileVersions =
        getEntityManager()
            .createQuery(
                "select fv from FileVersion fv where fv.mComposedId.mNodeId in"
                    + " (select n.mId from Node n where n.mCurrentVersion > :max)"
                    + " order by fv.mVersion asc",
                FileVersion.class)
            .setParameter("max", maxNumberOfVersions)
            .getResultList();

    return fileVersions.stream()
        .collect(
            Collectors.groupingBy(FileVersion::getNodeId, LinkedHashMap::new, Collectors.toList()));
  }

  @Override
  public long sumSizes() {
    return getEntityManager()
        .createQuery("select coalesce(sum(f.mSize), 0) from FileVersion f", Long.class)
        .setHint("jakarta.persistence.query.timeout", UsageGaugeQueries.TIMEOUT_MILLIS)
        .getSingleResult();
  }

  static final String COUNT_EDITORS_SINCE_JPQL =
      "select count(*) from (select distinct f.mLastEditorId as e from FileVersion f"
          + " where f.mUpdatedAt > :since) x";

  @Override
  public long countEditorsSince(long sinceMillis) {
    return getEntityManager()
        .createQuery(
            COUNT_EDITORS_SINCE_JPQL,
            Long.class)
        .setParameter("since", sinceMillis)
        .setHint("jakarta.persistence.query.timeout", UsageGaugeQueries.TIMEOUT_MILLIS)
        .getSingleResult();
  }
}
