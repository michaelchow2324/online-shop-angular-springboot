package com.yourstore.online_store_api.inventory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yourstore.online_store_api.notification.OrderPlacedEvent;
import com.yourstore.online_store_api.notification.OrderPlacedItem;
import com.yourstore.online_store_api.product.ProductRepository;

@Component
public class OrderPlacedConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderPlacedConsumer.class);
    private static final String DLQ_TOPIC = "order-events-dlq";

    private final ProcessedEventRepository processedEvents;
    private final ProductRepository productRepository;
    private final ObjectMapper objectMapper;
    private final KafkaTemplate<String, String> kafkaTemplate;

    OrderPlacedConsumer(
            ProcessedEventRepository processedEvents,
            ProductRepository productRepository,
            ObjectMapper objectMapper,
            KafkaTemplate<String, String> kafkaTemplate) {
        this.processedEvents = processedEvents;
        this.productRepository = productRepository;
        this.objectMapper = objectMapper;
        this.kafkaTemplate = kafkaTemplate;
    }

    @KafkaListener(topics = "order-events", groupId = "inventory-service")
    @Transactional
    public void onOrderPlaced(String payload, Acknowledgment ack) {
        OrderPlacedEvent event;
        try {
            event = objectMapper.readValue(payload, OrderPlacedEvent.class);
        } catch (JsonProcessingException ex) {
            log.error("Poison message on order-events — sending to DLQ: {}", ex.getMessage());
            kafkaTemplate.send(DLQ_TOPIC, payload);
            ack.acknowledge();
            return;
        }

        if (processedEvents.existsById(event.eventId())) {
            log.info("duplicate OrderPlaced {} for order {} — skip", event.eventId(), event.orderId());
            ack.acknowledge();
            return;
        }

        for (OrderPlacedItem item : event.items()) {
            if (item.productId() == null || item.quantity() <= 0) {
                log.error("Invalid line on event {} — DLQ", event.eventId());
                kafkaTemplate.send(DLQ_TOPIC, String.valueOf(event.orderId()), payload);
                ack.acknowledge();
                return;
            }
        }

        try {
            for (OrderPlacedItem item : event.items()) {
                int updated = productRepository.decrementStockIfAvailable(
                        item.productId(), item.quantity());
                if (updated == 0) {
                    throw new IllegalStateException(
                            "Insufficient stock for product " + item.productId());
                }
            }
            processedEvents.save(new ProcessedEvent(event.eventId(), event.orderId()));
            ack.acknowledge();
            log.info("Processed OrderPlaced eventId={} orderId={}", event.eventId(), event.orderId());
        } catch (IllegalStateException ex) {
            // Caught inside the method, so mark rollback explicitly or stock sticks.
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("{} on event {} order {} — DLQ", ex.getMessage(), event.eventId(), event.orderId());
            kafkaTemplate.send(DLQ_TOPIC, String.valueOf(event.orderId()), payload);
            ack.acknowledge();
        }
    }
}