// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.resources;

import com.zextras.carbonio.files.config.SharingPolicy;
import com.zextras.carbonio.files.dal.dao.UserId;
import com.zextras.carbonio.files.dal.dao.UserInfo;
import com.zextras.carbonio.files.dal.dao.UserMyself;
import com.zextras.carbonio.files.dal.dao.ebean.ACL;
import com.zextras.carbonio.files.dal.dao.ebean.FileVersion;
import com.zextras.carbonio.files.dal.dao.ebean.Link;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.UserRepository;
import com.zextras.carbonio.files.graphql.support.LinkCreationHelper;
import com.zextras.carbonio.files.graphql.support.NodeCreationHelper;
import com.zextras.carbonio.files.rest.types.internal.CreateFolderRequest;
import com.zextras.carbonio.files.rest.types.internal.CreatePublicLinkRequest;
import com.zextras.carbonio.files.rest.types.internal.DeleteAllRequest;
import com.zextras.carbonio.files.rest.types.internal.DeleteAllResponse;
import com.zextras.carbonio.files.rest.types.internal.InternalNodeDto;
import com.zextras.carbonio.files.rest.types.internal.InternalNodeIdDto;
import com.zextras.carbonio.files.rest.types.internal.OwnerDto;
import com.zextras.carbonio.files.rest.types.internal.ParentDto;
import com.zextras.carbonio.files.rest.types.internal.PermissionsDto;
import com.zextras.carbonio.files.rest.types.internal.PublicLinkDto;
import com.zextras.carbonio.files.rest.types.internal.SharingPolicyErrorDto;
import com.zextras.carbonio.files.utilities.PermissionsChecker;
import io.smallrye.common.annotation.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import java.util.Optional;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.jboss.resteasy.reactive.RestResponse;

/**
 * Trusted-caller JSON REST surface of carbonio-files: {@code /internal/**}, the sole trusted-caller
 * entry point after the WIP gRPC surface (formerly {@code FilesGrpcService}) was retired in favor
 * of this REST-only design. Every endpoint carries the acting {@code userId} explicitly (path for
 * {@code GET}, body for {@code POST}/{@code DELETE}): the caller is assumed already authenticated —
 * mesh mTLS/intentions restrict who may reach {@code /internal/**}, so NO cookie/token auth filter
 * runs here — but the given user's node ACLs are still enforced (via {@link PermissionsChecker},
 * reached through the reused business beans), exactly as the cookie-authenticated REST/GraphQL
 * paths do.
 *
 * <p>Every endpoint delegates to the same beans the REST resources and the GraphQL DataFetchers use
 * — no business logic is duplicated here:
 *
 * <ul>
 *   <li>{@code GET /internal/accounts/{userId}/nodes/{nodeId}[?version=N]} → {@link
 *       NodeRepository#getNode} + {@link PermissionsChecker#getPermissions}, assembled into an
 *       {@link InternalNodeDto}. The optional {@code version} query parameter selects a historical
 *       file version's metadata (size/updatedAt/mimeType); when omitted the current version is
 *       returned, replicating the retired GraphQL {@code getNode(node_id, version)} query.
 *   <li>{@code POST /internal/folders} → {@link NodeCreationHelper#createFolder} (the extracted
 *       core of the code-first {@code createFolder} mutation).
 *   <li>{@code POST /internal/links} → {@link LinkCreationHelper#createPublicLink} + {@link
 *       LinkCreationHelper#buildPublicLinkUrl}, mirroring {@code
 *       FilesGrpcService#createPublicLink}.
 *   <li>{@code DELETE /internal/nodes} → {@link NodeCreationHelper#deleteAllNodesAndBlobsForUser}.
 * </ul>
 */
@Path("/internal")
@Produces(MediaType.APPLICATION_JSON)
@ApplicationScoped
public class InternalNodeResource {

  private final NodeRepository nodeRepository;
  private final UserRepository userRepository;
  private final PermissionsChecker permissionsChecker;
  private final NodeCreationHelper nodeCreationHelper;
  private final LinkCreationHelper linkCreationHelper;

  @Inject
  public InternalNodeResource(
      NodeRepository nodeRepository,
      UserRepository userRepository,
      PermissionsChecker permissionsChecker,
      NodeCreationHelper nodeCreationHelper,
      LinkCreationHelper linkCreationHelper) {
    this.nodeRepository = nodeRepository;
    this.userRepository = userRepository;
    this.permissionsChecker = permissionsChecker;
    this.nodeCreationHelper = nodeCreationHelper;
    this.linkCreationHelper = linkCreationHelper;
  }

