// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.files.dal.dao.ebean.FileVersion;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.dao.ebean.Tombstone;
import com.zextras.carbonio.files.dal.dao.ebean.TombstonePK;
import com.zextras.carbonio.files.dal.dao.ebean.VersionReservation;
import com.zextras.carbonio.files.dal.repositories.impl.Transactions;
import com.zextras.carbonio.files.dal.repositories.interfaces.FileVersionRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.OverwriteLeaseRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.TombstoneRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.VersionReservationRepository;
import com.zextras.carbonio.files.metrics.BlobDeletionMetrics;
import com.zextras.carbonio.files.rest.services.BlobKey;
import com.zextras.carbonio.files.rest.services.BlobLifecycle;
import com.zextras.filestore.api.Filestore;
import com.zextras.filestore.model.BulkDeleteResponseItem;
import com.zextras.filestore.model.IdentifierType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * Plain JUnit (NOT {@code @QuarkusTest}) unit test for {@link PurgeService}'s orchestration/outage
 * logic, replacing both {@code com.zextras.carbonio.files.acceptance.PurgeApiIT} (which drove the
 * scheduler through the {@code AcceptancePurgeBridge} reflection hack, now deleted) and the
 * white-box {@code PurgeServiceIT} (which needed a real Postgres Testcontainer). Since {@link
 * PurgeService#purgeTrashedNodes} / {@link PurgeService#purgeTombstones} are package-private, this
 * test lives in the SAME package and calls them directly — no reflection, no Arc.
 *
 * <p><b>Coverage change (accepted, per the acceptance-to-Quarkus-tests plan's D1 rule):</b> purge
 * has no HTTP trigger, so the end-to-end "cron actually deletes rows from Postgres" is no longer
 * black-box; the exact tombstone-selection/trashed-node SQL (real {@code WHERE ... older than N
 * days}, real cascading deletes) loses real-DB coverage and is asserted here via mocked repository
 * interactions only. The orchestration/outage DECISION LOGIC (which is what actually broke in the
 * past — outage vs partial-failure vs give-up-after-N-retries) is preserved exactly.
 */
class PurgeServiceTest {

  private NodeRepository nodeRepository;
  private FileVersionRepository fileVersionRepository;
  private TombstoneRepository tombstoneRepository;
  private VersionReservationRepository versionReservationRepository;
  private OverwriteLeaseRepository overwriteLeaseRepository;
  private Filestore filestore;
  private Transactions transactions;
  private PurgeService purgeService;
  private SimpleMeterRegistry registry;

  private static final long TRASHED_AT = System.currentTimeMillis() - 40L * 86400 * 1000;

  private static Node trashedNode(String id, String ownerId, NodeType type, String ancestorIds) {
    return new Node(
        id,
        ownerId,
        ownerId,
        "TRASH_ROOT",
        TRASHED_AT,
        TRASHED_AT,
        "name-" + id,
        "desc",
        type,
        ancestorIds,
        1L);
  }

  private final Map<String, List<FileVersion>> versionsOf = new HashMap<>();
  private final Set<String> deletedNodeIds = new HashSet<>();
  private final List<Node> knownNodes = new ArrayList<>();

  private void givenTrashedTop(Node top, List<Node> subtree) {
    subtree.forEach(
        node ->
            when(nodeRepository.getNode(node.getId()))
                .thenAnswer(
                    i ->
                        deletedNodeIds.contains(node.getId())
                            ? Optional.empty()
                            : Optional.of(node)));
    knownNodes.addAll(subtree);
    when(nodeRepository.getFileIdsInSubtree(top.getId()))
        .thenAnswer(
            i ->
                subtree.stream()
                    .filter(node -> !node.getNodeType().equals(NodeType.FOLDER))
                    .filter(node -> !deletedNodeIds.contains(node.getId()))
                    .map(Node::getId)
                    .toList());
    when(nodeRepository.filterIdsUnderAncestor(eq(top.getId()), anyCollection()))
        .thenAnswer(
            i ->
                i.<Collection<String>>getArgument(1).stream()
                    .filter(id -> !deletedNodeIds.contains(id))
                    .filter(
                        id ->
                            subtree.stream()
                                .anyMatch(
                                    node ->
                                        node.getId().equals(id)
                                            && node.getAncestorsList().contains(top.getId())))
                    .toList());
  }

  private static VersionReservation reservation(
      String nodeId, int version, String ownerId, int attempts) {
    VersionReservation reservation = mock(VersionReservation.class);
    when(reservation.getNodeId()).thenReturn(nodeId);
    when(reservation.getVersion()).thenReturn(version);
    when(reservation.getOwnerId()).thenReturn(ownerId);
    when(reservation.getAttempts()).thenReturn(attempts);
    return reservation;
  }

  private static BulkDeleteResponseItem failedItem(String nodeId, int version) {
    BulkDeleteResponseItem item = failedItem(nodeId);
    when(item.getVersion()).thenReturn(Optional.of(version));
    return item;
  }

  private static BulkDeleteResponseItem failedItem(String nodeId) {
    BulkDeleteResponseItem item = mock(BulkDeleteResponseItem.class);
    when(item.getNode()).thenReturn(nodeId);
    return item;
  }

  private void givenTombstones(List<Tombstone> tombstones) {
    when(tombstoneRepository.getTombstones()).thenReturn(tombstones);
    doAnswer(
            i -> {
              Collection<TombstonePK> ids = i.getArgument(0);
              tombstones.stream()
                  .filter(t -> ids.contains(new TombstonePK(t.getNodeId(), t.getVersion())))
                  .forEach(t -> t.setAttempts(t.getAttempts() + 1));
              return null;
            })
        .when(tombstoneRepository)
        .incrementAttempts(anyCollection());
  }

  @BeforeEach
  void setUp() {
    nodeRepository = mock(NodeRepository.class);
    fileVersionRepository = mock(FileVersionRepository.class);
    versionsOf.clear();
    tombstoneRepository = mock(TombstoneRepository.class);
    versionReservationRepository = mock(VersionReservationRepository.class);
    overwriteLeaseRepository = mock(OverwriteLeaseRepository.class);
    filestore = mock(Filestore.class);

    transactions = mock(Transactions.class);
    try {
      when(transactions.inNewTransaction(any()))
          .thenAnswer(invocation -> invocation.<Callable<?>>getArgument(0).call());
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    deletedNodeIds.clear();
    knownNodes.clear();
    when(nodeRepository.deleteSubtrees(anyCollection()))
        .thenAnswer(
            i -> {
              Collection<String> roots = i.getArgument(0);
              Map<String, List<BlobKey>> keysByOwner = new HashMap<>();
              for (Node node : knownNodes) {
                boolean deleted =
                    roots.contains(node.getId())
                        || node.getAncestorsList().stream().anyMatch(roots::contains);
                if (deleted && deletedNodeIds.add(node.getId())) {
                  versionsOf
                      .getOrDefault(node.getId(), List.of())
                      .forEach(
                          version ->
                              keysByOwner
                                  .computeIfAbsent(node.getOwnerId(), k -> new ArrayList<>())
                                  .add(BlobKey.of(version)));
                }
              }
              return keysByOwner;
            });
    registry = new SimpleMeterRegistry();
    BlobDeletionMetrics blobMetrics = new BlobDeletionMetrics(registry);
    purgeService =
        new PurgeService(
            nodeRepository,
            fileVersionRepository,
            tombstoneRepository,
            versionReservationRepository,
            overwriteLeaseRepository,
            new BlobLifecycle(
                filestore,
                tombstoneRepository,
                versionReservationRepository,
                transactions,
                blobMetrics),
            transactions,
            blobMetrics,
            Duration.ofHours(24));
  }

  // ---------------------------------------------------------------------------- purgeTrashedNodes

  private static FileVersion version(String nodeId, String owner, int version) {
    return new FileVersion(nodeId, owner, 1L, version, "text/plain", 1L, "d", false);
  }

  private Node folderF;
  private Node fileA;
  private Node subS;
  private Node fileB;
  private List<FileVersion> aVersions;
  private List<FileVersion> bVersions;

  private void givenTrashedTree() {
    folderF = trashedNode("folder-f", "owner-1", NodeType.FOLDER, "TRASH_ROOT");
    fileA = trashedNode("file-a", "owner-1", NodeType.TEXT, "TRASH_ROOT,folder-f");
    subS = trashedNode("sub-s", "owner-1", NodeType.FOLDER, "TRASH_ROOT,folder-f");
    fileB = trashedNode("file-b", "owner-2", NodeType.TEXT, "TRASH_ROOT,folder-f,sub-s");
    aVersions = List.of(version("file-a", "owner-1", 1), version("file-a", "owner-1", 2));
    bVersions = List.of(version("file-b", "owner-2", 1));
    when(nodeRepository.getTrashedTopNodes(anyLong())).thenReturn(List.of(folderF));
    givenTrashedTop(folderF, List.of(folderF, fileA, subS, fileB));
    versionsOf.put("file-a", aVersions);
    versionsOf.put("file-b", bVersions);
  }

  @Test
  void purgeTrashedNodesWritesTombstonesAndDeletesRowsBeforeAnyBlobDelete() throws Exception {
    givenTrashedTree();
    when(filestore.bulkDelete(any(), any(), anyList())).thenReturn(List.of());

    purgeService.purgeTrashedNodes(30);

    InOrder order = inOrder(transactions, tombstoneRepository, nodeRepository, filestore);
    order.verify(transactions).inNewTransaction(any());
    order.verify(nodeRepository).deleteSubtrees(List.of("file-a", "file-b"));
    order.verify(nodeRepository).deleteSubtrees(List.of("folder-f"));
    order.verify(filestore).bulkDelete(eq(IdentifierType.files), eq("owner-1"), anyList());
    order.verify(filestore).bulkDelete(eq(IdentifierType.files), eq("owner-2"), anyList());
    verify(tombstoneRepository)
        .deleteTombstones(List.of(new TombstonePK("file-a", 1), new TombstonePK("file-a", 2)));
    verify(tombstoneRepository).deleteTombstones(List.of(new TombstonePK("file-b", 1)));
  }

  @Test
  void purgeTrashedNodesOnlyAsksForTheTopNodesOlderThanTheRetention() {
    when(nodeRepository.getTrashedTopNodes(anyLong())).thenReturn(List.of());

    purgeService.purgeTrashedNodes(30);

    ArgumentCaptor<Long> ts = ArgumentCaptor.forClass(Long.class);
    verify(nodeRepository).getTrashedTopNodes(ts.capture());
    assertThat(ts.getValue())
        .isLessThan(System.currentTimeMillis() - 29L * 86400 * 1000)
        .isGreaterThan(System.currentTimeMillis() - 31L * 86400 * 1000);
    verify(nodeRepository, never()).deleteSubtrees(any());
    verifyNoInteractions(filestore);
  }

  @Test
  void purgeTrashedNodesDoesNotDeleteAnyBlobWhenTheDatabaseTransactionFails() {
    givenTrashedTree();
    doThrow(new RuntimeException("db down")).when(nodeRepository).deleteSubtrees(any());

    purgeService.purgeTrashedNodes(30);

    verifyNoInteractions(filestore);
  }

  @Test
  void purgeTrashedNodesContinuesWithTheNextTopNodeWhenOneFails() throws Exception {
    givenTrashedTree();
    Node other = trashedNode("file-c", "owner-3", NodeType.TEXT, "TRASH_ROOT");
    when(nodeRepository.getTrashedTopNodes(anyLong())).thenReturn(List.of(folderF, other));
    List<FileVersion> cVersions = List.of(version("file-c", "owner-3", 1));
    versionsOf.put("file-c", cVersions);
    givenTrashedTop(other, List.of(other));
    doThrow(new RuntimeException("db down"))
        .when(nodeRepository)
        .deleteSubtrees(List.of("file-a", "file-b"));
    when(filestore.bulkDelete(any(), any(), anyList())).thenReturn(List.of());

    purgeService.purgeTrashedNodes(30);

    verify(nodeRepository).deleteSubtrees(List.of("file-c"));
    verify(filestore).bulkDelete(eq(IdentifierType.files), eq("owner-3"), anyList());
    verify(filestore, never()).bulkDelete(eq(IdentifierType.files), eq("owner-1"), anyList());
  }

  @Test
  void purgeTrashedNodesKeepsTheTombstoneOfABlobThatFailedToDeleteWithoutCountingAnAttempt()
      throws Exception {
    givenTrashedTree();
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-1"), anyList()))
        .thenReturn(List.of());
    List<BulkDeleteResponseItem> failedB = List.of(failedItem("file-b", 1));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-2"), anyList()))
        .thenReturn(failedB);

    purgeService.purgeTrashedNodes(30);

    verify(tombstoneRepository, never()).deleteTombstones(List.of(new TombstonePK("file-b", 1)));
    verify(tombstoneRepository, never()).incrementAttempts(any());
    verify(tombstoneRepository)
        .deleteTombstones(List.of(new TombstonePK("file-a", 1), new TombstonePK("file-a", 2)));
  }

  @Test
  void purgeTrashedNodesKeepsTheTombstonesWhenBulkDeleteReturnsNullOrThrowsNpe() throws Exception {
    givenTrashedTree();
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-1"), anyList())).thenReturn(null);
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-2"), anyList()))
        .thenThrow(new NullPointerException("ids"));

    purgeService.purgeTrashedNodes(30);

    verify(nodeRepository).deleteSubtrees(List.of("folder-f"));
    verify(tombstoneRepository, never()).deleteTombstones(any());
    verify(tombstoneRepository, never()).incrementAttempts(any());
  }

  @Test
  void purgeTrashedNodesPurgesAChildTouchedAfterItsTrashedTopWithTheTop() throws Exception {
    givenTrashedTree();
    fileA.setUpdatedAt(System.currentTimeMillis() + 1000);
    when(filestore.bulkDelete(any(), any(), anyList())).thenReturn(List.of());

    purgeService.purgeTrashedNodes(30);

    verify(nodeRepository).deleteSubtrees(List.of("file-a", "file-b"));
    verify(nodeRepository).deleteSubtrees(List.of("folder-f"));
  }

  @Test
  void purgeTrashedNodesSkipsATopRestoredOrTouchedSinceTheRunStarted() {
    givenTrashedTree();
    Node restored =
        new Node(
            "folder-f",
            "owner-1",
            "owner-1",
            "LOCAL_ROOT",
            TRASHED_AT,
            System.currentTimeMillis(),
            "name-folder-f",
            "desc",
            NodeType.FOLDER,
            "LOCAL_ROOT",
            1L);
    when(nodeRepository.getNode("folder-f")).thenReturn(Optional.of(restored));

    purgeService.purgeTrashedNodes(30);

    verify(nodeRepository, never()).getFileIdsInSubtree(any());
    verify(nodeRepository, never()).deleteSubtrees(any());
    verifyNoInteractions(filestore);
  }

  @Test
  void purgeTrashedNodesDeletesTheBlobsOfEveryTreeOfAnOwnerInOneCall() throws Exception {
    Node first = trashedNode("file-x", "owner-1", NodeType.TEXT, "TRASH_ROOT");
    Node second = trashedNode("file-y", "owner-1", NodeType.TEXT, "TRASH_ROOT");
    when(nodeRepository.getTrashedTopNodes(anyLong())).thenReturn(List.of(first, second));
    givenTrashedTop(first, List.of(first));
    givenTrashedTop(second, List.of(second));
    versionsOf.put("file-x", List.of(version("file-x", "owner-1", 1)));
    versionsOf.put("file-y", List.of(version("file-y", "owner-1", 1)));
    when(filestore.bulkDelete(any(), any(), anyList())).thenReturn(List.of());

    purgeService.purgeTrashedNodes(30);

    verify(filestore, times(1)).bulkDelete(eq(IdentifierType.files), eq("owner-1"), anyList());
    verify(tombstoneRepository)
        .deleteTombstones(List.of(new TombstonePK("file-x", 1), new TombstonePK("file-y", 1)));
  }

  @Test
  void purgeTrashedNodesPurgesTheFilesOfALargeTreeInBoundedTransactions() throws Exception {
    Node top = trashedNode("folder-big", "owner-1", NodeType.FOLDER, "TRASH_ROOT");
    List<Node> files =
        IntStream.rangeClosed(1, PurgeService.PURGE_BATCH_SIZE + 1)
            .mapToObj(
                i -> trashedNode("file-" + i, "owner-1", NodeType.TEXT, "TRASH_ROOT,folder-big"))
            .toList();
    List<Node> subtree = new ArrayList<>(files);
    subtree.add(0, top);
    when(nodeRepository.getTrashedTopNodes(anyLong())).thenReturn(List.of(top));
    givenTrashedTop(top, subtree);
    when(filestore.bulkDelete(any(), any(), anyList())).thenReturn(List.of());

    purgeService.purgeTrashedNodes(30);

    ArgumentCaptor<Collection<String>> deleted = ArgumentCaptor.captor();
    verify(nodeRepository, times(3)).deleteSubtrees(deleted.capture());
    assertThat(deleted.getAllValues())
        .extracting(Collection::size)
        .containsExactly(PurgeService.PURGE_BATCH_SIZE, 1, 1);
    assertThat(deleted.getAllValues().get(2)).containsExactly("folder-big");
    verify(transactions, times(3)).inNewTransaction(any());
  }

  @Test
  void purgeTrashedNodesStopsPurgingATreeRestoredBetweenTwoBatches() {
    Node top = trashedNode("folder-big", "owner-1", NodeType.FOLDER, "TRASH_ROOT");
    List<Node> files =
        IntStream.rangeClosed(1, PurgeService.PURGE_BATCH_SIZE + 1)
            .mapToObj(
                i -> trashedNode("file-" + i, "owner-1", NodeType.TEXT, "TRASH_ROOT,folder-big"))
            .toList();
    List<Node> subtree = new ArrayList<>(files);
    subtree.add(0, top);
    when(nodeRepository.getTrashedTopNodes(anyLong())).thenReturn(List.of(top));
    givenTrashedTop(top, subtree);
    Node restored =
        new Node(
            "folder-big",
            "owner-1",
            "owner-1",
            "LOCAL_ROOT",
            TRASHED_AT,
            System.currentTimeMillis(),
            "name-folder-big",
            "desc",
            NodeType.FOLDER,
            "LOCAL_ROOT",
            1L);
    when(nodeRepository.getNode("folder-big"))
        .thenReturn(Optional.of(top), Optional.of(top), Optional.of(restored));

    purgeService.purgeTrashedNodes(30);

    verify(nodeRepository, times(1)).deleteSubtrees(anyCollection());
    verify(nodeRepository, never()).deleteSubtrees(List.of("folder-big"));
  }

  @Test
  void purgeTrashedNodesDoesNothingWhenThereAreNoTrashedNodes() {
    when(nodeRepository.getTrashedTopNodes(anyLong())).thenReturn(List.of());

    purgeService.purgeTrashedNodes(30);

    verifyNoMoreInteractions(filestore);
    verify(nodeRepository, never()).deleteSubtrees(any());
  }

  // ------------------------------------------------------------------------------ purgeTombstones

  @Test
  void purgeTombstonesRemovesTombstoneWhenBulkDeleteSucceeds() throws Exception {
    Tombstone tombstone = new Tombstone("node-a", "owner-1", 1L, 1);
    givenTombstones(List.of(tombstone));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-1"), anyList()))
        .thenReturn(List.of());

    purgeService.purgeTombstones();

    verify(tombstoneRepository).deleteTombstones(List.of(new TombstonePK("node-a", 1)));
    verify(tombstoneRepository, never()).incrementAttempts(any());
  }

  @Test
  void purgeTombstonesKeepsAndIncrementsAttemptsOnAGenuinePartialFailure() throws Exception {
    Tombstone keptFailing = new Tombstone("node-fail", "owner-2", 1L, 1);
    Tombstone succeeding = new Tombstone("node-ok", "owner-2", 1L, 1);
    givenTombstones(List.of(keptFailing, succeeding));
    List<BulkDeleteResponseItem> partialFailure = List.of(failedItem("node-fail"));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-2"), anyList()))
        .thenReturn(partialFailure);

    purgeService.purgeTombstones();

    verify(tombstoneRepository).deleteTombstones(List.of(new TombstonePK("node-ok", 1)));
    verify(tombstoneRepository).deleteTombstones(anyCollection());
    verify(tombstoneRepository).incrementAttempts(List.of(new TombstonePK("node-fail", 1)));
    assertThat(keptFailing.getAttempts()).isEqualTo(1);
    assertThat(succeeding.getAttempts()).isZero();
  }

  @Test
  void purgeTombstonesKeepsWithoutTouchingAttemptsOnACompleteOutage() throws Exception {
    Tombstone tombstone = new Tombstone("node-b", "owner-3", 1L, 1);
    givenTombstones(List.of(tombstone));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-3"), anyList()))
        .thenThrow(new RuntimeException("connection refused"));

    purgeService.purgeTombstones();

    verify(tombstoneRepository, never()).deleteTombstones(any());
    verify(tombstoneRepository, never()).incrementAttempts(any());
    assertThat(tombstone.getAttempts()).isZero();
  }

  @Test
  void purgeTombstonesKeepsWithoutTouchingAttemptsWhenBulkDeleteReturnsNull() throws Exception {
    // A null/empty response is NOT a success signal (happens on connection failure) and must be
    // treated like an outage, never as "all deleted".
    Tombstone tombstone = new Tombstone("node-c", "owner-4", 1L, 1);
    givenTombstones(List.of(tombstone));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-4"), anyList())).thenReturn(null);

    purgeService.purgeTombstones();

    verify(tombstoneRepository, never()).deleteTombstones(any());
    verify(tombstoneRepository, never()).incrementAttempts(any());
    assertThat(tombstone.getAttempts()).isZero();
  }

  @Test
  void purgeTombstonesNeverDropsATombstoneAcrossThreeConsecutiveOutageCycles() throws Exception {
    // An outage must NEVER burn the retry budget, no matter how many cycles pass: attempts stay
    // untouched at 0 for every one of 3 consecutive purge runs while storages is down.
    Tombstone tombstone = new Tombstone("node-d", "owner-5", 1L, 1);
    givenTombstones(List.of(tombstone));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-5"), anyList()))
        .thenThrow(new RuntimeException("connection refused"));

    for (int run = 1; run <= 3; run++) {
      purgeService.purgeTombstones();
      assertThat(tombstone.getAttempts()).as("attempts after outage run " + run).isZero();
    }
    verify(tombstoneRepository, never()).deleteTombstones(any());
    verify(tombstoneRepository, never()).incrementAttempts(any());
  }

  @Test
  void purgeTombstonesDropsTheBlobAsAnOrphanAfterTheThirdConsecutivePartialFailure()
      throws Exception {
    // MAX_TOMBSTONE_RETRIES = 3: a blob PowerStore keeps genuinely rejecting (HTTP 200, listed in
    // the failed-ids response — NOT an outage) is dropped as an accepted orphan on the 3rd run.
    Tombstone tombstone = new Tombstone("node-e", "owner-6", 1L, 1);
    givenTombstones(List.of(tombstone));
    List<BulkDeleteResponseItem> partialFailure = List.of(failedItem("node-e"));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-6"), anyList()))
        .thenReturn(partialFailure);

    purgeService.purgeTombstones(); // run 1 -> attempts=1, kept
    assertThat(tombstone.getAttempts()).isEqualTo(1);
    purgeService.purgeTombstones(); // run 2 -> attempts=2, kept
    assertThat(tombstone.getAttempts()).isEqualTo(2);
    purgeService.purgeTombstones(); // run 3 -> attempts+1==3==MAX -> orphan accepted, dropped

    verify(tombstoneRepository, times(3)).getTombstones();
    verify(tombstoneRepository).deleteTombstones(List.of(new TombstonePK("node-e", 1)));
    verify(tombstoneRepository, times(2)).incrementAttempts(List.of(new TombstonePK("node-e", 1)));
  }

  @Test
  void purgeTombstonesRemovesNormallyWhenABlobRecoversOnTheSecondRun() throws Exception {
    // Retry-and-recover: a blob that fails once but succeeds on the second run is removed
    // normally, well before the retry cap — the counter is not a one-way ratchet toward deletion.
    Tombstone tombstone = new Tombstone("node-f", "owner-7", 1L, 1);
    givenTombstones(List.of(tombstone));
    List<BulkDeleteResponseItem> partialFailure = List.of(failedItem("node-f"));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-7"), anyList()))
        .thenReturn(partialFailure);

    purgeService.purgeTombstones(); // run 1 -> attempts=1, kept
    assertThat(tombstone.getAttempts()).isEqualTo(1);

    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-7"), anyList()))
        .thenReturn(List.of());
    purgeService.purgeTombstones(); // run 2 -> succeeds -> removed, nowhere near the retry cap

    verify(tombstoneRepository).deleteTombstones(List.of(new TombstonePK("node-f", 1)));
  }

  @Test
  void purgeTombstonesMatchesTheFailedItemsByNodeAndVersion() throws Exception {
    Tombstone failing = new Tombstone("n1", "owner-9", 1L, 2);
    Tombstone deleted = new Tombstone("n1", "owner-9", 1L, 3);
    givenTombstones(List.of(failing, deleted));
    List<BulkDeleteResponseItem> notDeleted = List.of(failedItem("n1", 2));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-9"), anyList()))
        .thenReturn(notDeleted);

    purgeService.purgeTombstones();

    verify(tombstoneRepository).deleteTombstones(List.of(new TombstonePK("n1", 3)));
    verify(tombstoneRepository).deleteTombstones(anyCollection());
    verify(tombstoneRepository).incrementAttempts(List.of(new TombstonePK("n1", 2)));
    assertThat(failing.getAttempts()).isEqualTo(1);
    assertThat(deleted.getAttempts()).isZero();
  }

  @Test
  void purgeTombstonesTreatsAnItemWithoutVersionAsFailingEveryVersionOfTheNode() throws Exception {
    Tombstone first = new Tombstone("n1", "owner-9", 1L, 2);
    Tombstone second = new Tombstone("n1", "owner-9", 1L, 3);
    givenTombstones(List.of(first, second));
    List<BulkDeleteResponseItem> notDeleted = List.of(failedItem("n1"));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-9"), anyList()))
        .thenReturn(notDeleted);

    purgeService.purgeTombstones();

    verify(tombstoneRepository, never()).deleteTombstones(any());
    verify(tombstoneRepository)
        .incrementAttempts(List.of(new TombstonePK("n1", 2), new TombstonePK("n1", 3)));
    assertThat(first.getAttempts()).isEqualTo(1);
    assertThat(second.getAttempts()).isEqualTo(1);
  }

  @Test
  void purgeTombstonesKeepsEverythingAndCountsNothingWhenTheBodyIsMalformed() throws Exception {
    Tombstone tombstone = new Tombstone("n1", "owner-9", 1L, 2);
    givenTombstones(List.of(tombstone));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-9"), anyList()))
        .thenThrow(new NullPointerException("malformed"));

    purgeService.purgeTombstones();

    verify(tombstoneRepository, never()).deleteTombstones(any());
    verify(tombstoneRepository, never()).incrementAttempts(any());
    assertThat(tombstone.getAttempts()).isZero();
  }

  @Test
  void purgeTombstonesDoesNothingWhenThereAreNoTombstones() {
    givenTombstones(List.of());

    purgeService.purgeTombstones();

    verifyNoMoreInteractions(filestore);
  }

  private double deleted(String outcome) {
    return registry.get("carbonio.files.blobs.deleted").tag("outcome", outcome).counter().count();
  }

  private Double pending() {
    return registry.find("carbonio.files.blobs.pending.deletion").gauge() == null
        ? null
        : registry.get("carbonio.files.blobs.pending.deletion").gauge().value();
  }

  @Test
  void theDeletedCountersAreRegisteredAtZeroAndThePendingGaugeIsAbsentBeforeTheFirstRun() {
    for (String outcome : List.of("success", "failure", "unknown", "abandoned")) {
      assertThat(deleted(outcome)).isZero();
    }
    assertThat(pending()).isNull();
  }

  @Test
  void aRunCountsDeletedFailedAndExposesThePendingTombstones() throws Exception {
    givenTombstones(
        List.of(
            new Tombstone("node-ok", "owner-1", 1L, 1),
            new Tombstone("node-ko", "owner-1", 1L, 1)));
    List<BulkDeleteResponseItem> rejected = List.of(failedItem("node-ko"));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-1"), anyList()))
        .thenReturn(rejected);

    purgeService.purgeTombstones();

    assertThat(pending()).isEqualTo(2.0);
    assertThat(deleted("success")).isEqualTo(1.0);
    assertThat(deleted("failure")).isEqualTo(1.0);
    assertThat(deleted("unknown")).isZero();
    assertThat(deleted("abandoned")).isZero();
  }

  @Test
  void anOutageCountsTheBlobsAsUnknown() throws Exception {
    givenTombstones(List.of(new Tombstone("node-b", "owner-3", 1L, 1)));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-3"), anyList()))
        .thenThrow(new RuntimeException("connection refused"));

    purgeService.purgeTombstones();

    assertThat(deleted("unknown")).isEqualTo(1.0);
    assertThat(deleted("success")).isZero();
    assertThat(deleted("failure")).isZero();
  }

  @Test
  void aBlobRejectedUntilTheRetryCapIsCountedFailedTwiceThenAbandoned() throws Exception {
    Tombstone tombstone = new Tombstone("node-e", "owner-6", 1L, 1);
    givenTombstones(List.of(tombstone));
    List<BulkDeleteResponseItem> rejected = List.of(failedItem("node-e"));
    when(filestore.bulkDelete(eq(IdentifierType.files), eq("owner-6"), anyList()))
        .thenReturn(rejected);

    purgeService.purgeTombstones();
    purgeService.purgeTombstones();
    purgeService.purgeTombstones();

    assertThat(deleted("failure")).isEqualTo(2.0);
    assertThat(deleted("abandoned")).isEqualTo(1.0);
    assertThat(deleted("success")).isZero();
  }

  @Test
  void thePendingGaugeIsZeroWhenThereAreNoTombstones() {
    givenTombstones(List.of());

    purgeService.purgeTombstones();

    assertThat(pending()).isZero();
  }

  @Test
  void theBlobsOfATrashedTreeAreCountedDeleted() throws Exception {
    givenTrashedTree();
    when(filestore.bulkDelete(eq(IdentifierType.files), anyString(), anyList()))
        .thenReturn(List.of());

    purgeService.purgeTrashedNodes(30);

    assertThat(deleted("success")).isGreaterThan(0.0);
    assertThat(deleted("failure")).isZero();
  }

  // ------------------------------------------------------------------- purgeExpiredReservations

  @Test
  void purgeExpiredReservationsClaimsTheReservationsOlderThanTheExpiry() {
    when(versionReservationRepository.getPurging()).thenReturn(List.of());

    purgeService.purgeExpiredReservations();

    verify(versionReservationRepository).claimExpired(Duration.ofHours(24));
  }

  @Test
  void
      purgeExpiredReservationsTurnsAnUnpublishedReservationIntoATombstoneWithoutTouchingTheStore() {
    VersionReservation unpublished = reservation("node-a", 2, "owner-1", 0);
    when(versionReservationRepository.getPurging()).thenReturn(List.of(unpublished));
    when(fileVersionRepository.getFileVersion("node-a", 2)).thenReturn(Optional.empty());

    purgeService.purgeExpiredReservations();

    verify(transactions, times(1)).inNewTransaction(any());
    verify(tombstoneRepository).createNewTombstone("node-a", "owner-1", 2);
    verify(versionReservationRepository).remove(unpublished);
    verifyNoInteractions(filestore);
  }

  @Test
  void purgeExpiredReservationsNeverDeletesTheBlobOfAnExistingVersion() {
    VersionReservation published = reservation("node-a", 2, "owner-1", 0);
    when(versionReservationRepository.getPurging()).thenReturn(List.of(published));
    when(fileVersionRepository.getFileVersion("node-a", 2))
        .thenReturn(
            Optional.of(new FileVersion("node-a", "owner-1", 1L, 2, "text/plain", 1L, "d", false)));

    purgeService.purgeExpiredReservations();

    verify(versionReservationRepository).remove(published);
    verify(tombstoneRepository, never()).createNewTombstone(any(), any(), any());
    verifyNoMoreInteractions(filestore);
  }

  @Test
  void purgeExpiredOverwriteLeasesRemovesOnlyTheRowsExpiredForOverAnHour() {
    purgeService.purgeExpiredOverwriteLeases();

    verify(overwriteLeaseRepository).removeExpired(Duration.ofHours(1));
    verifyNoInteractions(filestore);
  }
}
