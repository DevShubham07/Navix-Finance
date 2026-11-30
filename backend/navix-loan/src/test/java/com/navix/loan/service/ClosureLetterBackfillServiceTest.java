package com.navix.loan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.common.loan.LoanDirectory;
import com.navix.loan.domain.LoanStatus;
import com.navix.loan.entity.Loan;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.repository.ApplicationDocumentRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import com.navix.loan.repository.LoanRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ClosureLetterBackfillServiceTest {

    @Mock private LoanRepository loanRepository;
    @Mock private LoanApplicationRepository applicationRepository;
    @Mock private ApplicationDocumentRepository documentRepository;
    @Mock private NocService nocService;
    @Mock private LoanDirectory loanDirectory;
    @InjectMocks private ClosureLetterBackfillService service;

    private static Loan loan(long id) {
        Loan l = new Loan();
        l.setId(id);
        l.setStatus(LoanStatus.CLOSED);
        return l;
    }

    private void withApp(long loanId, long appId) {
        LoanApplication app = new LoanApplication();
        app.setId(appId);
        when(applicationRepository.findByLoanId(loanId)).thenReturn(Optional.of(app));
    }

    @Test
    void filesUnfiledReconciledLoansAndSkipsTheRest() {
        Loan toFile = loan(1L);
        Loan filedAlready = loan(2L);
        Loan heldBack = loan(3L);
        Loan noApp = loan(4L);
        when(loanRepository.findByStatusAndIdGreaterThanOrderByIdAsc(eq(LoanStatus.CLOSED), eq(0L), any()))
                .thenReturn(List.of(toFile, filedAlready, heldBack, noApp));
        withApp(1L, 101L);
        withApp(2L, 102L);
        withApp(3L, 103L);
        when(applicationRepository.findByLoanId(4L)).thenReturn(Optional.empty());
        // loan 1: not filed before, filed after rendering
        when(documentRepository.existsByApplicationIdAndDocTypeIn(eq(101L), any())).thenReturn(false, true);
        when(documentRepository.existsByApplicationIdAndDocTypeIn(eq(102L), any())).thenReturn(true);
        when(documentRepository.existsByApplicationIdAndDocTypeIn(eq(103L), any())).thenReturn(false);
        when(nocService.holdReason(toFile)).thenReturn(Optional.empty());
        when(nocService.holdReason(heldBack)).thenReturn(Optional.of(NocService.HoldReason.PAYMENT_PENDING_VERIFICATION));

        var batch = service.run(0L, 200);

        assertThat(batch.examined()).isEqualTo(4);
        assertThat(batch.filed()).isEqualTo(1);
        assertThat(batch.alreadyFiled()).isEqualTo(1);
        assertThat(batch.held()).isEqualTo(1);
        assertThat(batch.heldByReason()).containsEntry("PAYMENT_PENDING_VERIFICATION", 1);
        assertThat(batch.noApplication()).isEqualTo(1);
        assertThat(batch.nextAfterLoanId()).isNull(); // a short page is the last one
        verify(loanDirectory).closureCertificate(1L);
        verify(loanDirectory, never()).closureCertificate(3L);
    }

    @Test
    void aFullPageHandsBackTheCursor() {
        when(loanRepository.findByStatusAndIdGreaterThanOrderByIdAsc(eq(LoanStatus.CLOSED), anyLong(), any()))
                .thenReturn(List.of(loan(7L), loan(9L)));
        when(applicationRepository.findByLoanId(anyLong())).thenReturn(Optional.empty());

        assertThat(service.run(5L, 2).nextAfterLoanId()).isEqualTo(9L);
    }
}
