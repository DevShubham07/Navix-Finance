package com.navix.loan.service;

import com.navix.common.storage.DocumentStoragePort;
import com.navix.loan.entity.ApplicationDocument;
import com.navix.loan.repository.ApplicationDocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Files every generated borrower letter — the NOC, the Settlement Closure Letter and the Settlement
 * Letter — in the application's documents, so it shows in the Customer 360 Documents tab beside the
 * sanction letter. The PDF goes to S3 and the newest {@code application_document} row of that type
 * is refreshed in place: one current copy per letter per application, re-rendered on each
 * generation (a download or the NOC e-mail), never a growing stack of duplicates.
 *
 * <p>Fail-open and in its own transaction: a storage or database hiccup is logged and never stops the
 * borrower's download or the NOC e-mail — the letter can always be regenerated.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class LoanLetterArchive {

    public static final String NOC = "NOC";
    public static final String SETTLEMENT_CLOSURE_LETTER = "SETTLEMENT_CLOSURE_LETTER";
    public static final String SETTLEMENT_LETTER = "SETTLEMENT_LETTER";

    private final DocumentStoragePort storage;
    private final ApplicationDocumentRepository documentRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void archive(Long applicationId, String docType, String fileName, byte[] pdf) {
        if (applicationId == null || pdf == null) {
            return;
        }
        try {
            String key = "applications/" + applicationId + "/" + docType.toLowerCase() + "/" + fileName;
            storage.store(key, pdf, "application/pdf");
            ApplicationDocument document = documentRepository
                    .findFirstByApplicationIdAndDocTypeOrderByIdDesc(applicationId, docType)
                    .orElseGet(ApplicationDocument::new);
            document.setApplicationId(applicationId);
            document.setDocType(docType);
            document.setFileName(fileName);
            document.setContentType("application/pdf");
            document.setSizeBytes((long) pdf.length);
            document.setS3ObjectKey(key);
            document.setData(null);
            documentRepository.save(document);
            // A loan has one closure document: filing the NOC withdraws a Settlement Closure Letter and
            // vice versa, so a loan re-classified after its letter was filed doesn't show both.
            String superseded = NOC.equals(docType) ? SETTLEMENT_CLOSURE_LETTER
                    : SETTLEMENT_CLOSURE_LETTER.equals(docType) ? NOC : null;
            if (superseded != null) {
                // ponytail: only the row goes; the S3 object stays (the storage port has no delete).
                documentRepository.deleteByApplicationIdAndDocType(applicationId, superseded);
            }
        } catch (RuntimeException e) {
            log.warn("Could not file {} for application {} in its documents: {}", docType, applicationId,
                    e.toString());
        }
    }
}
