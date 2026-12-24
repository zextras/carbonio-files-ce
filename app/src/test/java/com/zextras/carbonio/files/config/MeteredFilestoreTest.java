// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.filestore.api.Filestore;
import com.zextras.filestore.api.Filestore.Liveness;
import com.zextras.filestore.api.UploadResponse;
import com.zextras.filestore.model.FilesIdentifier;
import com.zextras.filestore.model.IdentifierType;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MeteredFilestoreTest {

  private static final FilesIdentifier ID =
      FilesIdentifier.of(
          "11111111-1111-1111-1111-111111111111", 1, "22222222-2222-2222-2222-222222222222");

  private Filestore delegate;
  private MeterRegistry registry;
  private MeteredFilestore filestore;

  @BeforeEach
  void setUp() {
    delegate = mock(Filestore.class);
    registry = new SimpleMeterRegistry();
    filestore = new MeteredFilestore(delegate, registry);
  }

  private long count(String operation, String outcome) {
    return registry
        .get("carbonio.files.dependency.requests")
        .tag("dependency", "storage")
        .tag("operation", operation)
        .tag("outcome", outcome)
        .timer()
        .count();
  }

  @Test
  void everyOperationAndOutcomeIsRegisteredBeforeTheFirstCall() {
    for (String operation : MeteredFilestore.OPERATIONS) {
      assertThat(count(operation, "success")).isZero();
      assertThat(count(operation, "failure")).isZero();
    }
    assertThat(registry.getMeters()).hasSize(MeteredFilestore.OPERATIONS.size() * 2);
    assertThat(registry.get("carbonio.files.dependency.requests").meter().getId().getDescription())
        .isNotBlank();
  }

  @Test
  void aDownloadIsTimedAsSuccessAndReturnsTheStreamUntouched() throws Exception {
    InputStream stream = new ByteArrayInputStream(new byte[0]);
    when(delegate.download(ID)).thenReturn(stream);

    assertThat(filestore.download(ID)).isSameAs(stream);

    assertThat(count("download", "success")).isEqualTo(1);
    assertThat(count("download", "failure")).isZero();
  }

  @Test
  void aFailureIsTimedAsErrorAndRethrownUnchanged() throws Exception {
    IOException failure = new IOException("down");
    when(delegate.download(ID)).thenThrow(failure);

    assertThatThrownBy(() -> filestore.download(ID)).isSameAs(failure);

    assertThat(count("download", "failure")).isEqualTo(1);
    assertThat(count("download", "success")).isZero();
  }

  @Test
  void bothUploadVariantsShareTheUploadOperation() throws Exception {
    UploadResponse response = mock(UploadResponse.class);
    when(delegate.uploadPost(any(), any(), anyLong())).thenReturn(response);
    when(delegate.uploadPut(any(), any(), anyLong())).thenThrow(new RuntimeException("boom"));

    assertThat(filestore.uploadPost(ID, new ByteArrayInputStream(new byte[0]), 0))
        .isSameAs(response);
    assertThatThrownBy(() -> filestore.uploadPut(ID, new ByteArrayInputStream(new byte[0]), 0))
        .isInstanceOf(RuntimeException.class);

    assertThat(count("upload", "success")).isEqualTo(1);
    assertThat(count("upload", "failure")).isEqualTo(1);
  }

  @Test
  void copyDeleteAndBulkDeleteUseTheirOwnOperation() throws Exception {
    when(delegate.bulkDelete(any(), any(), any())).thenReturn(List.of());

    filestore.copy(ID, ID, false);
    filestore.delete(ID);
    filestore.bulkDelete(IdentifierType.files, "owner", List.of());

    assertThat(count("copy", "success")).isEqualTo(1);
    assertThat(count("delete", "success")).isEqualTo(1);
    assertThat(count("bulk_delete", "success")).isEqualTo(1);
    assertThat(count("upload", "success")).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"OK", "ERROR"})
  void livenessErrorIsAnErrorOutcome(String liveness) {
    when(delegate.checkLiveness()).thenReturn(Liveness.valueOf(liveness));

    assertThat(filestore.checkLiveness()).isEqualTo(Liveness.valueOf(liveness));

    assertThat(count("liveness", liveness.equals("OK") ? "success" : "failure")).isEqualTo(1);
    assertThat(count("liveness", liveness.equals("OK") ? "failure" : "success")).isZero();
  }
}
