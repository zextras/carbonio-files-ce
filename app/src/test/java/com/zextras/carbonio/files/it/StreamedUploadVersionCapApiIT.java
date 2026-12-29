// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.it;

import static com.zextras.carbonio.files.it.StreamedUploadApiIT.CONTENT;
import static com.zextras.carbonio.files.it.StreamedUploadApiIT.finishUpload;
import static com.zextras.carbonio.files.it.StreamedUploadApiIT.leasedVersion;
import static com.zextras.carbonio.files.it.StreamedUploadApiIT.nodeColumn;
import static com.zextras.carbonio.files.it.StreamedUploadApiIT.startUploadVersion;

import com.zextras.carbonio.files.AppConfigTestResource;
import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.it.support.AbstractFilesIT;
import io.quarkus.test.common.ResourceArg;
import io.quarkus.test.common.TestResourceScope;
import io.quarkus.test.common.WithTestResource;
import java.net.Socket;
import java.util.List;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** {@link StreamedUploadApiIT} scenarios that need the version cap lowered to 2. */
@WithTestResource(
    value = AppConfigTestResource.class,
    initArgs = @ResourceArg(name = "max-number-of-versions", value = "2"),
    scope = TestResourceScope.RESTRICTED_TO_CLASS)
class StreamedUploadVersionCapApiIT extends AbstractFilesIT {

  private static final String REQUESTER_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final String REQUESTER_COOKIE = "ZM_AUTH_TOKEN=fake-token";

  @BeforeAll
  static void registerUsers() {
    FilesStackTestResource.getUserManagementService().registerToken("fake-token", REQUESTER_ID);
  }

  @Test
  void givenTwoSavesStreamingAtTheVersionCapThenBothSucceedAndEachTrimsOneVersion()
      throws Exception {
    String nodeId = seedFile("capped.txt", LOCAL_ROOT, CONTENT, REQUESTER_COOKIE);
    seedVersion(nodeId, CONTENT, "capped.txt", REQUESTER_COOKIE);

    try (Socket first = startUploadVersion(nodeId, false)) {
      eventually("version 3 reserved", () -> pendingReservations(nodeId).equals(List.of(3)));
      try (Socket second = startUploadVersion(nodeId, false)) {
        eventually("version 4 reserved", () -> pendingReservations(nodeId).equals(List.of(3, 4)));
        Assertions.assertThat(finishUpload(first)).startsWith("HTTP/1.1 200");
        Assertions.assertThat(finishUpload(second)).startsWith("HTTP/1.1 200");
      }
    }

    Assertions.assertThat(versionRows(nodeId)).containsExactly(3, 4);
    Assertions.assertThat(nodeColumn(nodeId, "current_version")).isEqualTo("4");
  }

  @Test
  void givenTheOverwrittenVersionIsTrimmedWhileItStreamsThenItIsNotBroughtBack() throws Exception {
    String nodeId = seedFile("trimmed-meanwhile.txt", LOCAL_ROOT, CONTENT, REQUESTER_COOKIE);

    String statusLine;
    try (Socket overwrite = startUploadVersion(nodeId, true, (byte) 'o')) {
      eventually("lease taken", () -> leasedVersion(nodeId).equals(List.of(1)));
      Assertions.assertThat(seedVersion(nodeId, CONTENT, "trimmed-meanwhile.txt", REQUESTER_COOKIE))
          .isEqualTo(2);
      Assertions.assertThat(seedVersion(nodeId, CONTENT, "trimmed-meanwhile.txt", REQUESTER_COOKIE))
          .isEqualTo(3);
      Assertions.assertThat(versionRows(nodeId)).containsExactly(2, 3);
      statusLine = finishUpload(overwrite, (byte) 'o');
    }

    Assertions.assertThat(statusLine).startsWith("HTTP/1.1 404");
    Assertions.assertThat(versionRows(nodeId)).containsExactly(2, 3);
    Assertions.assertThat(nodeColumn(nodeId, "current_version")).isEqualTo("3");
    Assertions.assertThat(leasedVersion(nodeId)).isEmpty();
  }
}
