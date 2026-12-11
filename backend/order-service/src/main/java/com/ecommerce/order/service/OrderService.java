package com.ecommerce.order.service;

import com.ecommerce.order.client.CatalogClient;
import com.ecommerce.order.client.InventoryClient;
import com.ecommerce.order.dto.CartDTO;
import com.ecommerce.order.dto.CatalogProductResponse;
import com.ecommerce.order.dto.OrderDTO;
import com.ecommerce.order.entity.Cart;
import com.ecommerce.order.entity.CartItem;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.event.OrderEventProducer;
import com.ecommerce.order.exception.InsufficientInventoryException;
import com.ecommerce.order.exception.InvalidRequestException;
import com.ecommerce.order.exception.OrderStateException;
import com.ecommerce.order.exception.ResourceNotFoundException;
import com.ecommerce.order.exception.ServiceUnavailableException;
import com.ecommerce.order.repository.CartRepository;
import com.ecommerce.order.repository.OrderItemRepository;
import com.ecommerce.order.repository.OrderRepository;
import com.ecommerce.order.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Coordinates shopping cart management, server-side checkout pricing/validation,
 * order lifecycle transitions, and inventory/payment Kafka event reconciliation.
 */
@Service
public class OrderService {

    private static final Logger logger = LoggerFactory.getLogger(OrderService.class);

    private static final BigDecimal TAX_RATE = new BigDecimal("0.18");
    private static final BigDecimal STANDARD_SHIPPING = new BigDecimal("9.99");
    private static final BigDecimal FREE_SHIPPING_THRESHOLD = new BigDecimal("100.00");
    private static final int MAX_ITEM_QUANTITY = 1000;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_REASON_LENGTH = 500;

    private static final Map<Order.OrderStatus, Set<Order.OrderStatus>> ALLOWED_TRANSITIONS;

    static {
        Map<Order.OrderStatus, Set<Order.OrderStatus>> transitions = new EnumMap<>(Order.OrderStatus.class);
        transitions.put(Order.OrderStatus.PENDING,
                EnumSet.of(Order.OrderStatus.CONFIRMED, Order.OrderStatus.CANCELLED, Order.OrderStatus.FAILED));
        transitions.put(Order.OrderStatus.CONFIRMED,
                EnumSet.of(Order.OrderStatus.PROCESSING, Order.OrderStatus.CANCELLED));
        transitions.put(Order.OrderStatus.PROCESSING,
                EnumSet.of(Order.OrderStatus.SHIPPED, Order.OrderStatus.CANCELLED));
        transitions.put(Order.OrderStatus.SHIPPED,
                EnumSet.of(Order.OrderStatus.OUT_FOR_DELIVERY));
        transitions.put(Order.OrderStatus.OUT_FOR_DELIVERY,
                EnumSet.of(Order.OrderStatus.DELIVERED));
        transitions.put(Order.OrderStatus.DELIVERED, EnumSet.noneOf(Order.OrderStatus.class));
        transitions.put(Order.OrderStatus.CANCELLED, EnumSet.noneOf(Order.OrderStatus.class));
        transitions.put(Order.OrderStatus.FAILED, EnumSet.noneOf(Order.OrderStatus.class));
        ALLOWED_TRANSITIONS = Collections.unmodifiableMap(transitions);
    }

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final CartRepository cartRepository;
    private final CatalogClient catalogClient;
    private final InventoryClient inventoryClient;
    private final OrderEventProducer orderEventProducer;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate requiresNewTransactionTemplate;

    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            CartRepository cartRepository,
            CatalogClient catalogClient,
            InventoryClient inventoryClient,
            OrderEventProducer orderEventProducer,
            PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.cartRepository = cartRepository;
        this.catalogClient = catalogClient;
        this.inventoryClient = inventoryClient;
        this.orderEventProducer = orderEventProducer;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ===================== Cart Operations =====================

    @Transactional(readOnly = true)
    public CartDTO getCart(Long customerId) {
        return cartRepository.findByCustomerId(customerId)
                .map(this::mapCartToDTO)
                .orElseGet(() -> emptyCartDTO(customerId));
    }

