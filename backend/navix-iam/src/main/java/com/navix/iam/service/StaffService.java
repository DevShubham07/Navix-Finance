package com.navix.iam.service;

import com.navix.common.exception.BusinessException;
import com.navix.common.exception.ResourceNotFoundException;
import com.navix.common.notification.event.StaffAccountEvent;
import com.navix.common.security.ActorContext;
import com.navix.iam.domain.StaffRole;
import com.navix.iam.domain.StaffStatus;
import com.navix.iam.dto.StaffDtos.CreateStaffRequest;
import com.navix.iam.dto.StaffDtos.StaffResponse;
import com.navix.iam.dto.StaffDtos.UpdateMyProfileRequest;
import com.navix.iam.dto.StaffDtos.UpdateStaffRequest;
import com.navix.iam.entity.StaffUser;
import com.navix.iam.repository.StaffUserRepository;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages staff user accounts: listing, single fetch, role/status changes and deactivation.
 * Backed by {@link StaffUserRepository}; all responses are mapped to {@link StaffResponse} views.
 *
 * <p>Authentication is deferred (handoff §0.1) — this service owns the account lifecycle only.
 */
@Service
@RequiredArgsConstructor
public class StaffService {

    private final StaffUserRepository staffUserRepository;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Admin-only: create a staff account directly with an email + password so the
     * new staffer can sign in immediately (unlike the invite flow, which leaves the
     * password unset). Enforces ADMIN, rejects a duplicate email, BCrypt-hashes the
     * password, and activates the account.
     */
    @Transactional
    public StaffResponse createStaff(CreateStaffRequest request) {
        requireStaffManager();
        requireManageableRole(request.role());
        String email = request.email().trim();
        if (staffUserRepository.findByEmail(email).isPresent()
                || (isRecoveryHead() && staffUserRepository.findFirstByEmailIgnoreCase(email).isPresent())) {
            throw new BusinessException("EMAIL_TAKEN", "A staff account with this email already exists");
        }
        StaffUser staff = new StaffUser();
        staff.setEmail(email);
        staff.setName(request.name().trim());
        staff.setRole(request.role());
        staff.setStatus(StaffStatus.ACTIVE);
        staff.setPasswordHash(passwordEncoder.encode(request.password()));
        StaffUser saved = staffUserRepository.save(staff);
        eventPublisher.publishEvent(new StaffAccountEvent(saved.getId(), saved.getEmail(), saved.getName(),
                saved.getRole().name(), StaffAccountEvent.ChangeType.CREATED, null, Instant.now()));
        return StaffResponse.of(saved);
    }

    @Transactional(readOnly = true)
    public List<StaffResponse> listStaff() {
        requireStaffManager();
        // The Recovery Head (external agency) sees their own team only.
        boolean agency = isRecoveryHead();
        return staffUserRepository.findAll().stream()
                .filter(s -> !agency || s.getRole() == StaffRole.RECOVERY_EXECUTIVE)
                .map(StaffResponse::of)
                .toList();
    }

    @Transactional(readOnly = true)
    public StaffResponse getStaff(Long id) {
        requireStaffManager();
        return StaffResponse.of(requireManageable(id));
    }

    /** Update an existing staff member's role and status. */
    @Transactional
    public StaffResponse updateStaff(Long id, UpdateStaffRequest request) {
        requireStaffManager();
        StaffUser staff = requireManageable(id);
        requireManageableRole(request.role());
        guardSelfModify(staff, request.status(), request.role());
        StaffRole previousRole = staff.getRole();
        applyStatus(staff, request.status());
        staff.setRole(request.role());
        if (previousRole != request.role()) {
            staff.revokeSessions(); // tokens carry the old role claim; the ROLE_CHANGED event evicts the cache
        }
        StaffUser saved = staffUserRepository.save(staff);
        if (previousRole != request.role()) {
            eventPublisher.publishEvent(new StaffAccountEvent(saved.getId(), saved.getEmail(), saved.getName(),
                    saved.getRole().name(), StaffAccountEvent.ChangeType.ROLE_CHANGED, null, Instant.now()));
        }
        return StaffResponse.of(saved);
    }

    /** Deactivate a staff member (status → {@link StaffStatus#DISABLED}); idempotent. */
    @Transactional
    public void disableStaff(Long id) {
        requireStaffManager();
        StaffUser staff = requireManageable(id);
        guardSelfModify(staff, StaffStatus.DISABLED, staff.getRole());
        applyStatus(staff, StaffStatus.DISABLED);
        staffUserRepository.save(staff);
    }

    /**
     * An admin may not disable or reassign their own account — the caller's identity comes from
     * {@link #currentStaffId()}, not anything the request body claims.
     */
    private void guardSelfModify(StaffUser staff, StaffStatus newStatus, StaffRole newRole) {
        boolean disabling = newStatus == StaffStatus.DISABLED;
        boolean roleChange = newRole != staff.getRole();
        if ((disabling || roleChange) && staff.getId().equals(currentStaffId())) {
            throw new BusinessException("SELF_MODIFY", "You cannot disable or change the role of your own account");
        }
    }

