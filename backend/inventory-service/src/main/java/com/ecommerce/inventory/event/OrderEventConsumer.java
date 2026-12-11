package com.ecommerce.inventory.event;

import com.ecommerce.inventory.exception.InsufficientInventoryException;
import com.ecommerce.inventory.exception.InvalidRequestException;
import com.ecommerce.inventory.exception.InvalidReservationStateException;
import com.ecommerce.inventory.exception.ResourceNotFoundException;
import com.ecommerce.inventory.service.InventoryService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Consumes order lifecycle events from {@code order-events} and updates stock reservations.
 * Offsets are acknowledged only after the database transaction finishes cleanly.
 */
@Component
public class OrderEventConsumer {

    private static final Logger logger = LoggerFactory.getLogger(OrderEventConsumer.class);

    private final InventoryService inventoryService;
    private final InventoryEventProducer eventProducer;
    private final ObjectMapper objectMapper;

    public OrderEventConsumer(
            InventoryService inventoryService,
            InventoryEventProducer eventProducer,
            ObjectMapper objectMapper) {
        this.inventoryService = inventoryService;
        this.eventProducer = eventProducer;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = "order-events", groupId = "inventory-service-group")
    public void handleOrderEvent(String message, Acknowledgment acknowledgment) {
        JsonNode event;
        try {
            event = objectMapper.readTree(message);
        } catch (JsonProcessingException ex) {
            logger.warn("Discarding malformed JSON order event: {}", ex.getMessage());
            acknowledgment.acknowledge();
            return;
        }

        String eventType = textOrNull(event, "eventType");
        if (eventType == null) {
            logger.warn("Discarding order event without eventType");
            acknowledgment.acknowledge();
            return;
        }

        switch (eventType) {
            case "ORDER_CREATED" -> handleOrderCreated(event);
            case "ORDER_CANCELLED" -> handleOrderCancelled(event);
            default -> logger.debug("Ignoring unsupported order eventType={}", eventType);
        }

        // Acknowledge only after DB mutations (and failure/success handling) complete.
        acknowledgment.acknowledge();
    }

    private void handleOrderCreated(JsonNode event) {
        Long orderId = longOrNull(event, "orderId");
        Long productId = longOrNull(event, "productId");
        Integer quantity = intOrNull(event, "quantity");
        Long customerId = longOrNull(event, "customerId");

        if (orderId == null || productId == null || quantity == null || quantity < 1) {
            logger.warn("Discarding invalid ORDER_CREATED payload: orderId={}, productId={}, quantity={}",
                    orderId, productId, quantity);
            return;
        }

        try {
            InventoryService.ReservationOutcome outcome =
                    inventoryService.reserveInventory(productId, quantity, orderId, null);
            if (outcome.newlyReserved()) {
                eventProducer.publishInventoryReservedEvent(orderId, productId, quantity, customerId);
            }
        } catch (InsufficientInventoryException | ResourceNotFoundException | InvalidRequestException
                 | InvalidReservationStateException ex) {
            // Domain rejections should not be retried infinitely; notify downstream order handling once.
            logger.warn("Stock reservation failed for orderId={}: {}", orderId, ex.getMessage());
            eventProducer.publishInventoryFailedEvent(orderId, productId, quantity, customerId, ex.getMessage());
        }
    }

    private void handleOrderCancelled(JsonNode event) {
        Long orderId = longOrNull(event, "orderId");
        Long productId = longOrNull(event, "productId");
        Integer quantity = intOrNull(event, "quantity");

        if (orderId == null || productId == null || quantity == null || quantity < 1) {
            logger.warn("Discarding invalid ORDER_CANCELLED payload: orderId={}, productId={}, quantity={}",
                    orderId, productId, quantity);
            return;
        }

        try {
            boolean newlyReleased = inventoryService.releaseInventory(productId, quantity, orderId, null);
            if (newlyReleased) {
                eventProducer.publishInventoryReleasedEvent(orderId, productId, quantity);
            }
        } catch (ResourceNotFoundException | InvalidReservationStateException | InvalidRequestException ex) {
            logger.warn("Skipping stock release for orderId={}: {}", orderId, ex.getMessage());
        }
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return (value != null && value.isTextual() && !value.asText().isBlank()) ? value.asText() : null;
    }

    private Long longOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return (value != null && value.canConvertToLong()) ? value.asLong() : null;
    }

    private Integer intOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return (value != null && value.canConvertToInt()) ? value.asInt() : null;
    }
}
