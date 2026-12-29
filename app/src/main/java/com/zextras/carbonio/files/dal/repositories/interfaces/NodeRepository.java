// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.dal.repositories.interfaces;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.dao.ebean.NodeCustomAttributes;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.dao.ebean.TrashedNode;
import com.zextras.carbonio.files.dal.repositories.impl.ebean.utilities.NodeSort;
import com.zextras.carbonio.files.rest.services.BlobKey;
import jakarta.annotation.Nullable;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.commons.lang3.tuple.ImmutablePair;

/**
 * This is the only class allowed to execute CRUD operations on a {@link Node} element.
 *
 * <p>It's method must be implemented by specific implementations depending on DB and ORM used.
 */
public interface NodeRepository {

  /**
   * Allows to retrieve a {@link Node} from the database.
   *
   * <p>First it checks if the {@link Node} is on the database and then it returns a {@link Node}.
   *
   * @param nodeId is a {@link String} representing the id of the node to retrieve.
   * @return an {@link Optional<Node>} containing the {@link Node} requested.
   */
  Optional<Node> getNode(String nodeId);

  /** A version number handed out to a single save, with the reservation time. */
  record VersionSlot(int version, long reservedAt) {}

  /**
   * Hands out the next version number of a file. Runs in the caller's transaction (or its own): one
   * atomic update, so concurrent callers on any instance get distinct numbers and a number is never
   * handed out twice; the reservation time comes from the database clock and is strictly greater
   * than every previous one of the node.
   *
   * @return empty when the node does not exist
   */
  Optional<VersionSlot> reserveNextVersion(String nodeId);

  /**
   * Same clock as {@link #reserveNextVersion} without a new number (overwrite of an existing
   * version): the slot carries the highest number handed out so far and the new time. Requires the
   * caller's transaction, which then holds the node row until it ends.
   */
  Optional<VersionSlot> reserveTimestamp(String nodeId);

  /** As {@link #reserveTimestamp(String)}, never earlier than {@code notBefore}. */
  Optional<VersionSlot> reserveTimestamp(String nodeId, long notBefore);

  /**
   * Makes {@code version} the current version unless a newer one already is.
   *
   * @return false when a newer version is current (or the node does not exist)
   */
  boolean moveCurrentVersion(String nodeId, int version, long updatedAt);

  /** As {@link #moveCurrentVersion(String, int, long)}, also setting size and last editor. */
  boolean moveCurrentVersion(
      String nodeId, int version, long updatedAt, long size, String editorId);

  /**
   * Allows to retrieve a list of {@link Node}s from the database filter by chosen criteria.
   *
   * @param userId is a {@link String} representing the user for which we'll limit the visibility of
   *     the nodes
   * @param sort is an {@link Optional<NodeSort>} used for ordering the nodes
   * @param flagged is an {@link Optional<Boolean>} to search only nodes with or without flag
   * @param folderId is an {@link Optional<String>} to search only nodes on the subtree of that
   *     folder
   * @param cascade is a {@link Optional<Boolean>} to manage search behaviour on folder, if true it
   *     will search on the whole subtree, if false it will search only direct children of the
   *     folder
   * @param sharedWithMe is an {@link Optional<Boolean>} to search only nodes that have been shared
   *     with me
   * @param sharedByMe is an {@link Optional<Boolean>} to search only nodes I own that are shared
   * @param limit is an {@link Optional<Integer>} used to limit the number of nodes returned
   * @param optNodeType is an {@link Optional<NodeType>} to search only nodes having that type
   * @param optOwnerId is an {@link Optional<String>} to search only nodes owned by that user
   * @param pageToken is an {@link Optional<Boolean>} to search for the next page of a previous find
   *     via a given pageToken
   * @param keywords is a {@link List<String>} to search for specific keywords in the name or
   *     description of the node
   * @return the list of found {@link Node}s.
   */
  ImmutablePair<List<Node>, String> findNodes(
      String userId,
      Optional<NodeSort> sort,
      Optional<Boolean> flagged,
      Optional<String> folderId,
      Optional<Boolean> cascade,
      Optional<Boolean> sharedWithMe,
      Optional<Boolean> sharedByMe,
      Optional<Boolean> directShare,
      Optional<Integer> limit,
      Optional<NodeType> optNodeType,
      Optional<String> optOwnerId,
      List<String> keywords,
      Optional<String> pageToken);

  String createPageToken(
      Node node,
      Integer limit,
      Optional<NodeSort> sort,
      Optional<Boolean> flagged,
      Optional<String> folderId,
      Optional<Boolean> cascade,
      Optional<Boolean> sharedWithMe,
      Optional<Boolean> sharedByMe,
      Optional<Boolean> directShare,
      Optional<NodeType> optNodeType,
      Optional<String> optOwnerId,
      List<String> keywords)
      throws JsonProcessingException;

