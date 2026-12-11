package com.ecommerce.order.client;

import com.ecommerce.order.dto.ApiResponse;
import com.ecommerce.order.dto.CatalogProductResponse;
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
 * Synchronous HTTP client for retrieving authoritative product metadata and pricing
 * from Catalog Service. Client-supplied prices are never accepted by Order Service.
 */
@Component
public class CatalogClient {

    private static final Logger logger = LoggerFactory.getLogger(CatalogClient.class);
    private static final ParameterizedTypeReference<ApiResponse<CatalogProductResponse>> PRODUCT_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {};

    private final RestClient restClient;

    public CatalogClient(
            RestClient.Builder restClientBuilder,
            @Value("${services.catalog.url:http://localhost:8082}") String catalogServiceUrl) {
        this.restClient = restClientBuilder.baseUrl(catalogServiceUrl).build();
    }

    /**
     * Fetches the current catalog state for a product.
     *
     * @param productId target product identifier
     * @return verified product metadata from Catalog Service
     * @throws ResourceNotFoundException if the product does not exist in Catalog Service
     * @throws ServiceUnavailableException if Catalog Service is unreachable, times out, or returns an unexpected response
     */
    public CatalogProductResponse getProductById(Long productId) {
        try {
            ApiResponse<CatalogProductResponse> response = restClient.get()
                    .uri("/api/products/{id}", productId)
                    .retrieve()
                    .body(PRODUCT_RESPONSE_TYPE);

            if (response == null || !response.isSuccess() || response.getData() == null) {
                throw new ServiceUnavailableException(
                        "Catalog service returned an invalid product payload",
                        "CATALOG_SERVICE_UNAVAILABLE");
            }
            return response.getData();
        } catch (HttpClientErrorException.NotFound ex) {
            throw new ResourceNotFoundException("Product not found with id: " + productId, "PRODUCT_NOT_FOUND");
        } catch (RestClientException ex) {
            logger.warn("Catalog service lookup failed for productId={}: {}", productId, ex.getMessage());
            throw new ServiceUnavailableException(
                    "Catalog service is currently unavailable",
                    "CATALOG_SERVICE_UNAVAILABLE",
                    ex);
        }
    }
}
