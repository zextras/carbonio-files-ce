// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.files.dal.dao.ebean.ACL;
import com.zextras.carbonio.files.dal.dao.ebean.ACL.SharePermission;
import com.zextras.carbonio.files.dal.dao.ebean.CollaborationLink;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.dao.ebean.Share;
import com.zextras.carbonio.files.dal.repositories.interfaces.CollaborationLinkRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.ShareRepository;
import com.zextras.carbonio.files.graphql.support.ShareCascadeHelper;
import com.zextras.carbonio.files.rest.services.CollaborationLinkService.InvitationResult;
import java.sql.SQLException;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CollaborationLinkServiceTest {

  private static final String NODE_ID = "node-id";
  private static final String REQUESTER = "requester";
  private static final ACL READ = ACL.decode(SharePermission.READ_ONLY);
  private static final ACL WRITE = ACL.decode(SharePermission.READ_AND_WRITE);

  private ShareRepository shareRepository;
  private CollaborationLinkService service;

  @BeforeEach
  void setUp() {
    CollaborationLinkRepository links = mock(CollaborationLinkRepository.class);
    NodeRepository nodes = mock(NodeRepository.class);
    shareRepository = mock(ShareRepository.class);

    CollaborationLink link = mock(CollaborationLink.class);
    when(link.getNodeId()).thenReturn(NODE_ID);
    when(link.getPermissions()).thenReturn(SharePermission.READ_ONLY);
    when(links.getLinkByInvitationId("invitation")).thenReturn(Optional.of(link));

    Node node = mock(Node.class);
    when(node.getId()).thenReturn(NODE_ID);
    when(node.getOwnerId()).thenReturn("owner");
    when(node.getNodeType()).thenReturn(NodeType.FOLDER);
    when(nodes.getNode(NODE_ID)).thenReturn(Optional.of(node));

    service =
        new CollaborationLinkService(
            links, nodes, shareRepository, mock(ShareCascadeHelper.class));
  }

  private Share existingShare(boolean direct, ACL permissions) {
    Share share = mock(Share.class);
    when(share.isDirect()).thenReturn(direct);
    when(share.getPermissions()).thenReturn(permissions);
    when(shareRepository.getShare(NODE_ID, REQUESTER)).thenReturn(Optional.of(share));
    return share;
  }

  private InvitationResult click() {
    return service.createShareByInvitationId("invitation", REQUESTER).get();
  }

  @Test
  void aClickWithoutAnyShareIsCounted() {
    when(shareRepository.getShare(NODE_ID, REQUESTER)).thenReturn(Optional.empty());

    assertThat(click().shareGranted()).isTrue();
  }

  @Test
  void aClickThatMakesAnInheritedShareDirectIsCounted() {
    existingShare(false, READ);

    assertThat(click().shareGranted()).isTrue();
  }

  @Test
  void aClickThatChangesThePermissionsOfADirectShareIsCounted() {
    existingShare(true, WRITE);

    assertThat(click().shareGranted()).isTrue();
  }

  @Test
  void aClickOnADirectShareWithTheSameAclIsNotCounted() {
    existingShare(true, READ);

    assertThat(click().shareGranted()).isFalse();
  }

  @Test
  void aConcurrentClickLosingTheInsertRaceIsNotCounted() {
    when(shareRepository.getShare(NODE_ID, REQUESTER)).thenReturn(Optional.empty());
    when(shareRepository.upsertShare(any(), any(), any(), any(), any(), any()))
        .thenThrow(new RuntimeException(new SQLException("duplicate", "23505")));

    assertThat(click().shareGranted()).isFalse();
  }

  @Test
  void aClickOfTheOwnerIsNotCounted() {
    assertThat(service.createShareByInvitationId("invitation", "owner").get().shareGranted())
        .isFalse();
  }
}