  /**
   * Allows to retrieve a list of {@link Node}s from the database filter by chosen criteria.
   *
   * @param folderId is an {@link Optional<String>} to search only nodes on the subtree of that
   *     folder
   * @param limit is an {@link Integer} used to limit the number of nodes returned (It can be null).
   * @param pageToken is an {@link String} representing a token necessary to search for the next
   *     page (it can be null).
   * @return an {@link ImmutablePair} containing a {@link List} of found {@link Node}s and a {@link
   *     String} representing the page token to fetch the next page. The list could be empty if
   *     there aren't nodes found and the page token could be null if there isn't a next page.
   */
  ImmutablePair<List<Node>, String> publicFindNodes(
      String folderId, @Nullable Integer limit, @Nullable String pageToken);

  /**
   * Allows to retrieve the list of {@link Node}s from the database.
   *
   * <p>The retrieved list can be sorted using one or more {@link NodeSort}.
   *
   * @param nodeIds is a {@link List<String>} representing the ids of the nodes to retrieve
   * @param sort is the list of {@link NodeSort} to use for ordering the nodes
   * @return a {@link Stream<Node>} containing the requested nodes
   */
  Stream<Node> getNodes(List<String> nodeIds, Optional<NodeSort> sort);

  /**
   * Allows to retrieve the list of ids relative to the children of a specific {@link Node}.
   *
   * <p>The retrieved list can be sorted using one or more {@link NodeSort}.
   *
   * @param nodeId is a {@link String} representing the id of the node
   * @param sort is a {@link NodeSort} to use for ordering the children ids
   * @param userId is a {@link Optional<String>} used to filter only owner nodes on root folder
   * @param showMarked if false, the only ids retrieved are those associated with children that are
   *     not marked for deletion
   * @return a {@link List<String>} containing the requested children ids.
   */
  List<String> getChildrenIds(
      String nodeId, Optional<NodeSort> sort, Optional<String> userId, boolean showMarked);

  /**
   * Creates a new {@link Node} and, after saving it in the database, it returns the {@link Node}
   * just created.
   *
   * <p>This method considers the parameters in input already valid so it does not do any kind of
   * control on them.
   *
   * @param nodeId is a {@link String} representing the id of the {@link Node}
   * @param creatorId is a {@link String} of the user is that created the node
   * @param ownerId is a {@link String} of the user that own the node
   * @param parentId is a {@link String} representing the id of the parent node
   * @param name is a {@link String} of the name of the node
   * @param description is a {@link String} of the description of the node
   * @param type is a {@link NodeType} representing the type of the node
   * @return a {@link Node} just created and saved in the database.
   */
  Node createNewNode(
      String nodeId,
      String creatorId,
      String ownerId,
      String parentId,
      String name,
      String description,
      NodeType type,
      String ancestorIds,
      Long size);

  /**
   * Changes the flag custom attribute for a {@link Node}.
   *
   * <p>if the {@link NodeCustomAttributes} does not exist, then the method creates the custom
   * attributes on the database for the {@link Node} and the user .
   *
   * @param nodeId is a {@link String} representing the id of the node to flag
   * @param userId is a {@link String} representing the id of the user for which we have to flag the
   *     node
   * @param flag is a boolean representing the flag value
   */
  void flagForUser(String nodeId, String userId, boolean flag);

  /**
   * Gets the detail of a trashed node
   *
   * @param nodeId is a {@link String} representing the id of the trashed node
   * @return the {@link Optional<TrashedNode>} if the node has been directly trashed
   */
  Optional<TrashedNode> getTrashedNode(String nodeId);

  /** Which of the nodes have a trash row, read from the database and not from the session cache. */
  List<String> getTrashedNodeIds(List<String> nodeIds);

  List<String> getTrashedNodeIdsByOldParent(String oldParentId);

  /**
   * Trashes a node putting it into the TRASHED table.
   *
   * @param nodeId is a {@link String} representing the id of the node to trash
   * @param parentId is a {@link String} representing the id of the old parent of the trashed node
   */
  void trashNode(String nodeId, String parentId);

  /**
   * Untrashes a node putting it into its original position if it still exists. Otherwise it will
   * put it in the LOCAL_ROOT.
   *
   * @param nodeId is a {@link String} representing the id of the node to trash
   */
  void restoreNode(String nodeId);

  /**
   * Moves a node to a destination folder only if its parent is still the expected one, with one
   * conditional statement. The managed copy of the node is refreshed.
   *
   * @param nodeId is a {@link String} representing the id of the node to move
   * @param expectedParentId is a {@link String} representing the parent the node had when it was
   *     read
   * @param destinationFolder is a {@link Node} representing the destination folder
   * @param expectedName is a {@link String} representing the name the node had when it was read;
   *     the name is written only if it is still this one
   * @param name is a {@link String} representing the name the node gets in the destination
   * @return true if the node was moved, false if its parent had changed (trashed or moved
   *     meanwhile)
   */
  boolean moveNodeIfParent(
      String nodeId,
      String expectedParentId,
      Node destinationFolder,
      String expectedName,
      String name);

  /**
   * Moves a node under the trash root only if its parent is still the expected one, with one
   * conditional statement. The {@code trashed} row is not written, see {@link #trashNode}.
   *
   * @param nodeId is a {@link String} representing the id of the node to trash
   * @param expectedParentId is a {@link String} representing the parent the node had when it was
   *     read
   * @return true if the node was moved to the trash, false if its parent had changed (trashed or
   *     moved meanwhile)
   */
  boolean trashNodeIfParent(String nodeId, String expectedParentId);

