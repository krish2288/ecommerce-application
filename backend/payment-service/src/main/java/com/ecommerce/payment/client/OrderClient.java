package com.ecommerce.payment.client;

import com.ecommerce.payment.dto.ApiResponse;
import com.ecommerce.payment.dto.OrderSummaryResponse;
import com.ecommerce.payment.exception.ResourceNotFoundException;
import com.ecommerce.payment.exception.ServiceUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Synchronous HTTP client for retrieving authoritative order details from Order Service.
 * Forwards the caller's verified Bearer JWT so Order Service enforces ownership without
 * relying on forged headers or elevated service tokens.
 */
@Component
public class OrderClient {

    private static final Logger logger = LoggerFactory.getLogger(OrderClient.class);
    private static final ParameterizedTypeReference<ApiResponse<OrderSummaryResponse>> ORDER_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {};

    private final RestClient restClient;

    public OrderClient(
            RestClient.Builder restClientBuilder,
            @Value("${services.order.url:http://localhost:8084}") String orderServiceUrl) {
        this.restClient = restClientBuilder.baseUrl(orderServiceUrl).build();
    }

    /**
     * Fetches the current trusted order state using the authenticated customer's Bearer token.
     */
    public OrderSummaryResponse getOrderById(Long orderId, String bearerToken) {
        String authHeader = (bearerToken != null && bearerToken.startsWith("Bearer "))
                ? bearerToken
                : "Bearer " + bearerToken;
        try {
            ApiResponse<OrderSummaryResponse> response = restClient.get()
                    .uri("/api/orders/{id}", orderId)
                    .header(HttpHeaders.AUTHORIZATION, authHeader)
                    .retrieve()
                    .body(ORDER_RESPONSE_TYPE);

            if (response == null || !response.isSuccess() || response.getData() == null) {
                throw new ServiceUnavailableException(
                        "Order service returned an invalid order payload",
                        "ORDER_SERVICE_UNAVAILABLE");
            }
            return response.getData();
        } catch (HttpClientErrorException.NotFound ex) {
            throw new ResourceNotFoundException("Order not found with id: " + orderId, "ORDER_NOT_FOUND");
        } catch (HttpClientErrorException.Forbidden ex) {
            throw new AccessDeniedException("You are not authorized to pay for this order");
        } catch (HttpClientErrorException.Unauthorized ex) {
            throw new ServiceUnavailableException("Order service rejected caller credentials", "ORDER_AUTH_FAILED", ex);
        } catch (RestClientException ex) {
            logger.warn("Order service lookup failed for orderId={}: {}", orderId, ex.getMessage());
            throw new ServiceUnavailableException(
                    "Order service is currently unavailable",
                    "ORDER_SERVICE_UNAVAILABLE",
                    ex);
        }
    }
}
