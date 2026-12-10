package com.yourstore.online_store_api.notification;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yourstore.online_store_api.order.ShopOrder;
import com.yourstore.online_store_api.order.ShopOrderItem;
import com.yourstore.online_store_api.order.ShopOrderRepository;

@Component
public class OrderPlacedKafkaPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderPlacedKafkaPublisher.class);
    private static final String TOPIC = "order-events";

    private final ShopOrderRepository orderRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    OrderPlacedKafkaPublisher(
            ShopOrderRepository orderRepository,
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper) {
        this.orderRepository = orderRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public void onPaid(OrderPaidEvent paid) {
        try {
            orderRepository.findByIdWithItems(paid.orderId()).ifPresentOrElse(
                    this::publish,
                    () -> log.warn("OrderPaidEvent: order {} not found — skip Kafka publish", paid.orderId()));
        } catch (Exception ex) {
            // Same rule as email: publish failure must not fail payment.
            log.error("Failed Kafka publish for order {}: {}", paid.orderId(), ex.getMessage(), ex);
        }
    }

    private void publish(ShopOrder order) {
        String eventId = UUID.randomUUID().toString();
        List<OrderPlacedItem> items = order.getItems().stream()
                .map(this::toItem)
                .toList();
        OrderPlacedEvent event = new OrderPlacedEvent(
                eventId,
                order.getId(),
                items,
                order.getSubtotal(),
                order.getTotal(),
                order.getPaidAt());
        try {
            String json = objectMapper.writeValueAsString(event);
            kafkaTemplate.send(TOPIC, String.valueOf(order.getId()), json);
            log.info("Published OrderPlaced eventId={} orderId={} to {}", eventId, order.getId(), TOPIC);
        } catch (Exception ex) {
            log.error("Failed to serialise/send OrderPlaced for order {}: {}",
                    order.getId(), ex.getMessage(), ex);
        }
    }

    private OrderPlacedItem toItem(ShopOrderItem item) {
        return new OrderPlacedItem(
                item.getProductId(),
                item.getQuantity() == null ? 0 : item.getQuantity(),
                item.getUnitPrice());
    }
}
