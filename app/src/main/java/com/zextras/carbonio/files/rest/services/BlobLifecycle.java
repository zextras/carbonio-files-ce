// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.services;

import com.google.common.collect.Lists;
import com.zextras.carbonio.files.dal.dao.ebean.TombstonePK;
import com.zextras.carbonio.files.dal.repositories.impl.Transactions;
import com.zextras.carbonio.files.dal.repositories.interfaces.TombstoneRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.VersionReservationRepository;
import com.zextras.carbonio.files.metrics.BlobDeletionMetrics;
import com.zextras.carbonio.files.rest.services.VersionReservations.Reservation;
import com.zextras.filestore.api.Filestore;
import com.zextras.filestore.api.UploadResponse;
import com.zextras.filestore.model.BulkDeleteRequestItem;
import com.zextras.filestore.model.BulkDeleteResponseItem;
import com.zextras.filestore.model.FilesIdentifier;
import com.zextras.filestore.model.IdentifierType;
import io.vavr.control.Try;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The one path that deletes blobs and clears their tombstones. */
@ApplicationScoped
public class BlobLifecycle {

  private static final Logger logger = LoggerFactory.getLogger(BlobLifecycle.class);

  public static final int DELETE_BATCH_SIZE = 500;

  private final Filestore fileStore;
  private final TombstoneRepository tombstoneRepository;
  private final VersionReservationRepository reservationRepository;
  private final Transactions transactions;
  private final BlobDeletionMetrics metrics;

  @Inject
  public BlobLifecycle(
      Filestore fileStore,
      TombstoneRepository tombstoneRepository,
      VersionReservationRepository reservationRepository,
      Transactions transactions,
      BlobDeletionMetrics metrics) {
    this.fileStore = fileStore;
    this.tombstoneRepository = tombstoneRepository;
    this.reservationRepository = reservationRepository;
    this.transactions = transactions;
    this.metrics = metrics;
  }

  /**
   * @return empty when the outcome is unknown (outage, null, malformed body), else the keys the
   *     store reported as not deleted
   */
  public Optional<Set<BlobKey>> delete(String ownerId, Collection<BlobKey> keys) {
    if (keys.isEmpty()) {
      return Optional.of(Set.of());
    }
    List<BulkDeleteResponseItem> failed;
    try {
      failed =
          fileStore.bulkDelete(
              IdentifierType.files,
              ownerId,
              keys.stream()
                  .map(k -> BulkDeleteRequestItem.filesItem(k.nodeId(), k.version()))
                  .toList());
    } catch (Exception e) {
      // NPE = malformed body: unknown outcome, not a per-blob failure.
      logger.warn("Bulk delete for owner {} failed: {}. Outcome unknown.", ownerId, e.getMessage());
      metrics.unknown(keys.size());
      return Optional.empty();
    }
    if (failed == null) {
      logger.warn("Bulk delete for owner {} returned null. Outcome unknown.", ownerId);
      metrics.unknown(keys.size());
      return Optional.empty();
    }
    Set<String> failedNodes = new HashSet<>();
    Set<BlobKey> failedKeys = new HashSet<>();
    failed.forEach(
        item ->
            item.getVersion()
                .ifPresentOrElse(
                    version -> failedKeys.add(new BlobKey(item.getNode(), version)),
                    () -> failedNodes.add(item.getNode())));
    Set<BlobKey> notDeleted =
        keys.stream()
            .filter(k -> failedKeys.contains(k) || failedNodes.contains(k.nodeId()))
            .collect(Collectors.toSet());
    metrics.deleted(keys.stream().filter(k -> !notDeleted.contains(k)).count());
    return Optional.of(notDeleted);
  }

  /** Runs after the commit that wrote the tombstones; never throws. */
  public void deleteAndClear(String ownerId, Collection<BlobKey> keys) {
    for (List<BlobKey> batch : Lists.partition(List.copyOf(keys), DELETE_BATCH_SIZE)) {
      deleteBatchAndClear(ownerId, batch);
    }
  }

  private void deleteBatchAndClear(String ownerId, List<BlobKey> batch) {
    try {
      delete(ownerId, batch)
          .ifPresent(
              failed -> {
                metrics.failed(failed.size());
                List<TombstonePK> deleted =
                    batch.stream()
                        .filter(k -> !failed.contains(k))
                        .map(k -> new TombstonePK(k.nodeId(), k.version()))
                        .toList();
                if (!deleted.isEmpty()) {
                  tombstoneRepository.deleteTombstones(deleted);
                }
              });
    } catch (RuntimeException e) {
      logger.warn("Unable to clear the tombstones of owner {}: {}", ownerId, e.getMessage());
    }
  }

  /** Copies without overriding the destination. */
  public Try<UploadResponse> copy(FilesIdentifier source, FilesIdentifier destination) {
    return Try.of(() -> fileStore.copy(source, destination, false));
  }

  /**
   * The blob of this reservation will never be published: tombstone it and try to delete it now.
   */
  public void discard(Reservation reservation) {
    discard(List.of(reservation));
  }

  /** Never throws; a reservation the purge claimed first is left to the purge. */
  public void discard(List<Reservation> reservations) {
    tombstone(reservations).stream()
        .collect(Collectors.groupingBy(Reservation::blobOwnerId))
        .forEach(
            (owner, rs) ->
                deleteAndClear(
                    owner, rs.stream().map(r -> new BlobKey(r.nodeId(), r.version())).toList()));
  }

  /**
   * The write of this reservation failed, so there is nothing worth deleting now: the purge deletes
   * whatever the store kept. Never throws.
   */
  public void abandon(Reservation reservation) {
    abandon(List.of(reservation));
  }

  public void abandon(List<Reservation> reservations) {
    tombstone(reservations);
  }

  private List<Reservation> tombstone(List<Reservation> reservations) {
    try {
      return transactions.inNewTransaction(() -> tombstoneUnpublished(reservations));
    } catch (RuntimeException e) {
      logger.warn(
          "Unable to tombstone {} reservations: {}. The purge will reclaim them.",
          reservations.size(),
          e.getMessage());
      return List.of();
    }
  }

  private List<Reservation> tombstoneUnpublished(List<Reservation> reservations) {
    List<Reservation> mine = new ArrayList<>();
    for (Reservation reservation : reservations) {
      if (reservationRepository.consume(reservation.nodeId(), reservation.version())) {
        tombstoneRepository.createNewTombstone(
            reservation.nodeId(), reservation.blobOwnerId(), reservation.version());
        mine.add(reservation);
      }
    }
    return mine;
  }

  // It seems that manual checking is sometimes necessary
  public boolean exists(String nodeId, int version, String ownerId) {
    try {
      InputStream blobStream = fileStore.download(FilesIdentifier.of(nodeId, version, ownerId));
      blobStream.close();
      return true;
    } catch (Exception e) {
      return false;
    }
  }
}