  // -------------------------------------------------------------------------------------- getNode

  @GET
  @Path("/accounts/{userId}/nodes/{nodeId}")
  @Blocking
  @APIResponses({
    @APIResponse(responseCode = "200", description = "Success"),
    @APIResponse(
        responseCode = "403",
        description = "User not allowed (inactive, guest or feature disabled)"),
    @APIResponse(
        responseCode = "404",
        description = "Node, link or version not found or not accessible")
  })
  public RestResponse<InternalNodeDto> getNode(
      @PathParam("userId") String userId,
      @PathParam("nodeId") String nodeId,
      @QueryParam("version") @Parameter(required = false) Integer version) {
    Optional<Node> optNode = nodeRepository.getNode(nodeId);
    if (optNode.isEmpty()) {
      return RestResponse.status(Status.NOT_FOUND);
    }

    ACL permissions = permissionsChecker.getPermissions(nodeId, userId);
    if (!permissions.canRead()) {
      return RestResponse.status(Status.FORBIDDEN);
    }

    Node node = optNode.get();
    Optional<FileVersion> optFileVersion = Optional.empty();

    if (node.getNodeType() != NodeType.FOLDER && node.getNodeType() != NodeType.ROOT) {
      int resolvedVersion = version != null ? version : node.getCurrentVersion();
      optFileVersion =
          node.getFileVersions().stream()
              .filter(fileVersion -> fileVersion.getVersion() == resolvedVersion)
              .findFirst();

      // An explicitly-requested missing version is a 404 (mirrors the GraphQL getNode
      // fileVersionNotFound); an omitted version keeps today's tolerant current-version resolution.
      if (version != null && optFileVersion.isEmpty()) {
        return RestResponse.status(Status.NOT_FOUND);
      }
    }

    return RestResponse.ok(toInternalNodeDto(node, optFileVersion, permissions));
  }

  /**
   * Assembles the {@link InternalNodeDto} for a node the requester can read. Mirrors the relevant
   * slice of {@code NodeDataFetcher#convertNodeToDataFetcherResult}: core fields come from {@link
   * Node}, but for a file the {@code mimeType}/{@code size}/{@code version}/{@code updatedAt}
   * quadruplet is resolved from the already-selected {@link FileVersion} ({@code optFileVersion} —
   * the requested version, or the current one when none was requested) and — CRITICALLY — {@code
   * updatedAt} is the FILE VERSION's timestamp, not the node's, replicating the GraphQL map's
   * silent same-key override (see the class javadoc of {@link InternalNodeDto}).
   */
  private InternalNodeDto toInternalNodeDto(
      Node node, Optional<FileVersion> optFileVersion, ACL permissions) {
    String extension = null;
    String mimeType = null;
    Long size = null;
    Integer version = null;
    long updatedAt = node.getUpdatedAt();

    if (node.getNodeType() != NodeType.FOLDER && node.getNodeType() != NodeType.ROOT) {
      extension = node.getExtension().orElse(null);

      if (optFileVersion.isPresent()) {
        FileVersion fileVersion = optFileVersion.get();
        mimeType = fileVersion.getMimeType();
        size = fileVersion.getSize();
        version = fileVersion.getVersion();
        updatedAt = fileVersion.getUpdatedAt();
      }
    }

    OwnerDto owner = new OwnerDto(node.getOwnerId());
    ParentDto parent = node.getParentId().map(ParentDto::new).orElse(null);
    PermissionsDto permissionsDto = new PermissionsDto(permissions.canWrite());

    return new InternalNodeDto(
        node.getId(),
        node.getName(),
        extension,
        mimeType,
        size,
        version,
        updatedAt,
        owner,
        parent,
        permissionsDto);
  }

  // ------------------------------------------------------------------------------------
  // createFolder

  @POST
  @Path("/folders")
  @Consumes(MediaType.APPLICATION_JSON)
  @Blocking
  @Transactional
  @APIResponses({
    @APIResponse(responseCode = "200", description = "Success"),
    @APIResponse(responseCode = "400", description = "Missing or malformed input"),
    @APIResponse(
        responseCode = "403",
        description = "User not allowed (inactive, guest or feature disabled)"),
    @APIResponse(
        responseCode = "404",
        description = "Node, link or version not found or not accessible")
  })
  public RestResponse<InternalNodeIdDto> createFolder(CreateFolderRequest request) {
    try {
      Node createdFolder =
          nodeCreationHelper.createFolder(
              request.userId(),
              request.destinationId(),
              request.name(),
              trustedRequester(request.userId()));
      return RestResponse.ok(new InternalNodeIdDto(createdFolder.getId()));
    } catch (NodeCreationHelper.NodeAccessException e) {
      return RestResponse.status(Status.FORBIDDEN);
    } catch (NodeCreationHelper.NodeNotFoundException e) {
      return RestResponse.status(Status.NOT_FOUND);
    }
  }

