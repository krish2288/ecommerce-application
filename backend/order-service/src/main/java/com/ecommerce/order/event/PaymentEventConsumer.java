package com.ecommerce.order.event;

import com.ecommerce.order.service.OrderService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * Consumes payment outcomes from {@code payment-events} and applies idempotent order
 * confirmation or inventory compensation transitions.
 */
@Component
public class PaymentEventConsumer {

    private static final Logger logger = LoggerFactory.getLogger(PaymentEventConsumer.class);

    private final OrderService orderService;
    private final ObjectMapper objectMapper;

    public PaymentEventConsumer(OrderService orderService, ObjectMapper objectMapper) {
        this.orderService = orderService;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = "payment-events", groupId = "order-service-group")
    public void handlePaymentEvent(String message, Acknowledgment acknowledgment) {
        JsonNode event;
        try {
            event = objectMapper.readTree(message);
        } catch (JsonProcessingException ex) {
            logger.warn("Discarding malformed JSON payment event: {}", ex.getMessage());
            acknowledgment.acknowledge();
            return;
        }

        String eventType = textOrNull(event, "eventType");
        Long orderId = longOrNull(event, "orderId");

        if (eventType == null || orderId == null) {
            logger.warn("Discarding payment event missing eventType or orderId: eventType={}, orderId={}",
                    eventType, orderId);
            acknowledgment.acknowledge();
            return;
        }

        switch (eventType) {
            case "PAYMENT_COMPLETED" -> {
                String paymentRef = textOrNull(event, "paymentReference");
                BigDecimal amount = decimalOrNull(event, "amount");
                orderService.handlePaymentCompleted(orderId, paymentRef, amount);
            }
            case "PAYMENT_FAILED" -> {
                String paymentRef = textOrNull(event, "paymentReference");
                String failureReason = textOrNull(event, "failureReason");
                orderService.handlePaymentFailed(orderId, paymentRef, failureReason);
            }
            default -> logger.debug("Ignoring unsupported payment eventType={}", eventType);
        }

        acknowledgment.acknowledge();
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return (value != null && !value.isNull() && value.isTextual()) ? value.asText() : null;
    }

    private Long longOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return (value != null && value.canConvertToLong()) ? value.asLong() : null;
    }

    private BigDecimal decimalOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isNumber()) {
            return value.decimalValue();
        }
        if (value.isTextual()) {
            try {
                return new BigDecimal(value.asText().trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }
}