    /**
     * Adds a product to the authenticated customer's cart after verifying active catalog
     * pricing and advisory inventory availability outside any database write lock.
     */
    public CartDTO addToCart(Long customerId, CartDTO.AddItemRequest request) {
        Long productId = request.getProductId();
        int existingQty = cartRepository.findByCustomerId(customerId)
                .flatMap(cart -> cart.getItems().stream()
                        .filter(item -> item.getProductId().equals(productId))
                        .findFirst()
                        .map(CartItem::getQuantity))
                .orElse(0);

        int projectedQty = existingQty + request.getQuantity();
        if (projectedQty > MAX_ITEM_QUANTITY) {
            throw new InvalidRequestException(
                    "Total cart quantity for a single product cannot exceed " + MAX_ITEM_QUANTITY,
                    "QUANTITY_LIMIT_EXCEEDED");
        }

        CatalogProductResponse product = verifyActiveCatalogProduct(productId);
        verifyStockAvailable(productId, projectedQty, product.getName());
        BigDecimal unitPrice = resolveAuthoritativePrice(product);

        return transactionTemplate.execute(status -> {
            Cart cart = cartRepository.findByCustomerId(customerId)
                    .orElseGet(() -> {
                        Cart newCart = new Cart();
                        newCart.setCustomerId(customerId);
                        return newCart;
                    });

            Optional<CartItem> existingItem = cart.getItems().stream()
                    .filter(item -> item.getProductId().equals(productId))
                    .findFirst();

            if (existingItem.isPresent()) {
                CartItem item = existingItem.get();
                int updatedQty = item.getQuantity() + request.getQuantity();
                if (updatedQty > MAX_ITEM_QUANTITY) {
                    throw new InvalidRequestException(
                            "Total cart quantity for a single product cannot exceed " + MAX_ITEM_QUANTITY,
                            "QUANTITY_LIMIT_EXCEEDED");
                }
                item.setQuantity(updatedQty);
                item.setUnitPrice(unitPrice);
                item.setProductName(product.getName());
                item.setProductSku(product.getSku());
                item.setImageUrl(product.getImageUrl());
            } else {
                CartItem newItem = new CartItem();
                newItem.setProductId(product.getId());
                newItem.setProductName(product.getName());
                newItem.setProductSku(product.getSku());
                newItem.setUnitPrice(unitPrice);
                newItem.setQuantity(request.getQuantity());
                newItem.setImageUrl(product.getImageUrl());
                cart.addItem(newItem);
            }

            Cart saved = cartRepository.save(cart);
            return mapCartToDTO(saved);
        });
    }

