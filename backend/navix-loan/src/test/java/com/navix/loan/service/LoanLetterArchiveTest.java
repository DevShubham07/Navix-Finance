package com.navix.loan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

import com.navix.common.storage.DocumentStoragePort;
import com.navix.loan.entity.ApplicationDocument;
import com.navix.loan.repository.ApplicationDocumentRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class LoanLetterArchiveTest {

    private static final byte[] PDF = {'%', 'P', 'D', 'F'};

    @Mock private DocumentStoragePort storage;
    @Mock private ApplicationDocumentRepository documents;
    @InjectMocks private LoanLetterArchive archive;

    @Test
    void filesTheLetterInTheApplicationsDocuments() {
        when(documents.findFirstByApplicationIdAndDocTypeOrderByIdDesc(900L, "NOC")).thenReturn(Optional.empty());

        archive.archive(900L, LoanLetterArchive.NOC, "DhanBoost-NOC-41.pdf", PDF);

        verify(storage).store("applications/900/noc/DhanBoost-NOC-41.pdf", PDF, "application/pdf");
        ArgumentCaptor<ApplicationDocument> row = ArgumentCaptor.forClass(ApplicationDocument.class);
        verify(documents).save(row.capture());
        assertThat(row.getValue().getApplicationId()).isEqualTo(900L);
        assertThat(row.getValue().getDocType()).isEqualTo("NOC");
        assertThat(row.getValue().getS3ObjectKey()).isEqualTo("applications/900/noc/DhanBoost-NOC-41.pdf");
        assertThat(row.getValue().getSizeBytes()).isEqualTo(4L);
    }

    @Test
    void aClosureLetterWithdrawsTheOppositeOne() {
        archive.archive(900L, LoanLetterArchive.SETTLEMENT_CLOSURE_LETTER,
                "DhanBoost-Settlement-Closure-Letter-41.pdf", PDF);
        verify(documents).deleteByApplicationIdAndDocType(900L, LoanLetterArchive.NOC);

        archive.archive(901L, LoanLetterArchive.NOC, "DhanBoost-NOC-42.pdf", PDF);
        verify(documents).deleteByApplicationIdAndDocType(901L, LoanLetterArchive.SETTLEMENT_CLOSURE_LETTER);
    }

    @Test
    void theSettlementLetterWithdrawsNothing() {
        archive.archive(900L, LoanLetterArchive.SETTLEMENT_LETTER, "DhanBoost-Settlement-Letter-41.pdf", PDF);
        verify(documents, never()).deleteByApplicationIdAndDocType(any(), any());
    }

    @Test
    void aRegenerationRefreshesTheExistingRowInsteadOfAddingAnother() {
        ApplicationDocument existing = new ApplicationDocument();
        existing.setId(5L);
        when(documents.findFirstByApplicationIdAndDocTypeOrderByIdDesc(900L, "SETTLEMENT_LETTER"))
                .thenReturn(Optional.of(existing));

        archive.archive(900L, LoanLetterArchive.SETTLEMENT_LETTER, "DhanBoost-Settlement-Letter-41.pdf", PDF);

        verify(documents).save(existing);
        assertThat(existing.getFileName()).isEqualTo("DhanBoost-Settlement-Letter-41.pdf");
    }

    @Test
    void aStorageFailureNeverBlocksTheCaller() {
        doThrow(new IllegalStateException("s3 down")).when(storage).store(any(), any(), any());

        archive.archive(900L, LoanLetterArchive.NOC, "DhanBoost-NOC-41.pdf", PDF); // does not throw

        verify(documents, never()).save(any());
    }

    @Test
    void aLoanWithoutAnApplicationIsSkipped() {
        archive.archive(null, LoanLetterArchive.NOC, "DhanBoost-NOC-41.pdf", PDF);
        verifyNoInteractions(storage, documents);
    }
}
