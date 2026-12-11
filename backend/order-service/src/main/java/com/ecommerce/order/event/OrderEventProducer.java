package com.ecommerce.order.event;

import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.exception.ServiceUnavailableException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Publishes order lifecycle and inventory coordination events to {@code order-events}.
 *
 * <p>Inventory Service processes one distinct product per message keyed by {@code orderId},
 * so multi-item orders emit one {@code ORDER_CREATED} event per consolidated order line.
 * Database commits and Kafka sends are not atomic across systems; failed sends raise
 * {@link ServiceUnavailableException} so callers never observe false success.</p>
 */
@Component
public class OrderEventProducer {

    private static final Logger logger = LoggerFactory.getLogger(OrderEventProducer.class);
    public static final String TOPIC = "order-events";
    private static final long SEND_TIMEOUT_SECONDS = 5L;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public OrderEventProducer(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Emits one {@code ORDER_CREATED} reservation request per consolidated order item.
     */
    public void publishOrderCreated(Order order) {
        for (OrderItem item : order.getItems()) {
            Map<String, Object> event = new HashMap<>();
            event.put("eventId", UUID.randomUUID().toString());
            event.put("eventType", "ORDER_CREATED");
            event.put("timestamp", Instant.now().toString());
            event.put("orderId", order.getId());
            event.put("orderNumber", order.getOrderNumber());
            event.put("customerId", order.getCustomerId());
            event.put("productId", item.getProductId());
            event.put("quantity", item.getQuantity());
            event.put("finalAmount", order.getFinalAmount());

            sendBlocking(order.getId(), "ORDER_CREATED", event);
        }
    }

    /**
     * Emits an {@code ORDER_CANCELLED} compensation request to release reserved inventory
     * for a single product line within an order.
     */
    public void publishOrderCancelled(
            Long orderId,
            String orderNumber,
            Long customerId,
            Long productId,
            Integer quantity) {
        Map<String, Object> event = new HashMap<>();
        event.put("eventId", UUID.randomUUID().toString());
        event.put("eventType", "ORDER_CANCELLED");
        event.put("timestamp", Instant.now().toString());
        event.put("orderId", orderId);
        event.put("orderNumber", orderNumber);
        event.put("customerId", customerId);
        event.put("productId", productId);
        event.put("quantity", quantity);

        sendBlocking(orderId, "ORDER_CANCELLED", event);
    }

    /**
     * Emits downstream notification events for milestone order transitions (e.g., {@code ORDER_CONFIRMED}).
     */
    public void publishOrderStatusEvent(Order order, String eventType) {
        Map<String, Object> event = new HashMap<>();
        event.put("eventId", UUID.randomUUID().toString());
        event.put("eventType", eventType);
        event.put("timestamp", Instant.now().toString());
        event.put("orderId", order.getId());
        event.put("orderNumber", order.getOrderNumber());
        event.put("customerId", order.getCustomerId());
        event.put("orderStatus", order.getOrderStatus().name());
        event.put("paymentStatus", order.getPaymentStatus().name());
        event.put("finalAmount", order.getFinalAmount());

        sendBlocking(order.getId(), eventType, event);
    }

    private void sendBlocking(Long orderId, String eventType, Map<String, Object> event) {
        try {
            String payload = objectMapper.writeValueAsString(event);
            kafkaTemplate.send(TOPIC, String.valueOf(orderId), payload)
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            logger.info("Published {} event for orderId={}", eventType, orderId);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            logger.error("Interrupted while publishing {} event for orderId={}", eventType, orderId, ex);
            throw new ServiceUnavailableException(
                    "Interrupted while dispatching order event", "EVENT_PUBLISH_FAILED", ex);
        } catch (Exception ex) {
            logger.error("Failed to publish {} event for orderId={}: {}", eventType, orderId, ex.getMessage());
            throw new ServiceUnavailableException(
                    "Unable to publish order event to message broker", "EVENT_PUBLISH_FAILED", ex);
        }
    }
}
