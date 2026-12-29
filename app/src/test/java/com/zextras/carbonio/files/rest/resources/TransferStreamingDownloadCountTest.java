// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.resources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.files.exceptions.DependencyException;
import com.zextras.carbonio.files.rest.services.BlobService;
import com.zextras.carbonio.files.rest.services.BlobService.ZipDownload;
import com.zextras.carbonio.files.rest.services.BlobService.ZipItem;
import com.zextras.carbonio.files.rest.types.BlobResponse;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerResponse;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TransferStreamingDownloadCountTest {

  private final AtomicInteger counted = new AtomicInteger();
  private final Runnable count = counted::incrementAndGet;
  private final ExecutorService pool = Executors.newSingleThreadExecutor();
  private final HttpServerResponse resp = mock(HttpServerResponse.class);
  private final BlobService blobService = mock(BlobService.class);

  @BeforeEach
  void setUp() {
    when(resp.write(any(Buffer.class))).thenReturn(Future.succeededFuture());
    when(resp.end()).thenReturn(Future.succeededFuture());
  }

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
  }

  private static BlobResponse blob(byte[] content) {
    return new BlobResponse(
        () -> new ByteArrayInputStream(content), "file.txt", (long) content.length, "text/plain");
  }

  private static ZipItem fileItem(String path) {
    ZipItem item = mock(ZipItem.class);
    when(item.isFolder()).thenReturn(false);
    when(item.getPath()).thenReturn(path);
    when(item.getSize()).thenReturn(3L);
    return item;
  }

  private static ZipItem folderItem(String path) {
    ZipItem item = mock(ZipItem.class);
    when(item.isFolder()).thenReturn(true);
    when(item.getPath()).thenReturn(path);
    return item;
  }

  private void streamZip(ZipItem... items) throws Exception {
    TransferStreaming.streamZip(
            new ZipDownload("archive.zip", List.of(items)), blobService, resp, pool, count)
        .subscribeAsCompletionStage()
        .get(5, TimeUnit.SECONDS);
  }

  @Test
  void aSingleDownloadIsCountedOnceAfterTheStreamIsOpened() throws Exception {
    AtomicInteger countedWhenOpened = new AtomicInteger(-1);
    BlobResponse blob =
        new BlobResponse(
            () -> {
              countedWhenOpened.set(counted.get());
              return new ByteArrayInputStream(new byte[] {1, 2, 3});
            },
            "file.txt",
            3L,
            "text/plain");

    TransferStreaming.streamBlob(blob, resp, pool, count)
        .subscribeAsCompletionStage()
        .get(5, TimeUnit.SECONDS);

    assertThat(countedWhenOpened).hasValue(0);
    assertThat(counted).hasValue(1);
  }

  @Test
  void aStorageFailureBeforeTheStreamOpensIsNotCounted() {
    BlobResponse blob =
        new BlobResponse(
            () -> {
              throw new DependencyException("Storages failed", new NoSuchElementException("gone"));
            },
            "file.txt",
            3L,
            "text/plain");

    assertThatThrownBy(
            () ->
                TransferStreaming.streamBlob(blob, resp, pool, count)
                    .subscribeAsCompletionStage()
                    .get(5, TimeUnit.SECONDS))
        .hasCauseInstanceOf(DependencyException.class);

    assertThat(counted).hasValue(0);
  }

  @Test
  void aTransferPoolRejectionIsNotCounted() throws Exception {
    ThreadPoolExecutor full =
        new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            new ThreadPoolExecutor.AbortPolicy());
    CountDownLatch busy = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    try {
      full.execute(
          () -> {
            busy.countDown();
            try {
              release.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          });
      assertThat(busy.await(5, TimeUnit.SECONDS)).isTrue();

      assertThatThrownBy(
              () ->
                  TransferStreaming.streamBlob(blob(new byte[3]), resp, full, count)
                      .subscribeAsCompletionStage()
                      .get(5, TimeUnit.SECONDS))
          .isInstanceOf(ExecutionException.class)
          .hasCauseInstanceOf(RejectedExecutionException.class);
      assertThatThrownBy(
              () ->
                  TransferStreaming.streamZip(
                          new ZipDownload("a.zip", List.of(fileItem("a.txt"))),
                          blobService,
                          resp,
                          full,
                          count)
                      .subscribeAsCompletionStage()
                      .get(5, TimeUnit.SECONDS))
          .hasCauseInstanceOf(RejectedExecutionException.class);
    } finally {
      release.countDown();
      full.shutdown();
    }

    assertThat(counted).hasValue(0);
  }

  @Test
  void aZipDownloadIsCountedOnceNoMatterHowManyEntriesItHas() throws Exception {
    when(blobService.openZipEntryStream(any()))
        .thenAnswer(invocation -> new ByteArrayInputStream(new byte[] {1, 2, 3}));

    streamZip(folderItem("dir"), fileItem("dir/a.txt"), fileItem("dir/b.txt"));

    assertThat(counted).hasValue(1);
  }

  @Test
  void aFolderMarkerFollowedByAFailingFileIsNotCounted() throws Exception {
    when(blobService.openZipEntryStream(any())).thenThrow(new RuntimeException("storage down"));

    assertThatThrownBy(() -> streamZip(folderItem("dir"), fileItem("dir/a.txt")))
        .hasCauseInstanceOf(java.io.IOException.class);

    assertThat(counted).hasValue(0);
  }

  @Test
  void aFolderMarkerFollowedByAGoodFileIsCountedOnce() throws Exception {
    when(blobService.openZipEntryStream(any()))
        .thenAnswer(invocation -> new ByteArrayInputStream(new byte[] {1, 2, 3}));

    streamZip(folderItem("dir"), fileItem("dir/a.txt"));

    assertThat(counted).hasValue(1);
  }

  @Test
  void aZipPlanWithOnlyFoldersIsCountedOnceAtCompletion() throws Exception {
    streamZip(folderItem("dir"), folderItem("dir/sub"));

    assertThat(counted).hasValue(1);
  }

  @Test
  void anEmptyZipPlanIsNotCounted() throws Exception {
    streamZip();

    assertThat(counted).hasValue(0);
  }

  @Test
  void aZipWhoseFirstEntryCannotBeOpenedIsNotCounted() throws Exception {
    when(blobService.openZipEntryStream(any())).thenThrow(new RuntimeException("storage down"));

    assertThatThrownBy(() -> streamZip(fileItem("a.txt")))
        .hasCauseInstanceOf(java.io.IOException.class);

    assertThat(counted).hasValue(0);
  }
}
