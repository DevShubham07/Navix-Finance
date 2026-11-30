package com.navix.iam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.common.exception.BusinessException;
import com.navix.common.exception.ResourceNotFoundException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.iam.domain.StaffRole;
import com.navix.iam.domain.StaffStatus;
import com.navix.iam.dto.StaffDtos.CreateInviteRequest;
import com.navix.iam.dto.StaffDtos.CreateStaffRequest;
import com.navix.iam.dto.StaffDtos.StaffResponse;
import com.navix.iam.dto.StaffDtos.UpdateStaffRequest;
import com.navix.iam.entity.StaffUser;
import com.navix.iam.repository.StaffInviteRepository;
import com.navix.iam.repository.StaffUserRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * The Recovery Head runs an EXTERNAL agency: they may create, invite, list, enable and disable Recovery
 * Executives — and no other staff account, ever.
 */
@ExtendWith(MockitoExtension.class)
class RecoveryTeamManagementTest {

    @Mock private StaffUserRepository staffUserRepository;
    @Mock private StaffInviteRepository inviteRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private StaffService staffService;
    private InviteService inviteService;

    @BeforeEach
    void setUp() {
        staffService = new StaffService(staffUserRepository, new BCryptPasswordEncoder(), eventPublisher);
        inviteService = new InviteService(inviteRepository, staffUserRepository, eventPublisher);
        ActorContext.set(new CurrentActor("15", "Ravi", "RECOVERY_HEAD"));
    }

    @AfterEach
    void tearDown() {
        ActorContext.clear();
    }

    private static StaffUser user(long id, StaffRole role) {
        StaffUser u = new StaffUser();
        u.setId(id);
        u.setEmail("u" + id + "@navix.test");
        u.setName("U" + id);
        u.setRole(role);
        u.setStatus(StaffStatus.ACTIVE);
        return u;
    }

    @Test
    void createsARecoveryExecutive() {
        when(staffUserRepository.findByEmail("new@agency.test")).thenReturn(Optional.empty());
        when(staffUserRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        StaffResponse r = staffService.createStaff(new CreateStaffRequest("new@agency.test", "New", StaffRole.RECOVERY_EXECUTIVE, "Secret@123"));
        assertThat(r.role()).isEqualTo(StaffRole.RECOVERY_EXECUTIVE);
    }

    @Test
    void cannotCreateAnyOtherRole() {
        for (StaffRole role : List.of(StaffRole.ADMIN, StaffRole.RECOVERY_HEAD, StaffRole.COLLECTION_EXECUTIVE)) {
            assertThatThrownBy(() -> staffService.createStaff(new CreateStaffRequest("x@a.test", "X", role, "Secret@123")))
                    .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FORBIDDEN_ROLE");
        }
        verify(staffUserRepository, never()).save(any());
    }

    @Test
    void listsOnlyRecoveryExecutives() {
        when(staffUserRepository.findAll()).thenReturn(List.of(user(1, StaffRole.ADMIN), user(16, StaffRole.RECOVERY_EXECUTIVE),
                user(9, StaffRole.COLLECTION_EXECUTIVE)));
        assertThat(staffService.listStaff()).extracting(StaffResponse::id).containsExactly(16L);
    }

    @Test
    void cannotTouchOrPromoteAnyoneElse() {
        when(staffUserRepository.findById(1L)).thenReturn(Optional.of(user(1, StaffRole.ADMIN)));
        assertThatThrownBy(() -> staffService.disableStaff(1L)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> staffService.getStaff(1L)).isInstanceOf(ResourceNotFoundException.class);

        when(staffUserRepository.findById(16L)).thenReturn(Optional.of(user(16, StaffRole.RECOVERY_EXECUTIVE)));
        assertThatThrownBy(() -> staffService.updateStaff(16L, new UpdateStaffRequest(StaffRole.ADMIN, StaffStatus.ACTIVE)))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FORBIDDEN_ROLE");
    }

    @Test
    void disablesARecoveryExecutive() {
        StaffUser exec = user(16, StaffRole.RECOVERY_EXECUTIVE);
        when(staffUserRepository.findById(16L)).thenReturn(Optional.of(exec));
        when(staffUserRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        staffService.disableStaff(16L);
        assertThat(exec.getStatus()).isEqualTo(StaffStatus.DISABLED);
    }

    @Test
    void invitesOnlyRecoveryExecutivesAndNeverOntoAnInternalAccount() {
        assertThatThrownBy(() -> inviteService.createInvite(new CreateInviteRequest("a@b.test", StaffRole.ACCOUNTANT)))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FORBIDDEN_ROLE");
        when(staffUserRepository.findFirstByEmailIgnoreCase("admin@navix.test")).thenReturn(Optional.of(user(1, StaffRole.ADMIN)));
        assertThatThrownBy(() -> inviteService.createInvite(new CreateInviteRequest("admin@navix.test", StaffRole.RECOVERY_EXECUTIVE)))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("EMAIL_TAKEN");
        verify(inviteRepository, never()).save(any());
    }

    @Test
    void theAgencyNeverSeesInviteTokensAndCannotInviteAnExistingAddressInAnyCase() {
        when(staffUserRepository.findFirstByEmailIgnoreCase("new@agency.test")).thenReturn(Optional.empty());
        when(inviteRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThat(inviteService.createInvite(new CreateInviteRequest("new@agency.test", StaffRole.RECOVERY_EXECUTIVE)).token())
                .isNull();

        when(staffUserRepository.findFirstByEmailIgnoreCase("ADMIN@navix.test")).thenReturn(Optional.of(user(1, StaffRole.ADMIN)));
        assertThatThrownBy(() -> inviteService.createInvite(new CreateInviteRequest("ADMIN@navix.test", StaffRole.RECOVERY_EXECUTIVE)))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("EMAIL_TAKEN");
    }

    @Test
    void aRecoveryExecutiveInviteNeverTakesOverAnAccountCreatedAfterItWasIssued() {
        com.navix.iam.entity.StaffInvite invite = new com.navix.iam.entity.StaffInvite();
        invite.setEmail("later@navix.test");
        invite.setRole(StaffRole.RECOVERY_EXECUTIVE);
        invite.setToken("t");
        invite.setExpiresAt(java.time.Instant.now().plusSeconds(3600));
        when(inviteRepository.findByToken("t")).thenReturn(Optional.of(invite));
        when(staffUserRepository.findFirstByEmailIgnoreCase("later@navix.test")).thenReturn(Optional.of(user(1, StaffRole.ADMIN)));
        assertThatThrownBy(() -> inviteService.acceptInvite("t", "Hijack", "hash", null))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("INVITE_EMAIL_TAKEN");
        verify(staffUserRepository, never()).save(any());
    }

    @Test
    void aRecoveryExecutiveManagesNobody() {
        ActorContext.set(new CurrentActor("16", "Isha", "RECOVERY_EXECUTIVE"));
        assertThatThrownBy(() -> staffService.listStaff())
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FORBIDDEN_ROLE");
        assertThatThrownBy(() -> inviteService.listInvites())
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FORBIDDEN_ROLE");
    }
}