  // --------------------------------------------------------------------------------
  // createPublicLink

  /**
   * Mirrors {@code FilesGrpcService#createPublicLink} exactly: the requester's domain is resolved
   * the same trusted-caller way (a direct {@link UserRepository#getUserById} call, cookie ignored),
   * then {@link LinkCreationHelper#createPublicLink} + {@link
   * LinkCreationHelper#buildPublicLinkUrl} build the link, identically to the gRPC RPC.
   */
  @POST
  @Path("/links")
  @Consumes(MediaType.APPLICATION_JSON)
  @Blocking
  @APIResponses({
    @APIResponse(responseCode = "200", description = "Success"),
    @APIResponse(responseCode = "400", description = "Missing or malformed input"),
    @APIResponse(
        responseCode = "403",
        description =
            "The user cannot share the node, or public links are disabled for the user by the"
                + " sharing policy (body {code: SHARING_TYPE_DISABLED, sharingType:"
                + " PUBLIC_LINKS})"),
    @APIResponse(
        responseCode = "404",
        description = "Node, link or version not found or not accessible"),
    @APIResponse(responseCode = "429", description = "Public link limit reached")
  })
  public RestResponse<PublicLinkDto> createPublicLink(CreatePublicLinkRequest request) {
    String userId = request.userId();
    String nodeId = request.nodeId();

    Optional<UserInfo> requester = userRepository.getUserById(null, userId);
    if (requester.isEmpty()) {
      return RestResponse.status(Status.NOT_FOUND);
    }

    Optional<Node> node = nodeRepository.getNode(nodeId);
    if (node.isEmpty()) {
      return RestResponse.status(Status.NOT_FOUND);
    }

    try {
      Link link =
          linkCreationHelper.createPublicLink(
              SharingPolicy.scopeOf(requester.get()),
              userId,
              nodeId,
              Optional.empty(),
              Optional.empty(),
              Optional.empty());

      String url =
          linkCreationHelper.buildPublicLinkUrl(
              link, requester.get().getDomain(), node.get().getNodeType().equals(NodeType.FOLDER));

      return RestResponse.ok(new PublicLinkDto(url));
    } catch (LinkCreationHelper.LinkLimitReachedException e) {
      return RestResponse.status(Status.TOO_MANY_REQUESTS);
    } catch (LinkCreationHelper.NodeAccessException e) {
      return RestResponse.status(Status.FORBIDDEN);
    } catch (LinkCreationHelper.PublicLinksDisabledException e) {
      throw new WebApplicationException(
          Response.status(Status.FORBIDDEN)
              .type(MediaType.APPLICATION_JSON)
              .entity(new SharingPolicyErrorDto("SHARING_TYPE_DISABLED", "PUBLIC_LINKS"))
              .build());
    }
  }

  // ---------------------------------------------------------------------------
  // deleteAllNodesAndBlobs

  @DELETE
  @Path("/nodes")
  @Consumes(MediaType.APPLICATION_JSON)
  @Blocking
  @APIResponses({
    @APIResponse(responseCode = "200", description = "Success"),
    @APIResponse(responseCode = "400", description = "Missing or malformed request body")
  })
  public RestResponse<DeleteAllResponse> deleteAllNodesAndBlobs(DeleteAllRequest request) {
    nodeCreationHelper.deleteAllNodesAndBlobsForUser(request.userId());
    return RestResponse.ok(new DeleteAllResponse(true));
  }

  // --------------------------------------------------------------------------------------- helpers

  /**
   * Builds a minimal {@link UserMyself} carrying only the acting user's id. Copied from {@code
   * FilesGrpcService#trustedRequester} (kept private/self-contained here rather than shared, per
   * the small size of the helper): the reused folder-creation path only reads {@code
   * requester.getId().getUserId()} (for the added-node notification's "who did this" attribution),
   * so nothing else needs resolving.
   */
  private static UserMyself trustedRequester(String userId) {
    UserMyself user = new UserMyself();
    user.setId(new UserId(userId));
    return user;
  }
}
