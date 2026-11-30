package com.navix.notification.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.navix.common.storage.DocumentStoragePort;
import java.util.List;
import org.junit.jupiter.api.Test;

class EmailAttachmentArchiveTest {

    private final DocumentStoragePort storage = mock(DocumentStoragePort.class);
    private final EmailAttachmentArchive archive = new EmailAttachmentArchive(storage, new ObjectMapper());

    @Test
    void keepsACopyAndRecordsItsFingerprint() {
        byte[] pdf = "abc".getBytes();
        String json = archive.archive(9L, List.of(new EmailAttachment("DhanBoost-NOC-41.pdf", "application/pdf", pdf)));

        verify(storage).store("notifications/9/DhanBoost-NOC-41.pdf", pdf, "application/pdf");
        assertThat(archive.read(json)).singleElement().satisfies(a -> {
            assertThat(a.fileName()).isEqualTo("DhanBoost-NOC-41.pdf");
            assertThat(a.sizeBytes()).isEqualTo(3L);
            // SHA-256 of "abc"
            assertThat(a.sha256()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
            assertThat(a.s3Key()).isEqualTo("notifications/9/DhanBoost-NOC-41.pdf");
        });
    }

    @Test
    void aStorageFailureStillRecordsTheFileWithoutACopy() {
        doThrow(new IllegalStateException("s3 down")).when(storage).store(any(), any(), any());

        String json = archive.archive(9L, List.of(new EmailAttachment("a b.pdf", "application/pdf", new byte[] {1})));

        assertThat(archive.read(json)).singleElement().satisfies(a -> {
            assertThat(a.fileName()).isEqualTo("a b.pdf");
            assertThat(a.s3Key()).isNull();
        });
    }

    @Test
    void noAttachmentsRecordsNothing() {
        assertThat(archive.archive(9L, List.of())).isNull();
        assertThat(archive.read(null)).isEmpty();
        assertThat(archive.read("not json")).isEmpty();
    }
}
