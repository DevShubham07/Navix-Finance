package com.navix.app.messages;

import com.navix.common.exception.BusinessException;
import com.navix.common.notification.RecipientType;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.storage.DocumentStoragePort;
import com.navix.loan.service.CustomerService;
import com.navix.notification.email.EmailAttachmentArchive;
import com.navix.notification.email.EmailAttachmentArchive.StoredAttachment;
import com.navix.notification.entity.Notification;
import com.navix.notification.entity.NotificationDelivery;
import com.navix.notification.repository.NotificationDeliveryRepository;
import com.navix.notification.repository.NotificationRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Everything the software sent one customer — in-app, SMS, e-mail, WhatsApp — newest first, with each
 * channel's delivery outcome and, for an e-mail, the exact files it carried (V107). Read by the
 * Customer 360 Communication tab. Same audience as the rest of Customer 360: any staff role but DSA,
 * within the caller's customer scope ({@link CustomerService#assertVisible}).
 */
@Service
@RequiredArgsConstructor
public class SentMessagesService {

    /** The tab shows the most recent messages; older ones stay in the table. */
    static final int LIMIT = 200;

    private final CustomerService customerService;
    private final NotificationRepository notifications;
    private final NotificationDeliveryRepository deliveries;
    private final EmailAttachmentArchive attachmentArchive;
    private final DocumentStoragePort storage;

    public record AttachmentView(int index, String fileName, String contentType, long sizeBytes, String sha256,
                                 boolean copyKept) {
    }

    public record DeliveryView(Long id, String channel, String address, String status, String error,
                               Instant createdAt, Instant updatedAt, List<AttachmentView> attachments) {
    }

    public record SentMessageView(Long id, String type, String title, String body, Instant createdAt,
                                  Long applicationId, Long loanId, List<DeliveryView> deliveries) {
    }

    @Transactional(readOnly = true)
    public List<SentMessageView> list(Long customerId) {
        requireStaff();
        customerService.assertVisible(customerId);
        List<Notification> sent = notifications.findByRecipientTypeAndRecipientIdOrderByCreatedAtDesc(
                RecipientType.BORROWER, customerId, PageRequest.of(0, LIMIT));
        if (sent.isEmpty()) {
            return List.of();
        }
        Map<Long, List<NotificationDelivery>> byNotification = deliveries
                .findByNotificationIdInOrderByIdAsc(sent.stream().map(Notification::getId).toList()).stream()
                .collect(Collectors.groupingBy(NotificationDelivery::getNotificationId));
        return sent.stream().map(n -> new SentMessageView(n.getId(), n.getType() == null ? null : n.getType().name(),
                n.getTitle(), n.getBody(), n.getCreatedAt(), n.getApplicationId(), n.getLoanId(),
                byNotification.getOrDefault(n.getId(), List.of()).stream().map(this::view).toList())).toList();
    }

    /**
     * A short-lived download link to the kept copy of one e-mailed file — the exact bytes the customer
     * received. {@code ATTACHMENT_NOT_KEPT} when the copy could not be stored at send time.
     */
    @Transactional(readOnly = true)
    public String attachmentUrl(Long customerId, Long deliveryId, int index) {
        requireStaff();
        customerService.assertVisible(customerId);
        NotificationDelivery d = deliveries.findById(deliveryId)
                .orElseThrow(() -> new BusinessException("NOT_FOUND", "No such message"));
        Notification n = notifications.findById(d.getNotificationId())
                .filter(x -> x.getRecipientType() == RecipientType.BORROWER && customerId.equals(x.getRecipientId()))
                .orElseThrow(() -> new BusinessException("NOT_FOUND", "No such message"));
        List<StoredAttachment> files = attachmentArchive.read(d.getAttachments());
        if (n.getId() == null || index < 0 || index >= files.size()) {
            throw new BusinessException("NOT_FOUND", "No such attachment");
        }
        String key = files.get(index).s3Key();
        if (key == null) {
            throw new BusinessException("ATTACHMENT_NOT_KEPT", "No copy of this file was kept when it was sent");
        }
        return storage.presignDownload(key);
    }

    private DeliveryView view(NotificationDelivery d) {
        List<StoredAttachment> files = attachmentArchive.read(d.getAttachments());
        List<AttachmentView> attachments = new java.util.ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            StoredAttachment a = files.get(i);
            attachments.add(new AttachmentView(i, a.fileName(), a.contentType(), a.sizeBytes(), a.sha256(),
                    a.s3Key() != null));
        }
        return new DeliveryView(d.getId(), d.getChannel() == null ? null : d.getChannel().name(), d.getAddress(),
                d.getStatus() == null ? null : d.getStatus().name(), d.getError(), d.getCreatedAt(), d.getUpdatedAt(),
                attachments);
    }

    /** Same semantics as CustomerController.requireStaff — DSA is an exclusion, not an absence. */
    private static void requireStaff() {
        CurrentActor actor = ActorContext.get();
        String role = actor == null ? null : actor.role();
        if (role == null || "BORROWER".equals(role) || "ANONYMOUS".equals(role)) {
            throw new BusinessException("FORBIDDEN_ROLE", "Staff role required");
        }
        if ("DSA".equals(role)) {
            throw new BusinessException("FORBIDDEN_ROLE", "DSAs cannot view customer data");
        }
    }
}