    public CartDTO updateCartItem(Long customerId, Long productId, Integer quantity) {
        if (quantity != null && quantity == 0) {
            return removeFromCart(customerId, productId);
        }
        if (quantity == null || quantity < 0 || quantity > MAX_ITEM_QUANTITY) {
            throw new InvalidRequestException("Quantity must be between 0 and " + MAX_ITEM_QUANTITY, "INVALID_QUANTITY");
        }

        CatalogProductResponse product = verifyActiveCatalogProduct(productId);
        verifyStockAvailable(productId, quantity, product.getName());
        BigDecimal unitPrice = resolveAuthoritativePrice(product);

        return transactionTemplate.execute(status -> {
            Cart cart = cartRepository.findByCustomerId(customerId)
                    .orElseThrow(() -> new ResourceNotFoundException("Cart not found for customer: " + customerId, "CART_NOT_FOUND"));

            CartItem item = cart.getItems().stream()
                    .filter(ci -> ci.getProductId().equals(productId))
                    .findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException("Product not found in cart: " + productId, "CART_ITEM_NOT_FOUND"));

            item.setQuantity(quantity);
            item.setUnitPrice(unitPrice);
            item.setProductName(product.getName());
            item.setProductSku(product.getSku());
            item.setImageUrl(product.getImageUrl());

            Cart saved = cartRepository.save(cart);
            return mapCartToDTO(saved);
        });
    }

    @Transactional
    public CartDTO removeFromCart(Long customerId, Long productId) {
        Cart cart = cartRepository.findByCustomerId(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Cart not found for customer: " + customerId, "CART_NOT_FOUND"));

        cart.getItems().removeIf(item -> item.getProductId().equals(productId));
        Cart saved = cartRepository.save(cart);
        return mapCartToDTO(saved);
    }

    @Transactional
    public void clearCart(Long customerId) {
        cartRepository.findByCustomerId(customerId).ifPresent(cart -> {
            cart.getItems().clear();
            cartRepository.save(cart);
        });
    }

    // ===================== Order Creation & Idempotency =====================

    /**
     * Places a new order for the authenticated customer.
     *
     * <p>Duplicate product IDs are consolidated before validation so each product maps to
     * exactly one Inventory Service reservation key. Catalog prices and stock checks run
     * before acquiring any database transaction, and Kafka publication failures leave the
     * order marked with {@code failureReason} while propagating {@link ServiceUnavailableException}
     * so clients can safely retry with the same {@code idempotencyKey}.</p>
     */
    public OrderDTO createOrder(Long customerId, OrderDTO.CreateOrderRequest request, String headerIdempotencyKey) {
        String idempotencyKey = resolveIdempotencyKey(headerIdempotencyKey, request.getIdempotencyKey());
        String normalizedAddress = request.getShippingAddress().trim();

        boolean fromCart = request.getItems() == null || request.getItems().isEmpty();
        if (idempotencyKey != null) {
            Optional<Order> existingOpt = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
            if (existingOpt.isPresent()) {
                Order existing = existingOpt.get();
                Map<Long, Integer> replayQuantities = resolveReplayQuantities(customerId, request, fromCart, existing);
                String replayHash = computeRequestHash(normalizedAddress, replayQuantities);
                return handleIdempotentReplay(existing, replayHash);
            }
        }

        Map<Long, Integer> consolidatedQuantities = consolidateOrderItems(customerId, request, fromCart);
        String requestHash = computeRequestHash(normalizedAddress, consolidatedQuantities);

        // Verify product status, authoritative pricing, and current stock before opening a DB write transaction.
        List<VerifiedOrderLine> verifiedLines = new ArrayList<>(consolidatedQuantities.size());
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (Map.Entry<Long, Integer> entry : consolidatedQuantities.entrySet()) {
            Long productId = entry.getKey();
            int quantity = entry.getValue();
            CatalogProductResponse product = verifyActiveCatalogProduct(productId);
            verifyStockAvailable(productId, quantity, product.getName());

            BigDecimal unitPrice = resolveAuthoritativePrice(product);
            BigDecimal lineSubtotal = unitPrice.multiply(BigDecimal.valueOf(quantity))
                    .setScale(2, RoundingMode.HALF_UP);
            totalAmount = totalAmount.add(lineSubtotal);

            verifiedLines.add(new VerifiedOrderLine(
                    product.getId(), product.getName(), product.getSku(), quantity, unitPrice, lineSubtotal));
        }

        BigDecimal taxAmount = totalAmount.multiply(TAX_RATE).setScale(2, RoundingMode.HALF_UP);
        BigDecimal shippingAmount = totalAmount.compareTo(FREE_SHIPPING_THRESHOLD) >= 0
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : STANDARD_SHIPPING;
        BigDecimal finalAmount = totalAmount.add(taxAmount).add(shippingAmount).setScale(2, RoundingMode.HALF_UP);

        PersistenceResult result = persistNewOrder(
                customerId, normalizedAddress, idempotencyKey, requestHash,
                fromCart, totalAmount, taxAmount, shippingAmount, finalAmount, verifiedLines);

        if (result.replayDto() != null) {
            return result.replayDto();
        }

        Order savedOrder = result.savedOrder();
        try {
            orderEventProducer.publishOrderCreated(savedOrder);
        } catch (ServiceUnavailableException ex) {
            recordDispatchFailure(savedOrder.getId(), "Event broker unavailable while requesting inventory reservation");
            throw ex;
        }

        logger.info("Order created: orderNumber={}, customerId={}, items={}, finalAmount={}",
                savedOrder.getOrderNumber(), customerId, savedOrder.getItems().size(), savedOrder.getFinalAmount());
        return mapOrderToDTO(savedOrder);
    }

    private OrderDTO handleIdempotentReplay(Order existing, String incomingRequestHash) {
        if (existing.getRequestHash() != null && !existing.getRequestHash().equals(incomingRequestHash)) {
            throw new OrderStateException(
                    "Idempotency key has already been used for a different order payload",
                    "IDEMPOTENCY_CONFLICT");
        }
        // Recoverable retry: if initial Kafka dispatch failed, clear marker and retry publishing.
        if (existing.getOrderStatus() == Order.OrderStatus.PENDING
                && existing.getInventoryStatus() == Order.InventoryStatus.PENDING
                && existing.getFailureReason() != null) {
            orderEventProducer.publishOrderCreated(existing);
            Order cleared = requiresNewTransactionTemplate.execute(status -> {
                Order locked = orderRepository.findByIdForUpdate(existing.getId()).orElse(existing);
                locked.setFailureReason(null);
                return orderRepository.save(locked);
            });
            return mapOrderToDTO(cleared != null ? cleared : existing);
        }
        return mapOrderToDTO(existing);
    }

    private PersistenceResult persistNewOrder(
            Long customerId,
            String shippingAddress,
            String idempotencyKey,
            String requestHash,
            boolean fromCart,
            BigDecimal totalAmount,
            BigDecimal taxAmount,
            BigDecimal shippingAmount,
            BigDecimal finalAmount,
            List<VerifiedOrderLine> verifiedLines) {
        try {
            TxSaveOutcome outcome = transactionTemplate.execute(status -> {
                if (idempotencyKey != null) {
                    Optional<Order> existing = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
                    if (existing.isPresent()) {
                        return new TxSaveOutcome(existing.get(), true);
                    }
                }

                Order order = new Order();
                order.setOrderNumber(generateOrderNumber());
                order.setCustomerId(customerId);
                order.setTotalAmount(totalAmount.setScale(2, RoundingMode.HALF_UP));
                order.setTaxAmount(taxAmount);
                order.setShippingAmount(shippingAmount);
                order.setFinalAmount(finalAmount);
                order.setOrderStatus(Order.OrderStatus.PENDING);
                order.setPaymentStatus(Order.PaymentStatus.PENDING);
                order.setInventoryStatus(Order.InventoryStatus.PENDING);
                order.setShippingAddress(shippingAddress);
                order.setIdempotencyKey(idempotencyKey);
                order.setRequestHash(requestHash);

                for (VerifiedOrderLine line : verifiedLines) {
                    OrderItem item = new OrderItem();
                    item.setProductId(line.productId());
                    item.setProductName(line.productName());
                    item.setProductSku(line.productSku());
                    item.setQuantity(line.quantity());
                    item.setUnitPrice(line.unitPrice());
                    item.setSubtotal(line.subtotal());
                    item.setReservationStatus(OrderItem.ReservationStatus.PENDING);
                    order.addItem(item);
                }

                Order persisted = orderRepository.saveAndFlush(order);
                if (fromCart) {
                    cartRepository.findByCustomerId(customerId).ifPresent(cart -> {
                        cart.getItems().clear();
                        cartRepository.save(cart);
                    });
                }
                return new TxSaveOutcome(persisted, false);
            });

            if (outcome == null) {
                throw new IllegalStateException("Order persistence returned null");
            }
            if (outcome.existingReplay()) {
                return new PersistenceResult(null, handleIdempotentReplay(outcome.order(), requestHash));
            }
            return new PersistenceResult(outcome.order(), null);
        } catch (DataIntegrityViolationException ex) {
            if (idempotencyKey != null) {
                Order existing = orderRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey)
                        .orElseThrow(() -> ex);
                return new PersistenceResult(null, handleIdempotentReplay(existing, requestHash));
            }
            throw ex;
        }
    }

    private void recordDispatchFailure(Long orderId, String reason) {
        try {
            requiresNewTransactionTemplate.executeWithoutResult(status ->
                    orderRepository.findByIdForUpdate(orderId).ifPresent(order -> {
                        order.setFailureReason(truncateReason(reason));
                        orderRepository.save(order);
                    }));
        } catch (Exception ex) {
            logger.error("Could not persist dispatch failure marker for orderId={}: {}", orderId, ex.getMessage());
        }
    }

    // ===================== Order Queries =====================

    @Transactional(readOnly = true)
    public OrderDTO getOrderById(Long orderId, AuthenticatedUser currentUser) {
        Order order = orderRepository.findWithItemsById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId, "ORDER_NOT_FOUND"));
        enforceOrderOwnership(order, currentUser);
        return mapOrderToDTO(order);
    }

    @Transactional(readOnly = true)
    public OrderDTO getOrderByNumber(String orderNumber, AuthenticatedUser currentUser) {
        Order order = orderRepository.findWithItemsByOrderNumber(orderNumber)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderNumber, "ORDER_NOT_FOUND"));
        enforceOrderOwnership(order, currentUser);
        return mapOrderToDTO(order);
    }

    @Transactional(readOnly = true)
    public List<OrderDTO.OrderItemDTO> getOrderItems(Long orderId, AuthenticatedUser currentUser) {
        return getOrderById(orderId, currentUser).getItems();
    }

    @Transactional(readOnly = true)
    public Page<OrderDTO> getCustomerOrders(Long customerId, int page, int size, AuthenticatedUser currentUser) {
        if (!currentUser.isAdmin() && !customerId.equals(currentUser.getUserId())) {
            throw new AccessDeniedException("You are not authorized to view orders for another customer");
        }
        validatePagination(page, size);
        Page<Order> orders = orderRepository.findByCustomerIdOrderByCreatedAtDesc(customerId, PageRequest.of(page, size));
        return mapPagedOrdersWithBatchItems(orders);
    }

    @Transactional(readOnly = true)
    public Page<OrderDTO> getAllOrders(int page, int size) {
        validatePagination(page, size);
        Page<Order> orders = orderRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(page, size));
        return mapPagedOrdersWithBatchItems(orders);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getDashboardStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalOrders", orderRepository.count());
        stats.put("pendingOrders", orderRepository.countByOrderStatus(Order.OrderStatus.PENDING));
        stats.put("confirmedOrders", orderRepository.countByOrderStatus(Order.OrderStatus.CONFIRMED));
        stats.put("processingOrders", orderRepository.countByOrderStatus(Order.OrderStatus.PROCESSING));
        stats.put("shippedOrders", orderRepository.countByOrderStatus(Order.OrderStatus.SHIPPED));
        stats.put("deliveredOrders", orderRepository.countByOrderStatus(Order.OrderStatus.DELIVERED));
        stats.put("cancelledOrders", orderRepository.countByOrderStatus(Order.OrderStatus.CANCELLED));
        stats.put("failedOrders", orderRepository.countByOrderStatus(Order.OrderStatus.FAILED));
        return stats;
    }

    // ===================== Order Lifecycle & Cancellation =====================

    @Transactional
    public OrderDTO cancelOrder(Long orderId, AuthenticatedUser currentUser) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId, "ORDER_NOT_FOUND"));
        enforceOrderOwnership(order, currentUser);

        if (order.getOrderStatus() != Order.OrderStatus.PENDING
                && order.getOrderStatus() != Order.OrderStatus.CONFIRMED) {
            throw new OrderStateException(
                    "Cannot cancel order in status: " + order.getOrderStatus(),
                    "ORDER_CANNOT_BE_CANCELLED");
        }

        order.setOrderStatus(Order.OrderStatus.CANCELLED);
        releaseOrderInventory(order);

        Order saved = orderRepository.save(order);
        logger.info("Order cancelled: orderNumber={}, customerId={}", saved.getOrderNumber(), saved.getCustomerId());
        return mapOrderToDTO(saved);
    }

    @Transactional
    public OrderDTO updateOrderStatus(Long orderId, Order.OrderStatus newStatus) {
        if (newStatus == null) {
            throw new InvalidRequestException("Order status is required", "INVALID_STATUS");
        }
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId, "ORDER_NOT_FOUND"));

        Set<Order.OrderStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(order.getOrderStatus(), Set.of());
        if (!allowed.contains(newStatus)) {
            throw new OrderStateException(
                    String.format("Invalid order status transition from %s to %s", order.getOrderStatus(), newStatus),
                    "INVALID_STATE_TRANSITION");
        }

        if (newStatus == Order.OrderStatus.CONFIRMED
                && (order.getInventoryStatus() != Order.InventoryStatus.RESERVED
                || order.getPaymentStatus() != Order.PaymentStatus.COMPLETED)) {
            throw new OrderStateException(
                    "Cannot confirm order before inventory is reserved and payment is completed",
                    "ORDER_PRECONDITION_NOT_MET");
        }

        order.setOrderStatus(newStatus);
        if (newStatus == Order.OrderStatus.CANCELLED) {
            releaseOrderInventory(order);
        }

        Order saved = orderRepository.save(order);
        if (newStatus != Order.OrderStatus.CANCELLED) {
            orderEventProducer.publishOrderStatusEvent(saved, "ORDER_" + newStatus.name());
        }

        logger.info("Order status updated: orderNumber={}, newStatus={}", saved.getOrderNumber(), newStatus);
        return mapOrderToDTO(saved);
    }

    // ===================== Kafka Event Reconciliation =====================

    /**
     * Records a successful per-product reservation from Inventory Service.
     * If the order has already been cancelled or failed (late event race), triggers immediate
     * {@code ORDER_CANCELLED} compensation rather than leaving orphaned reserved stock.
     */
    @Transactional
    public void handleInventoryReserved(Long orderId, Long productId, Integer quantity) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            logger.warn("Ignoring INVENTORY_RESERVED for unknown orderId={}", orderId);
            return;
        }

        OrderItem item = findOrderItem(order, productId);
        if (item == null) {
            logger.warn("Ignoring INVENTORY_RESERVED for orderId={} with unknown productId={}", orderId, productId);
            return;
        }

        if (order.getOrderStatus() == Order.OrderStatus.CANCELLED
                || order.getOrderStatus() == Order.OrderStatus.FAILED) {
            if (item.getReservationStatus() != OrderItem.ReservationStatus.RELEASED) {
                logger.info("Compensating late INVENTORY_RESERVED for terminated orderId={}, productId={}", orderId, productId);
                orderEventProducer.publishOrderCancelled(
                        order.getId(), order.getOrderNumber(), order.getCustomerId(),
                        item.getProductId(), item.getQuantity());
                item.setReservationStatus(OrderItem.ReservationStatus.RELEASED);
                recomputeInventoryStatusAfterTermination(order);
                orderRepository.save(order);
            }
            return;
        }

        if (item.getReservationStatus() == OrderItem.ReservationStatus.RESERVED
                || item.getReservationStatus() == OrderItem.ReservationStatus.CONFIRMED) {
            logger.debug("Ignoring duplicate INVENTORY_RESERVED for orderId={}, productId={}", orderId, productId);
            return;
        }

        item.setReservationStatus(OrderItem.ReservationStatus.RESERVED);
        boolean allReserved = order.getItems().stream()
                .allMatch(i -> i.getReservationStatus() == OrderItem.ReservationStatus.RESERVED
                        || i.getReservationStatus() == OrderItem.ReservationStatus.CONFIRMED);
        order.setInventoryStatus(allReserved
                ? Order.InventoryStatus.RESERVED
                : Order.InventoryStatus.PARTIALLY_RESERVED);

        orderRepository.save(order);
        logger.info("Inventory reserved recorded: orderId={}, productId={}, orderInventoryStatus={}",
                orderId, productId, order.getInventoryStatus());
    }

    /**
     * Marks an order {@code FAILED} when any product fails stock reservation and compensates
     * sibling items that had already been reserved.
     */
    @Transactional
    public void handleInventoryFailed(Long orderId, Long productId, String reason) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            logger.warn("Ignoring INVENTORY_FAILED for unknown orderId={}", orderId);
            return;
        }

        OrderItem failedItem = findOrderItem(order, productId);
        if (failedItem != null && failedItem.getReservationStatus() == OrderItem.ReservationStatus.PENDING) {
            failedItem.setReservationStatus(OrderItem.ReservationStatus.FAILED);
        }

        if (order.getOrderStatus() == Order.OrderStatus.PENDING
                || order.getOrderStatus() == Order.OrderStatus.CONFIRMED) {
            order.setOrderStatus(Order.OrderStatus.FAILED);
            order.setFailureReason(truncateReason(reason != null ? reason : "Inventory reservation failed"));
        }

        // Release any sibling items that succeeded earlier in this multi-item order.
        for (OrderItem sibling : order.getItems()) {
            if (!sibling.getProductId().equals(productId)
                    && sibling.getReservationStatus() == OrderItem.ReservationStatus.RESERVED) {
                orderEventProducer.publishOrderCancelled(
                        order.getId(), order.getOrderNumber(), order.getCustomerId(),
                        sibling.getProductId(), sibling.getQuantity());
                sibling.setReservationStatus(OrderItem.ReservationStatus.RELEASED);
            }
        }

        boolean hasReserved = order.getItems().stream()
                .anyMatch(i -> i.getReservationStatus() == OrderItem.ReservationStatus.RESERVED);
        if (!hasReserved) {
            order.setInventoryStatus(Order.InventoryStatus.FAILED);
        }

        orderRepository.save(order);
        logger.warn("Inventory failure reconciled: orderId={}, productId={}, orderStatus={}",
                orderId, productId, order.getOrderStatus());
    }

    @Transactional
    public void handleInventoryReleased(Long orderId, Long productId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            logger.warn("Ignoring INVENTORY_RELEASED for unknown orderId={}", orderId);
            return;
        }

        OrderItem item = findOrderItem(order, productId);
        if (item == null) {
            return;
        }

        if (item.getReservationStatus() != OrderItem.ReservationStatus.RELEASED) {
            item.setReservationStatus(OrderItem.ReservationStatus.RELEASED);
            recomputeInventoryStatusAfterTermination(order);
            orderRepository.save(order);
            logger.info("Inventory release confirmed: orderId={}, productId={}", orderId, productId);
        }
    }

    @Transactional
    public void handleInventoryDeducted(Long orderId, Long productId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            return;
        }
        OrderItem item = findOrderItem(order, productId);
        if (item != null && item.getReservationStatus() != OrderItem.ReservationStatus.RELEASED) {
            item.setReservationStatus(OrderItem.ReservationStatus.CONFIRMED);
            orderRepository.save(order);
        }
    }

    /**
     * Completes payment and confirms the order once both payment and all inventory reservations
     * have succeeded and the paid amount matches the server-computed {@code finalAmount}.
     */
    @Transactional
    public void handlePaymentCompleted(Long orderId, String paymentReference, BigDecimal amount) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            logger.warn("Ignoring PAYMENT_COMPLETED for unknown orderId={}", orderId);
            return;
        }

        if (order.getPaymentStatus() == Order.PaymentStatus.COMPLETED) {
            logger.debug("Ignoring duplicate PAYMENT_COMPLETED for orderId={}", orderId);
            return;
        }

        if (order.getOrderStatus() == Order.OrderStatus.CANCELLED
                || order.getOrderStatus() == Order.OrderStatus.FAILED) {
            logger.warn("Rejected PAYMENT_COMPLETED for terminated orderId={} status={}", orderId, order.getOrderStatus());
            return;
        }

        if (amount == null || order.getFinalAmount().compareTo(amount.setScale(2, RoundingMode.HALF_UP)) != 0) {
            logger.error("Rejected PAYMENT_COMPLETED due to amount mismatch for orderId={}: expected={}, actual={}",
                    orderId, order.getFinalAmount(), amount);
            order.setFailureReason("Payment amount mismatch detected");
            orderRepository.save(order);
            return;
        }

        if (order.getInventoryStatus() != Order.InventoryStatus.RESERVED) {
            logger.warn("Deferred confirmation for orderId={}: inventoryStatus is {} instead of RESERVED",
                    orderId, order.getInventoryStatus());
            return;
        }

        order.setPaymentStatus(Order.PaymentStatus.COMPLETED);
        order.setOrderStatus(Order.OrderStatus.CONFIRMED);
        Order saved = orderRepository.save(order);

        orderEventProducer.publishOrderStatusEvent(saved, "ORDER_CONFIRMED");
        logger.info("Order confirmed after payment: orderId={}, ref={}", orderId, paymentReference);
    }

    /**
     * Marks an unpaid order {@code FAILED} on payment rejection and compensates reserved inventory.
     */
    @Transactional
    public void handlePaymentFailed(Long orderId, String paymentReference, String failureReason) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            logger.warn("Ignoring PAYMENT_FAILED for unknown orderId={}", orderId);
            return;
        }

        if (order.getPaymentStatus() == Order.PaymentStatus.COMPLETED) {
            logger.warn("Ignoring delayed PAYMENT_FAILED for already paid orderId={}", orderId);
            return;
        }

        if (order.getOrderStatus() == Order.OrderStatus.SHIPPED
                || order.getOrderStatus() == Order.OrderStatus.OUT_FOR_DELIVERY
                || order.getOrderStatus() == Order.OrderStatus.DELIVERED) {
            logger.warn("Ignoring PAYMENT_FAILED for already shipped orderId={}", orderId);
            return;
        }

        order.setPaymentStatus(Order.PaymentStatus.FAILED);
        if (order.getOrderStatus() != Order.OrderStatus.CANCELLED) {
            order.setOrderStatus(Order.OrderStatus.FAILED);
        }
        order.setFailureReason(truncateReason(failureReason != null ? failureReason : "Payment failed"));

        releaseOrderInventory(order);
        orderRepository.save(order);
        logger.warn("Order marked failed after payment rejection: orderId={}, ref={}", orderId, paymentReference);
    }

    // ===================== Helpers =====================

    private CatalogProductResponse verifyActiveCatalogProduct(Long productId) {
        CatalogProductResponse product = catalogClient.getProductById(productId);
        if (!"ACTIVE".equalsIgnoreCase(product.getStatus())) {
            throw new InvalidRequestException(
                    "Product is not active and cannot be ordered: " + product.getName(),
                    "PRODUCT_INACTIVE");
        }
        return product;
    }

    private void verifyStockAvailable(Long productId, int quantity, String productName) {
        if (!inventoryClient.checkAvailability(productId, quantity)) {
            throw new InsufficientInventoryException(
                    "Insufficient stock available for product: " + productName);
        }
    }

    private BigDecimal resolveAuthoritativePrice(CatalogProductResponse product) {
        BigDecimal authoritative = product.getFinalPrice() != null ? product.getFinalPrice() : product.getPrice();
        if (authoritative == null || authoritative.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ServiceUnavailableException(
                    "Catalog service returned an invalid product price",
                    "CATALOG_INVALID_PRICE");
        }
        return authoritative.setScale(2, RoundingMode.HALF_UP);
    }

    private Map<Long, Integer> resolveReplayQuantities(
            Long customerId,
            OrderDTO.CreateOrderRequest request,
            boolean fromCart,
            Order existingOrder) {
        if (!fromCart) {
            return consolidateOrderItems(customerId, request, false);
        }
        Optional<Cart> cartOpt = cartRepository.findByCustomerId(customerId);
        if (cartOpt.isPresent() && !cartOpt.get().getItems().isEmpty()) {
            return consolidateOrderItems(customerId, request, true);
        }
        // When a cart-based checkout is retried after the initial request cleared the cart,
        // derive item quantities from the persisted order lines while still verifying address/new cart items.
        Map<Long, Integer> existingQuantities = new TreeMap<>();
        for (OrderItem item : existingOrder.getItems()) {
            existingQuantities.merge(item.getProductId(), item.getQuantity(), Integer::sum);
        }
        return existingQuantities;
    }

    private Map<Long, Integer> consolidateOrderItems(
            Long customerId,
            OrderDTO.CreateOrderRequest request,
            boolean fromCart) {
        Map<Long, Integer> consolidated = new TreeMap<>();
        if (!fromCart) {
            for (OrderDTO.OrderItemRequest item : request.getItems()) {
                int merged = consolidated.merge(item.getProductId(), item.getQuantity(), Integer::sum);
                if (merged > MAX_ITEM_QUANTITY) {
                    throw new InvalidRequestException(
                            "Combined quantity for product " + item.getProductId() + " cannot exceed " + MAX_ITEM_QUANTITY,
                            "QUANTITY_LIMIT_EXCEEDED");
                }
            }
            return consolidated;
        }

        Cart cart = cartRepository.findByCustomerId(customerId)
                .orElseThrow(() -> new InvalidRequestException("Cart is empty and no items were provided", "EMPTY_CART"));
        if (cart.getItems().isEmpty()) {
            throw new InvalidRequestException("Cart is empty and no items were provided", "EMPTY_CART");
        }
        for (CartItem item : cart.getItems()) {
            int merged = consolidated.merge(item.getProductId(), item.getQuantity(), Integer::sum);
            if (merged > MAX_ITEM_QUANTITY) {
                throw new InvalidRequestException(
                        "Combined quantity for product " + item.getProductId() + " cannot exceed " + MAX_ITEM_QUANTITY,
                        "QUANTITY_LIMIT_EXCEEDED");
            }
        }
        return consolidated;
    }

    private String resolveIdempotencyKey(String headerKey, String bodyKey) {
        String h = (headerKey != null && !headerKey.isBlank()) ? headerKey.trim() : null;
        String b = (bodyKey != null && !bodyKey.isBlank()) ? bodyKey.trim() : null;
        if (h != null && b != null && !h.equals(b)) {
            throw new InvalidRequestException(
                    "Conflicting idempotency keys provided in header and body",
                    "CONFLICTING_IDEMPOTENCY_KEY");
        }
        String effective = h != null ? h : b;
        if (effective != null && effective.length() > 128) {
            throw new InvalidRequestException("Idempotency key must not exceed 128 characters", "INVALID_IDEMPOTENCY_KEY");
        }
        return effective;
    }

    private String computeRequestHash(String shippingAddress, Map<Long, Integer> consolidatedQuantities) {
        StringBuilder canonical = new StringBuilder(shippingAddress).append('|');
        consolidatedQuantities.forEach((productId, qty) ->
                canonical.append(productId).append(':').append(qty).append(';'));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private void releaseOrderInventory(Order order) {
        for (OrderItem item : order.getItems()) {
            if (item.getReservationStatus() == OrderItem.ReservationStatus.RESERVED
                    || item.getReservationStatus() == OrderItem.ReservationStatus.PENDING) {
                orderEventProducer.publishOrderCancelled(
                        order.getId(), order.getOrderNumber(), order.getCustomerId(),
                        item.getProductId(), item.getQuantity());
                if (item.getReservationStatus() == OrderItem.ReservationStatus.RESERVED) {
                    // Only RESERVED rows have guaranteed reservations in Inventory Service; PENDING rows
                    // stay PENDING so late INVENTORY_RESERVED callbacks still trigger compensation if needed.
                    item.setReservationStatus(OrderItem.ReservationStatus.RELEASED);
                }
            }
        }
        recomputeInventoryStatusAfterTermination(order);
    }

    private void recomputeInventoryStatusAfterTermination(Order order) {
        boolean anyPendingOrReserved = order.getItems().stream()
                .anyMatch(i -> i.getReservationStatus() == OrderItem.ReservationStatus.PENDING
                        || i.getReservationStatus() == OrderItem.ReservationStatus.RESERVED);
        if (anyPendingOrReserved) {
            return;
        }
        boolean anyReleased = order.getItems().stream()
                .anyMatch(i -> i.getReservationStatus() == OrderItem.ReservationStatus.RELEASED);
        if (anyReleased) {
            order.setInventoryStatus(Order.InventoryStatus.RELEASED);
        }
    }

    private OrderItem findOrderItem(Order order, Long productId) {
        return order.getItems().stream()
                .filter(i -> i.getProductId().equals(productId))
                .findFirst()
                .orElse(null);
    }

    private void enforceOrderOwnership(Order order, AuthenticatedUser currentUser) {
        if (!currentUser.isAdmin() && !order.getCustomerId().equals(currentUser.getUserId())) {
            throw new AccessDeniedException("You are not authorized to access this order");
        }
    }

    private void validatePagination(int page, int size) {
        if (page < 0) {
            throw new InvalidRequestException("Page index must be 0 or greater", "INVALID_PAGINATION");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidRequestException("Page size must be between 1 and " + MAX_PAGE_SIZE, "INVALID_PAGINATION");
        }
    }

    private Page<OrderDTO> mapPagedOrdersWithBatchItems(Page<Order> orderPage) {
        if (orderPage.isEmpty()) {
            return Page.empty(orderPage.getPageable());
        }
        List<Long> orderIds = orderPage.getContent().stream().map(Order::getId).toList();
        Map<Long, List<OrderItem>> itemsByOrderId = orderItemRepository.findByOrderIdIn(orderIds).stream()
                .collect(Collectors.groupingBy(item -> item.getOrder().getId()));

        List<OrderDTO> dtos = orderPage.getContent().stream()
                .map(order -> mapOrderToDTO(order, itemsByOrderId.getOrDefault(order.getId(), List.of())))
                .toList();
        return new PageImpl<>(dtos, orderPage.getPageable(), orderPage.getTotalElements());
    }

    private String generateOrderNumber() {
        return "ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private String truncateReason(String reason) {
        if (reason == null) {
            return null;
        }
        return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH);
    }

    private CartDTO emptyCartDTO(Long customerId) {
        CartDTO dto = new CartDTO();
        dto.setCustomerId(customerId);
        dto.setItems(List.of());
        dto.setSubtotal(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        dto.setTotalItems(0);
        return dto;
    }

    private CartDTO mapCartToDTO(Cart cart) {
        CartDTO dto = new CartDTO();
        dto.setId(cart.getId());
        dto.setCustomerId(cart.getCustomerId());
        dto.setSubtotal(cart.getSubtotal().setScale(2, RoundingMode.HALF_UP));
        dto.setTotalItems(cart.getTotalItems());
        dto.setItems(cart.getItems().stream().map(item -> {
            CartDTO.CartItemDTO itemDto = new CartDTO.CartItemDTO();
            itemDto.setId(item.getId());
            itemDto.setProductId(item.getProductId());
            itemDto.setProductName(item.getProductName());
            itemDto.setProductSku(item.getProductSku());
            itemDto.setUnitPrice(item.getUnitPrice());
            itemDto.setQuantity(item.getQuantity());
            itemDto.setSubtotal(item.getSubtotal().setScale(2, RoundingMode.HALF_UP));
            itemDto.setImageUrl(item.getImageUrl());
            return itemDto;
        }).toList());
        return dto;
    }

    private OrderDTO mapOrderToDTO(Order order) {
        return mapOrderToDTO(order, order.getItems());
    }

    private OrderDTO mapOrderToDTO(Order order, List<OrderItem> items) {
        OrderDTO dto = new OrderDTO();
        dto.setId(order.getId());
        dto.setOrderNumber(order.getOrderNumber());
        dto.setCustomerId(order.getCustomerId());
        dto.setTotalAmount(order.getTotalAmount());
        dto.setTaxAmount(order.getTaxAmount());
        dto.setShippingAmount(order.getShippingAmount());
        dto.setFinalAmount(order.getFinalAmount());
        dto.setOrderStatus(order.getOrderStatus());
        dto.setPaymentStatus(order.getPaymentStatus());
        dto.setInventoryStatus(order.getInventoryStatus());
        dto.setShippingAddress(order.getShippingAddress());
        dto.setFailureReason(order.getFailureReason());
        dto.setCreatedAt(order.getCreatedAt());
        dto.setItems(items.stream().map(item -> {
            OrderDTO.OrderItemDTO itemDto = new OrderDTO.OrderItemDTO();
            itemDto.setId(item.getId());
            itemDto.setProductId(item.getProductId());
            itemDto.setProductName(item.getProductName());
            itemDto.setProductSku(item.getProductSku());
            itemDto.setQuantity(item.getQuantity());
            itemDto.setUnitPrice(item.getUnitPrice());
            itemDto.setSubtotal(item.getSubtotal());
            itemDto.setReservationStatus(item.getReservationStatus());
            return itemDto;
        }).toList());
        return dto;
    }

    private record VerifiedOrderLine(
            Long productId,
            String productName,
            String productSku,
            int quantity,
            BigDecimal unitPrice,
            BigDecimal subtotal) {}

    private record PersistenceResult(Order savedOrder, OrderDTO replayDto) {}

    private record TxSaveOutcome(Order order, boolean existingReplay) {}
}
