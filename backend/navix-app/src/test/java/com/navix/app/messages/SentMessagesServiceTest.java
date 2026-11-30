package com.navix.app.messages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.navix.common.exception.BusinessException;
import com.navix.common.notification.NotificationChannel;
import com.navix.common.notification.RecipientType;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.storage.DocumentStoragePort;
import com.navix.loan.service.CustomerService;
import com.navix.notification.catalog.NotificationType;
import com.navix.notification.channel.DeliveryStatus;
import com.navix.notification.email.EmailAttachmentArchive;
import com.navix.notification.entity.Notification;
import com.navix.notification.entity.NotificationDelivery;
import com.navix.notification.repository.NotificationDeliveryRepository;
import com.navix.notification.repository.NotificationRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SentMessagesServiceTest {

    private static final String FILES = "[{\"fileName\":\"DhanBoost-NOC-41.pdf\",\"contentType\":\"application/pdf\","
            + "\"sizeBytes\":4096,\"sha256\":\"ab12\",\"s3Key\":\"notifications/5/DhanBoost-NOC-41.pdf\"}]";

    private final NotificationRepository notifications = mock(NotificationRepository.class);
    private final NotificationDeliveryRepository deliveries = mock(NotificationDeliveryRepository.class);
    private final DocumentStoragePort storage = mock(DocumentStoragePort.class);
    private final SentMessagesService service = new SentMessagesService(mock(CustomerService.class), notifications,
            deliveries, new EmailAttachmentArchive(storage, new ObjectMapper()), storage);

    private Notification notification;
    private NotificationDelivery email;

    @BeforeEach
    void setUp() {
        ActorContext.set(new CurrentActor("3", "Meera", "COLLECTION_HEAD", null));
        notification = new Notification();
        notification.setId(5L);
        notification.setRecipientType(RecipientType.BORROWER);
        notification.setRecipientId(7L);
        notification.setType(NotificationType.LOAN_NOC_ISSUED);
        notification.setTitle("No Objection Certificate (NOC) issued");
        notification.setBody("…");
        email = new NotificationDelivery();
        email.setId(11L);
        email.setNotificationId(5L);
        email.setChannel(NotificationChannel.EMAIL);
        email.setStatus(DeliveryStatus.SENT);
        email.setAttachments(FILES);
    }

    @AfterEach
    void clear() {
        ActorContext.clear();
    }

    @Test
    void listsWhatWasSentWithTheFilesEachEmailCarried() {
        when(notifications.findByRecipientTypeAndRecipientIdOrderByCreatedAtDesc(eq(RecipientType.BORROWER), eq(7L), any()))
                .thenReturn(List.of(notification));
        when(deliveries.findByNotificationIdInOrderByIdAsc(List.of(5L))).thenReturn(List.of(email));

        var sent = service.list(7L);

        assertThat(sent).singleElement().satisfies(m -> {
            assertThat(m.type()).isEqualTo("LOAN_NOC_ISSUED");
            assertThat(m.deliveries()).singleElement().satisfies(d -> {
                assertThat(d.channel()).isEqualTo("EMAIL");
                assertThat(d.attachments()).singleElement().satisfies(a -> {
                    assertThat(a.fileName()).isEqualTo("DhanBoost-NOC-41.pdf");
                    assertThat(a.copyKept()).isTrue();
                });
            });
        });
    }

    @Test
    void downloadsTheKeptCopyOnlyForThatCustomersOwnMessage() {
        when(deliveries.findById(11L)).thenReturn(Optional.of(email));
        when(notifications.findById(5L)).thenReturn(Optional.of(notification));
        when(storage.presignDownload("notifications/5/DhanBoost-NOC-41.pdf")).thenReturn("https://s3.test/noc");

        assertThat(service.attachmentUrl(7L, 11L, 0)).isEqualTo("https://s3.test/noc");
        // Another customer's id cannot reach this delivery.
        assertThatThrownBy(() -> service.attachmentUrl(8L, 11L, 0)).isInstanceOf(BusinessException.class);
    }

    @Test
    void aDsaCannotRead() {
        ActorContext.set(new CurrentActor("9", "Agent", "DSA", null));
        assertThatThrownBy(() -> service.list(7L)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("FORBIDDEN_ROLE");
    }
}
