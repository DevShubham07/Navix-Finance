package com.navix.loan.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.navix.common.exception.BusinessException;
import com.navix.common.exception.ResourceNotFoundException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.loan.controller.ProfileCompletionController.AadhaarRequest;
import com.navix.loan.service.CustomerService;
import com.navix.loan.service.ProfileCompletionService;
import com.navix.loan.service.ProfileCompletionService.AadhaarOutcome;
import com.navix.loan.service.ProfileCompletionService.CommAddress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Who may add an Aadhaar number / communication address to a customer (staff routes). */
class ProfileCompletionControllerTest {

    private final ProfileCompletionService profileCompletion = mock(ProfileCompletionService.class);
    private final CustomerService customerService = mock(CustomerService.class);
    private final ProfileCompletionController controller =
            new ProfileCompletionController(profileCompletion, customerService);
    private static final CommAddress ADDR = new CommAddress("12B", null, null, null, null, null, null, "122001");

    @AfterEach
    void clear() {
        ActorContext.clear();
    }

    @Test
    void dsaAgencyBorrowerAndOtherRolesAreRefusedBeforeAnyCustomerLookup() {
        for (String role : new String[] {"DSA", "RECOVERY_HEAD", "RECOVERY_EXECUTIVE", "BORROWER", "CREDIT_HEAD",
                "TELECALLER", "ACCOUNTANT", "DISBURSEMENT_HEAD"}) {
            ActorContext.set(new CurrentActor("5", "x", role));
            assertThatThrownBy(() -> controller.addAadhaar(7L, new AadhaarRequest("234567890124")))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
            assertThatThrownBy(() -> controller.saveCommAddress(7L, ADDR))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        }
        verifyNoInteractions(customerService, profileCompletion);
    }

    @Test
    void aCollectionExecutiveOutsideTheirBookGetsTheCustomerScopeRefusal() {
        ActorContext.set(new CurrentActor("5", "x", "COLLECTION_EXECUTIVE"));
        doThrow(new ResourceNotFoundException("Customer", "7")).when(customerService).assertVisible(7L);

        assertThatThrownBy(() -> controller.addAadhaar(7L, new AadhaarRequest("234567890124")))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> controller.saveCommAddress(7L, ADDR))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(profileCompletion, never()).completeAadhaarByStaff(any(), any());
        verify(profileCompletion, never()).saveCommAddressByStaff(any(), any());
    }

    @Test
    void adminAndCollectionsPassTheScopeAndReachTheService() {
        when(profileCompletion.completeAadhaarByStaff(7L, "234567890124")).thenReturn(new AadhaarOutcome(true, false));
        for (String role : new String[] {"ADMIN", "COLLECTION_HEAD", "COLLECTION_EXECUTIVE"}) {
            ActorContext.set(new CurrentActor("5", "x", role));
            assertThat(controller.addAadhaar(7L, new AadhaarRequest("234567890124")).getData().duplicate()).isTrue();
            controller.saveCommAddress(7L, ADDR);
        }
        verify(customerService, org.mockito.Mockito.times(6)).assertVisible(7L);
    }
}
