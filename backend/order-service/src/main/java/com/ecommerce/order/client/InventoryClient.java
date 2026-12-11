package com.ecommerce.order.client;

import com.ecommerce.order.dto.ApiResponse;
import com.ecommerce.order.exception.InvalidRequestException;
import com.ecommerce.order.exception.ResourceNotFoundException;
import com.ecommerce.order.exception.ServiceUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Synchronous HTTP client for pre-checking available stock in Inventory Service.
 * Authoritative stock reservations remain event-driven via Kafka {@code order-events}.
 */
@Component
public class InventoryClient {

    private static final Logger logger = LoggerFactory.getLogger(InventoryClient.class);
    private static final ParameterizedTypeReference<ApiResponse<Boolean>> AVAILABILITY_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {};

    private final RestClient restClient;

    public InventoryClient(
            RestClient.Builder restClientBuilder,
            @Value("${services.inventory.url:http://localhost:8083}") String inventoryServiceUrl) {
        this.restClient = restClientBuilder.baseUrl(inventoryServiceUrl).build();
    }

    /**
     * Checks whether Inventory Service currently reports enough uncommitted stock for the requested quantity.
     * Note: a positive check is advisory only; final stock reservation happens asynchronously in Inventory Service.
     *
     * @param productId target product identifier
     * @param quantity requested positive quantity
     * @return {@code true} if sufficient stock is currently available
     */
    public boolean checkAvailability(Long productId, int quantity) {
        try {
            ApiResponse<Boolean> response = restClient.get()
                    .uri("/api/inventory/check/{productId}?quantity={quantity}", productId, quantity)
                    .retrieve()
                    .body(AVAILABILITY_RESPONSE_TYPE);

            if (response == null || !response.isSuccess() || response.getData() == null) {
                throw new ServiceUnavailableException(
                        "Inventory service returned an invalid availability payload",
                        "INVENTORY_SERVICE_UNAVAILABLE");
            }
            return response.getData();
        } catch (HttpClientErrorException.NotFound ex) {
            throw new ResourceNotFoundException(
                    "Inventory record not found for product: " + productId,
                    "INVENTORY_NOT_FOUND");
        } catch (HttpClientErrorException.BadRequest ex) {
            throw new InvalidRequestException(
                    "Invalid stock availability check for product: " + productId,
                    "INVALID_QUANTITY");
        } catch (RestClientException ex) {
            logger.warn("Inventory availability check failed for productId={}: {}", productId, ex.getMessage());
            throw new ServiceUnavailableException(
                    "Inventory service is currently unavailable",
                    "INVENTORY_SERVICE_UNAVAILABLE",
                    ex);
        }
    }
}
