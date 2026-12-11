package com.ecommerce.notification.template;

import com.ecommerce.notification.entity.Notification;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Renders concise, plain-text notification titles and bodies strictly from verified event fields.
 * Never outputs raw HTML, sensitive payment credentials, or unverified claims about downstream state.
 */
@Component
public class NotificationTemplateRenderer {

    private static final int MAX_REASON_LENGTH = 240;

    public RenderedContent renderOrderPlaced(Long orderId, String orderNumber) {
        String label = formatOrderLabel(orderId, orderNumber);
        return new RenderedContent(
                "Order Placed",
                "Your order " + label + " has been placed and is awaiting inventory and payment processing.");
    }

    public RenderedContent renderOrderStatusUpdate(
            Notification.NotificationType type,
            Long orderId,
            String orderNumber) {
        String label = formatOrderLabel(orderId, orderNumber);
        return switch (type) {
            case ORDER_CONFIRMED -> new RenderedContent(
                    "Order Confirmed",
                    "Your order " + label + " has been confirmed.");
            case ORDER_PROCESSING -> new RenderedContent(
                    "Order In Progress",
                    "Your order " + label + " is currently being prepared.");
            case ORDER_SHIPPED -> new RenderedContent(
                    "Order Shipped",
                    "Your order " + label + " has been shipped.");
            case ORDER_OUT_FOR_DELIVERY -> new RenderedContent(
                    "Out for Delivery",
                    "Your order " + label + " is out for delivery.");
            case ORDER_DELIVERED -> new RenderedContent(
                    "Order Delivered",
                    "Your order " + label + " has been delivered.");
            case ORDER_CANCELLED -> new RenderedContent(
                    "Order Cancelled",
                    "Your order " + label + " has been cancelled.");
            case ORDER_FAILED -> new RenderedContent(
                    "Order Could Not Be Completed",
                    "Your order " + label + " could not be completed.");
            default -> new RenderedContent(
                    "Order Update",
                    "There is a status update for your order " + label + ".");
        };
    }

    public RenderedContent renderPaymentSuccess(
            Long orderId,
            String paymentReference,
            BigDecimal amount,
            String currency) {
        String orderLabel = formatOrderLabel(orderId, null);
        String amountPart = formatAmount(amount, currency);
        String refPart = (paymentReference != null && !paymentReference.isBlank())
                ? " (" + sanitize(paymentReference, 50) + ")"
                : "";
        return new RenderedContent(
                "Simulated Payment Successful",
                "Your simulated payment" + refPart + amountPart + " for order " + orderLabel + " completed successfully.");
    }

    public RenderedContent renderPaymentFailed(Long orderId, String paymentReference, String failureReason) {
        String orderLabel = formatOrderLabel(orderId, null);
        String refPart = (paymentReference != null && !paymentReference.isBlank())
                ? " (" + sanitize(paymentReference, 50) + ")"
                : "";
        String reasonPart = (failureReason != null && !failureReason.isBlank())
                ? " Reason: " + sanitize(failureReason, MAX_REASON_LENGTH) + "."
                : "";
        return new RenderedContent(
                "Simulated Payment Failed",
                "Simulated payment" + refPart + " for order " + orderLabel + " was unsuccessful." + reasonPart);
    }

    public RenderedContent renderPaymentRefunded(
            Long orderId,
            String refundReference,
            BigDecimal refundAmount,
            String currency) {
        String orderLabel = formatOrderLabel(orderId, null);
        String amountPart = formatAmount(refundAmount, currency);
        String refPart = (refundReference != null && !refundReference.isBlank())
                ? " (ref " + sanitize(refundReference, 64) + ")"
                : "";
        return new RenderedContent(
                "Simulated Refund Processed",
                "A simulated refund" + amountPart + refPart + " has been processed for order " + orderLabel + ".");
    }

    public RenderedContent renderInventoryUnavailable(Long orderId, String reason) {
        String orderLabel = formatOrderLabel(orderId, null);
        String reasonPart = (reason != null && !reason.isBlank())
                ? " Reason: " + sanitize(reason, MAX_REASON_LENGTH) + "."
                : "";
        return new RenderedContent(
                "Item Out of Stock",
                "Requested stock could not be reserved for order " + orderLabel + "." + reasonPart);
    }

    private String formatOrderLabel(Long orderId, String orderNumber) {
        if (orderNumber != null && !orderNumber.isBlank()) {
            return sanitize(orderNumber, 50);
        }
        return orderId != null ? "#" + orderId : "N/A";
    }

    private String formatAmount(BigDecimal amount, String currency) {
        if (amount == null) {
            return "";
        }
        String formatted = amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
        String curr = (currency != null && !currency.isBlank()) ? " " + sanitize(currency, 6) : "";
        return " of " + formatted + curr;
    }

    private String sanitize(String value, int maxLen) {
        String cleaned = value.replaceAll("[\\p{Cntrl}&&[^\n\t]]", " ").trim();
        return cleaned.length() <= maxLen ? cleaned : cleaned.substring(0, maxLen);
    }

    public record RenderedContent(String title, String message) {}
}
