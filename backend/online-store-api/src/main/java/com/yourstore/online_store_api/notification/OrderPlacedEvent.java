package com.yourstore.online_store_api.notification;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record OrderPlacedEvent(
    String eventId,       // UUID, generated once per publish — the dedupe key
    Long orderId,
    List<OrderPlacedItem> items,  // productId, quantity, unitPrice
    BigDecimal subtotal,
    BigDecimal total,
    LocalDateTime paidAt
) {

}
