// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.common.net.MediaType;
import com.zextras.carbonio.files.dal.dao.UserMyself;
import com.zextras.carbonio.files.dal.dao.ebean.ACL;
import com.zextras.carbonio.files.dal.dao.ebean.ACL.SharePermission;
import com.zextras.carbonio.files.dal.dao.ebean.FileVersion;
import com.zextras.carbonio.files.dal.dao.ebean.Node;
import com.zextras.carbonio.files.dal.dao.ebean.NodeType;
import com.zextras.carbonio.files.dal.repositories.interfaces.FileVersionRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository;
import com.zextras.carbonio.files.dal.repositories.interfaces.NodeRepository.VersionSlot;
import com.zextras.carbonio.files.metrics.FilesCounters;
import com.zextras.carbonio.files.metrics.FilesCounters.UploadSource;
import com.zextras.carbonio.files.rest.services.OverwriteLeases.Lease;
import com.zextras.carbonio.files.utilities.MimeTypeUtils;
import com.zextras.carbonio.files.utilities.PermissionsChecker;
import com.zextras.filestore.api.Filestore;
import com.zextras.filestore.api.UploadResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.narayana.jta.TransactionRunnerOptions;
import jakarta.enterprise.inject.Instance;
import java.io.ByteArrayInputStream;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

class BlobServiceOverwriteMetricsTest {

  private static final String NODE_ID = "11111111-1111-1111-1111-111111111111";
  private static final String OWNER_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final Lease LEASE = new Lease(NODE_ID, 3, "token", 5000L);

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final OverwriteLeases overwriteLeases = mock(OverwriteLeases.class);
  private final NodeRepository nodeRepository = mock(NodeRepository.class);
  private final FileVersionRepository fileVersionRepository = mock(FileVersionRepository.class);
  private final BlobLifecycle blobLifecycle = mock(BlobLifecycle.class);
  private final UserMyself requester = mock(UserMyself.class, Mockito.RETURNS_DEEP_STUBS);
  private MockedStatic<QuarkusTransaction> transactions;
  private BlobService blobService;

  @BeforeEach
  void setUp() throws Exception {
    TransactionRunnerOptions runOptions = mock(TransactionRunnerOptions.class);
    when(runOptions.call(any()))
        .thenAnswer(invocation -> invocation.<Callable<?>>getArgument(0).call());
    transactions = Mockito.mockStatic(QuarkusTransaction.class);
    transactions.when(QuarkusTransaction::requiringNew).thenReturn(runOptions);

    when(requester.getId().getUserId()).thenReturn(OWNER_ID);
    PermissionsChecker permissionsChecker = mock(PermissionsChecker.class);
    when(permissionsChecker.getPermissions(NODE_ID, OWNER_ID))
        .thenReturn(ACL.decode(SharePermission.READ_AND_WRITE));
    Node node = mock(Node.class);
    when(node.getOwnerId()).thenReturn(OWNER_ID);
    when(node.getNodeType()).thenReturn(NodeType.TEXT);
    when(nodeRepository.getNode(NODE_ID)).thenReturn(Optional.of(node));
    when(nodeRepository.reserveTimestamp(NODE_ID))
        .thenReturn(Optional.of(new VersionSlot(3, 5000L)));
    MimeTypeUtils mimeTypeUtils = mock(MimeTypeUtils.class);
    when(mimeTypeUtils.detectMimeTypeFromFilename(anyString(), anyString()))
        .thenReturn(MediaType.PLAIN_TEXT_UTF_8);
    UploadResponse uploadResponse = mock(UploadResponse.class);
    when(uploadResponse.getSize()).thenReturn(42L);
    Filestore fileStore = mock(Filestore.class);
    when(fileStore.uploadPut(any(), any(), anyLong())).thenReturn(uploadResponse);
    when(blobLifecycle.exists(anyString(), anyInt(), anyString())).thenReturn(true);
    when(overwriteLeases.take(NODE_ID)).thenReturn(Optional.of(LEASE));
    FileVersion replaced = mock(FileVersion.class, RETURNS_SELF);
    when(replaced.getUpdatedAt()).thenReturn(4000L);
    when(replaced.getClonedFromVersion()).thenReturn(Optional.empty());
    when(fileVersionRepository.getFileVersion(NODE_ID, 3)).thenReturn(Optional.of(replaced));
    when(fileVersionRepository.createFileVersionAt(
            anyString(), anyString(), anyInt(), anyString(), anyLong(), any(), anyLong()))
        .thenReturn(Optional.of(mock(FileVersion.class, RETURNS_SELF)));

    @SuppressWarnings("unchecked")
    Instance<UploadCompletionListener> listeners = mock(Instance.class);
    blobService =
        new BlobService(
            nodeRepository,
            null,
            fileVersionRepository,
            null,
            null,
            permissionsChecker,
            mimeTypeUtils,
            fileStore,
            null,
            new FilesCounters(registry),
            mock(QuotaChecker.class),
            listeners,
            null,
            null,
            overwriteLeases,
            blobLifecycle);
  }

  @AfterEach
  void tearDown() {
    transactions.close();
  }

  private double overwriteUploads() {
    return registry
        .get("carbonio.files.uploads")
        .tags("kind", "overwrite", "source", "user")
        .counter()
        .count();
  }

  private double overwriteBytes() {
    return registry
        .get("carbonio.files.uploaded")
        .tags("kind", "overwrite", "source", "user")
        .counter()
        .count();
  }

  private Optional<Integer> overwrite() {
    return blobService.uploadFileVersion(
        requester,
        new ByteArrayInputStream(new byte[42]),
        42,
        NODE_ID,
        "file.txt",
        true,
        UploadSource.USER);
  }

  @Test
  void givenAnOverwriteWhoseLeaseWasLostTheUploadShouldNotBeCounted() {
    when(overwriteLeases.confirm(LEASE)).thenReturn(false);

    assertThat(overwrite()).contains(3);

    assertThat(overwriteUploads()).isZero();
    assertThat(overwriteBytes()).isZero();
  }

  @Test
  void givenAnOverwriteWhoseLeaseIsConfirmedTheUploadShouldBeCountedOnce() {
    when(overwriteLeases.confirm(LEASE)).thenReturn(true);

    assertThat(overwrite()).contains(3);

    assertThat(overwriteUploads()).isEqualTo(1);
    assertThat(overwriteBytes()).isEqualTo(42);
    assertThat(
            registry
                .get("carbonio.files.uploads")
                .tags("kind", "version", "source", "user")
                .counter()
                .count())
        .isZero();
  }
}