  /**
   * Rewrites the {@code ancestor_ids} and the update timestamp of every descendant of a folder, at
   * any depth and including the children marked for deletion, in one single database statement.
   *
   * <p>The ancestors of the direct children are computed from the given in-memory folder, which may
   * hold changes not yet flushed. Managed descendants are refreshed to reflect the new state.
   *
   * @param parent is a {@link Node} representing the folder whose subtree must be rewritten.
   * @return an integer representing the number of rewritten descendants.
   */
  int rewriteDescendantAncestors(Node parent);

  /**
   * Updates a {@link Node} on database.
   *
   * @param node is the {@link Node} to update
   * @return the update node
   */
  Node updateNode(Node node);

  /**
   * Deletes the roots and all their descendants in the caller's transaction with a constant number
   * of statements. Every revision of the deleted files gets a tombstone under the owner of its
   * node, the shares of the nodes trashed from a deleted folder are removed (the nodes stay), and
   * the rows that reference the deleted nodes are removed with them. A descendant that a concurrent
   * writer moved out of the subtrees meanwhile is kept, with its blobs. Flushes first and then
   * clears the persistence context, so the caller must end its transaction right after the call.
   *
   * @param rootIds the ids of the roots of the subtrees to delete.
   * @return the blob keys of the tombstoned revisions by owner, to delete after the commit.
   */
  Map<String, List<BlobKey>> deleteSubtrees(Collection<String> rootIds);

  /** The ids of the non-folder nodes of the subtree of the root, the root included. */
  List<String> getFileIdsInSubtree(String rootId);

  /** The ids, among the given ones, of the nodes that have the top as an ancestor. */
  List<String> filterIdsUnderAncestor(String topId, Collection<String> nodeIds);

  /**
   * The ids of the top-most nodes owned by the user: the non-root nodes whose parent is not owned
   * by the user. Every other node of the user is a descendant of one of them.
   */
  List<String> getTopMostIdsByOwner(String ownerId);

  /**
   * Returns the nodes directly under the trash root that were trashed before the given timestamp.
   *
   * @return the top trashed nodes, whose subtrees are purged together with them.
   */
  List<Node> getTrashedTopNodes(long retentionTimestamp);

  /**
   * Returns a {@link List} containing all the root folders.
   *
   * @return the {@link List} of all the root folders.
   */
  List<Node> getRootsList();

  /**
   * Utility method to find check if a node with a certain name is already present inside a folder
   *
   * @param nodeName the name of the node to search
   * @param folderId the folder where to search
   * @return an {@link Optional<Node>} with the node if it was found or empty
   */
  Optional<Node> getNodeByName(String nodeName, String folderId, String nodeOwner);

  /**
   * Sets the hidden flag to the given absolute value on every node owned by ownerId. Idempotent.
   * Being a bulk update it flushes and then clears the persistence context, detaching every managed
   * entity of the current transaction.
   *
   * @param ownerId is the owner whose nodes are updated.
   * @param hidden is the value to set.
   * @return the number of nodes whose flag changed.
   */
  int setHiddenForOwner(String ownerId, boolean hidden);

  /*
  Calculates the absolute size of a folder by performing a sum of the sizes of all files that have that folder
  as an ancestor.
   */
  Optional<Long> calculateAbsoluteFolderSize(String folderId);

  /*
  Listen, I'm not proud of this one.
  This abomination of raw SQL calculates the size of a folder relative to a certain user.
  This is necessary when a user has permission to see only some files inside a folder, and we need to know
  what the size will be to him. That means that a folder has an absolute size and a relative size to each user it has
  been shared with. This implies, of course, that if a user is the owner of the folder, absolute size will be equal to
  that user's relative size.
  It works by running a recursive query that explores the hierarchy by the nodes' folder_id (parent folder), checking
  if every node is visible to the requested user (checks hidden node, ownership, permissions).
  This has been necessary because there exists a particular case where, in a hierarchy like folderA(folderB(fileC))), an
  user could have direct shares on folder A and file C but not folder B: this means that even if fileC has folder A as
  an ancestor, and even if file C is visible by the requested user, the size of folder A should not include the size of
  file C, since the user will not actually see C inside A since they can't see B.
   */
  Optional<Long> calculateRelativeFolderSize(String folderId, String userId);

  /** Number of nodes of a type, either all trashed (top node or descendant) or all not trashed. */
  record NodeCount(NodeType type, boolean trashed, long count) {}

  /**
   * Counts the nodes by type and trashed state in a single query, {@link NodeType#ROOT} excluded;
   * hidden nodes (closed accounts) are included and a type with no node is absent.
   */
  List<NodeCount> countByTypeAndState();

  /**
   * Counts the distinct owners of at least one visible file: not hidden (closed accounts) and not
   * in the trash, either as a trashed top node or as a descendant of one.
   */
  long countFileOwners();
}
