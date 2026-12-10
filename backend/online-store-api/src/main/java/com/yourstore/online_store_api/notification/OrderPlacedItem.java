package com.yourstore.online_store_api.notification;

import java.math.BigDecimal;

public record OrderPlacedItem(Long productId,
    int quantity,
    BigDecimal unitPrice) {

}
