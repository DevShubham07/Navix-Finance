package com.navix.app.messages;

import com.navix.app.messages.SentMessagesService.SentMessageView;
import com.navix.common.web.ApiResponse;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Customer 360 → Communication: what the software sent this customer, and the files e-mails carried. */
@RestController
@RequestMapping("/api/customers")
@RequiredArgsConstructor
public class SentMessagesController {

    private final SentMessagesService service;

    @GetMapping("/{customerId}/sent-messages")
    public ApiResponse<List<SentMessageView>> list(@PathVariable Long customerId) {
        return ApiResponse.ok(service.list(customerId));
    }

    @GetMapping("/{customerId}/sent-messages/deliveries/{deliveryId}/attachments/{index}")
    public ApiResponse<Map<String, String>> attachment(@PathVariable Long customerId, @PathVariable Long deliveryId,
                                                       @PathVariable int index) {
        return ApiResponse.ok(Map.of("url", service.attachmentUrl(customerId, deliveryId, index)));
    }
}