    /**
     * Validate and apply a status transition, shared by {@link #updateStaff} and {@link
     * #disableStaff}. A no-op transition (same → same) is left alone. Throws {@code
     * ILLEGAL_TRANSITION} for anything {@link StaffStatus#canTransitionTo} forbids — in particular,
     * nothing may move back to {@code INVITED} — and {@code LAST_ADMIN} when disabling the last
     * ACTIVE admin. Publishes {@code StaffAccountEvent(DISABLED)} whenever the status becomes
     * DISABLED; {@code updateStaff}'s ROLE_CHANGED event is published separately by its caller.
     */
    private void applyStatus(StaffUser staff, StaffStatus newStatus) {
        StaffStatus previous = staff.getStatus();
        if (previous == newStatus) {
            return;
        }
        if (!previous.canTransitionTo(newStatus)) {
            throw new BusinessException("ILLEGAL_TRANSITION",
                    "Cannot move a staff account from " + previous + " to " + newStatus);
        }
        if (newStatus == StaffStatus.DISABLED && previous == StaffStatus.ACTIVE
                && staff.getRole() == StaffRole.ADMIN
                && staffUserRepository.countByRoleAndStatus(StaffRole.ADMIN, StaffStatus.ACTIVE) <= 1) {
            throw new BusinessException("LAST_ADMIN", "At least one ACTIVE admin must remain");
        }
        staff.setStatus(newStatus);
        if (newStatus == StaffStatus.DISABLED) {
            eventPublisher.publishEvent(new StaffAccountEvent(staff.getId(), staff.getEmail(), staff.getName(),
                    staff.getRole().name(), StaffAccountEvent.ChangeType.DISABLED, null, Instant.now()));
        }
    }

    /** The calling staffer's own account (resolved from the JWT subject). Any authenticated staff. */
    @Transactional(readOnly = true)
    public StaffResponse getMyProfile() {
        return StaffResponse.of(requireStaff(currentStaffId()));
    }

    /**
     * The calling staffer self-edits their own display name + org fields (department/designation).
     * Role and status are NOT editable here (admin-only via {@link #updateStaff}).
     */
    @Transactional
    public StaffResponse updateMyProfile(UpdateMyProfileRequest req) {
        StaffUser staff = requireStaff(currentStaffId());
        String name = trimToNull(req.name());
        if (name != null) {
            staff.setName(name);
        }
        staff.setDepartment(trimToNull(req.department()));
        staff.setDesignation(trimToNull(req.designation()));
        if (req.emailOptIn() != null) {
            staff.setEmailOptIn(req.emailOptIn());
        }
        return StaffResponse.of(staffUserRepository.save(staff));
    }

    private static Long currentStaffId() {
        var actor = ActorContext.get();
        String role = actor.role();
        if (role == null || "BORROWER".equals(role) || "ANONYMOUS".equals(role) || "SYSTEM".equals(role)) {
            throw new BusinessException("FORBIDDEN_ROLE", "Staff authentication required");
        }
        try {
            return Long.valueOf(actor.id());
        } catch (NumberFormatException e) {
            throw new BusinessException("FORBIDDEN", "Could not resolve staff identity");
        }
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private StaffUser requireStaff(Long id) {
        return staffUserRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("StaffUser", String.valueOf(id)));
    }

    /**
     * Guard: who may manage staff accounts — ADMIN (everyone), or the Recovery Head, the external recovery
     * agency's manager, who may create and run only their own Recovery Executives.
     */
    private void requireStaffManager() {
        String role = ActorContext.get().role();
        if (!"ADMIN".equals(role) && !isRecoveryHead()) {
            throw new BusinessException("FORBIDDEN_ROLE", "This action requires role ADMIN");
        }
    }

    private static boolean isRecoveryHead() {
        return StaffRole.RECOVERY_HEAD.name().equals(ActorContext.get().role());
    }

    /** A Recovery Head may only create, or set, the Recovery Executive role. */
    private static void requireManageableRole(StaffRole role) {
        if (isRecoveryHead() && role != StaffRole.RECOVERY_EXECUTIVE) {
            throw new BusinessException("FORBIDDEN_ROLE", "A Recovery Head can only manage Recovery Executives");
        }
    }

    /** The staff row, if the caller may manage it — for a Recovery Head only a Recovery Executive (else 404). */
    private StaffUser requireManageable(Long id) {
        StaffUser staff = requireStaff(id);
        if (isRecoveryHead() && staff.getRole() != StaffRole.RECOVERY_EXECUTIVE) {
            throw new ResourceNotFoundException("StaffUser", String.valueOf(id));
        }
        return staff;
    }
}
