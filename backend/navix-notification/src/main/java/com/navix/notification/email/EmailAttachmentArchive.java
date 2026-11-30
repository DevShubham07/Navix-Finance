package com.navix.notification.email;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.navix.common.storage.DocumentStoragePort;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Keeps the exact files an e-mail carried (V107). Before an e-mail with attachments is sent, each file
 * is copied to S3 under {@code notifications/<notification id>/<file name>} — a copy nothing ever
 * overwrites, unlike the refreshed letter in the customer's Documents — and described (name, type,
 * size, SHA-256, S3 key) in the JSON stored on the delivery row. That is the answer to "which document
 * did the customer receive?", even if the letter is regenerated later.
 *
 * <p>Fail-open: a storage failure is logged and recorded with a null key; the e-mail still goes.
 */
@Component
public class EmailAttachmentArchive {

    private static final Logger log = LoggerFactory.getLogger(EmailAttachmentArchive.class);

    /** One file as recorded on {@code notification_delivery.attachments}. */
    public record StoredAttachment(String fileName, String contentType, long sizeBytes, String sha256,
                                   String s3Key) {
    }

    private final DocumentStoragePort storage;
    private final ObjectMapper json;

    public EmailAttachmentArchive(DocumentStoragePort storage, ObjectMapper json) {
        this.storage = storage;
        this.json = json;
    }

    /** Copy every attachment and return the JSON for the delivery row (null when there are none). */
    public String archive(Long notificationId, List<EmailAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return null;
        }
        List<StoredAttachment> stored = new ArrayList<>();
        for (EmailAttachment a : attachments) {
            byte[] bytes = a.content() == null ? new byte[0] : a.content();
            String key = "notifications/" + notificationId + "/" + safeName(a.filename());
            try {
                storage.store(key, bytes, a.contentType());
            } catch (RuntimeException e) {
                log.warn("Could not keep a copy of attachment {} of notification {}: {}", a.filename(),
                        notificationId, e.toString());
                key = null;
            }
            stored.add(new StoredAttachment(a.filename(), a.contentType(), bytes.length, sha256(bytes), key));
        }
        return write(stored);
    }

    /** Parse a delivery row's JSON back; an empty list for null or unreadable JSON. */
    public List<StoredAttachment> read(String attachmentsJson) {
        if (attachmentsJson == null || attachmentsJson.isBlank()) {
            return List.of();
        }
        try {
            return List.of(json.readValue(attachmentsJson, StoredAttachment[].class));
        } catch (JsonProcessingException e) {
            log.warn("Unreadable notification attachments JSON: {}", e.getMessage());
            return List.of();
        }
    }

    private String write(List<StoredAttachment> stored) {
        try {
            return json.writeValueAsString(stored);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise attachment record", e);
        }
    }

    /** File names come from our own code, but keep the S3 key to a plain segment regardless. */
    private static String safeName(String fileName) {
        String name = fileName == null || fileName.isBlank() ? "attachment" : fileName;
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
