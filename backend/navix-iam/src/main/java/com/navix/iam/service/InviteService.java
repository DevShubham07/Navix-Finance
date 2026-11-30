package com.navix.iam.service;

import com.navix.iam.domain.StaffRole;

import com.navix.common.exception.BusinessException;
import com.navix.common.notification.event.StaffAccountEvent;
import com.navix.common.security.ActorContext;
import com.navix.iam.domain.StaffStatus;
import com.navix.iam.dto.StaffDtos.AcceptInviteRequest;
import com.navix.iam.dto.StaffDtos.CreateInviteRequest;
import com.navix.iam.dto.StaffDtos.InviteResponse;
import com.navix.iam.dto.StaffDtos.StaffResponse;
import com.navix.iam.entity.StaffInvite;
import com.navix.iam.entity.StaffUser;
import com.navix.iam.repository.StaffInviteRepository;
import com.navix.iam.repository.StaffUserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Handles Admin-issued staff invites and their one-time activation.
 *
 * <p>{@link #createInvite} mints a unique token and a 7-day expiry. {@link #acceptInvite} validates
 * the token (exists / not expired / not already accepted), then creates — or activates an existing —
 * {@link StaffUser} as {@link StaffStatus#ACTIVE} with the invited role, and stamps {@code acceptedAt}.
 *
 * <p>Email dispatch and password/credential setup are deferred (handoff §0.1); the token is returned
 * in the response for the demo flow.
 */
@Service
@RequiredArgsConstructor
public class InviteService {

    /** How long an invite token stays valid. */
    static final Duration INVITE_TTL = Duration.ofDays(7);

    private final StaffInviteRepository inviteRepository;
    private final StaffUserRepository staffUserRepository;
    private final ApplicationEventPublisher eventPublisher;

    /** All invites (pending + accepted), most recent first, for the admin invites list. */
    @Transactional(readOnly = true)
    public List<InviteResponse> listInvites() {
        requireAdmin();
        boolean agency = isRecoveryHead();
        return inviteRepository.findAll().stream()
                .filter(i -> !agency || i.getRole() == StaffRole.RECOVERY_EXECUTIVE)
                .sorted((a, b) -> Long.compare(
                        b.getId() == null ? 0 : b.getId(),
                        a.getId() == null ? 0 : a.getId()))
                .map(i -> agency ? withoutToken(i) : InviteResponse.of(i))
                .toList();
    }

    /** Persist a new {@link StaffInvite} with a fresh unique token and a 7-day expiry. ADMIN-only. */
    @Transactional
    public InviteResponse createInvite(CreateInviteRequest request) {
        requireAdmin();
        if (isRecoveryHead()) {
            // The external agency's Head invites Recovery Executives and nothing else, and never onto an
            // address that already belongs to another staff account (accepting an invite re-roles it).
            if (request.role() != StaffRole.RECOVERY_EXECUTIVE) {
                throw new BusinessException("FORBIDDEN_ROLE", "A Recovery Head can only invite Recovery Executives");
            }
            // Any existing account, any case: re-enabling an executive is done on the team page, never by
            // an invite (accepting one rewrites the account's role and password).
            staffUserRepository.findFirstByEmailIgnoreCase(request.email().trim())
                    .ifPresent(s -> {
                        throw new BusinessException("EMAIL_TAKEN", "A staff account with this email already exists");
                    });
        }
        StaffInvite invite = new StaffInvite();
        invite.setEmail(request.email());
        invite.setRole(request.role());
        invite.setToken(UUID.randomUUID().toString());
        invite.setExpiresAt(Instant.now().plus(INVITE_TTL));
        StaffInvite saved = inviteRepository.save(invite);
        // Carries the one-time accept token so STAFF_INVITED's email can include the activation link.
        eventPublisher.publishEvent(new StaffAccountEvent(null, invite.getEmail(), null,
                invite.getRole().name(), StaffAccountEvent.ChangeType.INVITED, invite.getToken(), Instant.now()));
        // The one-time token is the invitee's credential: it goes to them by e-mail only. The external
        // agency never sees it, so a Recovery Head cannot accept an invite in someone else's name.
        return isRecoveryHead() ? withoutToken(saved) : InviteResponse.of(saved);
    }

    private static InviteResponse withoutToken(StaffInvite invite) {
        InviteResponse r = InviteResponse.of(invite);
        return new InviteResponse(r.id(), r.email(), r.role(), null, r.expiresAt());
    }

    /**
     * Activate an account from a one-time invite token, without setting a password (the legacy
     * admin-driven path). Delegates to {@link #acceptInvite(String, String, String, String)}.
     *
     * @throws BusinessException if the token is invalid, expired, or already accepted
     */
    @Transactional
    public StaffResponse acceptInvite(AcceptInviteRequest request) {
        return acceptInvite(request.token(), request.name(), null, null);
    }

    /**
     * Activate an account from a one-time invite token: validate the token, mark it accepted, and
     * create (or re-activate) the matching {@link StaffUser} with the invited role and ACTIVE status.
     * When a {@code passwordHash} (already BCrypt-encoded by the caller) and/or {@code mobile} are
     * supplied — the real self-service activation flow — they are persisted so the new staffer can
     * sign in with a password and later use the email+mobile forgot-password gate.
     *
     * @throws BusinessException if the token is invalid, expired, or already accepted
     */
    @Transactional
    public StaffResponse acceptInvite(String token, String name, String passwordHash, String mobile) {
        StaffInvite invite = inviteRepository.findByToken(token)
                .orElseThrow(() -> new BusinessException("INVALID_INVITE", "Invite token is invalid"));
        if (invite.getAcceptedAt() != null) {
            throw new BusinessException("INVITE_ALREADY_ACCEPTED", "Invite has already been accepted");
        }
        if (invite.getExpiresAt().isBefore(Instant.now())) {
            throw new BusinessException("INVITE_EXPIRED", "Invite token has expired");
        }

        // A Recovery Executive invite (the external agency's) may only ever CREATE an account: if the
        // address already belongs to any staff account — whatever its role or letter case — accepting it
        // would rewrite that account's role and password, so it is refused (checked again here, at accept
        // time, because the account may have been created after the invite was issued).
        if (invite.getRole() == StaffRole.RECOVERY_EXECUTIVE
                && staffUserRepository.findFirstByEmailIgnoreCase(invite.getEmail().trim()).isPresent()) {
            throw new BusinessException("INVITE_EMAIL_TAKEN",
                    "A staff account with this email already exists; ask an administrator");
        }
        StaffUser staff = staffUserRepository.findByEmail(invite.getEmail())
                .orElseGet(StaffUser::new);
        staff.setEmail(invite.getEmail());
        staff.setName(name);
        staff.setRole(invite.getRole());
        staff.setStatus(StaffStatus.ACTIVE);
        staff.revokeSessions(); // re-activating an existing row must not leave its old tokens valid
        if (passwordHash != null) {
            staff.setPasswordHash(passwordHash);
        }
        if (mobile != null && !mobile.isBlank()) {
            staff.setMobile(mobile.replaceAll("\\D", ""));
        }
        StaffUser saved = staffUserRepository.save(staff);

        invite.setAcceptedAt(Instant.now());
        inviteRepository.save(invite);

        return StaffResponse.of(saved);
    }

    private static boolean isRecoveryHead() {
        return StaffRole.RECOVERY_HEAD.name().equals(ActorContext.get().role());
    }

    /**
     * Guard: who may issue or list staff invites (accept stays open for the invitee) — ADMIN, or the
     * Recovery Head for their own Recovery Executives (the role is checked in {@link #createInvite}).
     */
    private void requireAdmin() {
        if (!"ADMIN".equals(ActorContext.get().role()) && !isRecoveryHead()) {
            throw new BusinessException("FORBIDDEN_ROLE", "This action requires role ADMIN");
        }
    }
}
