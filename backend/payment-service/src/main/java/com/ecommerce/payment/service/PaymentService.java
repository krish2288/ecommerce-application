package com.ecommerce.payment.service;

import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.dto.OrderSummaryResponse;
import com.ecommerce.payment.dto.PaymentDTO;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.PaymentRefund;
import com.ecommerce.payment.entity.PaymentTransaction;
import com.ecommerce.payment.event.PaymentEventProducer;
import com.ecommerce.payment.exception.InvalidRequestException;
import com.ecommerce.payment.exception.PaymentStateException;
import com.ecommerce.payment.exception.ResourceNotFoundException;
import com.ecommerce.payment.exception.ServiceUnavailableException;
import com.ecommerce.payment.gateway.PaymentGateway;
import com.ecommerce.payment.repository.PaymentRefundRepository;
import com.ecommerce.payment.repository.PaymentRepository;
import com.ecommerce.payment.repository.PaymentTransactionRepository;
import com.ecommerce.payment.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Orchestrates order-verified payment initiation, deterministic gateway execution,
 * idempotent retries, authorized refunds, and Kafka notification dispatch.
 */
@Service
public class PaymentService {

    private static final Logger logger = LoggerFactory.getLogger(PaymentService.class);
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_REASON_LENGTH = 500;

    private final PaymentRepository paymentRepository;
    private final PaymentTransactionRepository transactionRepository;
    private final PaymentRefundRepository refundRepository;
    private final OrderClient orderClient;
    private final PaymentGateway paymentGateway;
    private final PaymentEventProducer eventProducer;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate requiresNewTransactionTemplate;
    private final String defaultCurrency;

    public PaymentService(
            PaymentRepository paymentRepository,
            PaymentTransactionRepository transactionRepository,
            PaymentRefundRepository refundRepository,
            OrderClient orderClient,
            PaymentGateway paymentGateway,
            PaymentEventProducer eventProducer,
            PlatformTransactionManager transactionManager,
            @Value("${payment.currency:USD}") String defaultCurrency) {
        this.paymentRepository = paymentRepository;
        this.transactionRepository = transactionRepository;
        this.refundRepository = refundRepository;
        this.orderClient = orderClient;
        this.paymentGateway = paymentGateway;
        this.eventProducer = eventProducer;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.defaultCurrency = defaultCurrency != null ? defaultCurrency.trim().toUpperCase(Locale.ROOT) : "USD";
    }

    /**
     * Initiates or retries a simulated payment after verifying order ownership, inventory readiness,
     * and the trusted total from Order Service. Database locks are never held across HTTP,
     * gateway, or Kafka I/O.
     */
    public ProcessOutcome processPayment(
            PaymentDTO.ProcessPaymentRequest request,
            AuthenticatedUser currentUser,
            String bearerToken,
            String headerIdempotencyKey) {

        Long customerId = currentUser.getUserId();
        String idempotencyKey = resolveIdempotencyKey(headerIdempotencyKey, request.getIdempotencyKey());
        Payment.PaymentMethod paymentMethod = parsePaymentMethod(request.getPaymentMethod());
        String currency = resolveCurrency(request.getCurrency());
        enforceSimulationPrivilege(request.getSimulatedOutcome(), currentUser);

        BigDecimal requestedAmount = request.getAmount() != null
                ? request.getAmount().setScale(2, RoundingMode.HALF_UP)
                : null;
        String requestHash = computeHash(
                request.getOrderId() + "|" + paymentMethod.name() + "|" + currency + "|"
                        + (requestedAmount != null ? requestedAmount.toPlainString() : "TRUSTED"));

        // A repeated request returns the original payment outcome instead of charging twice.
        if (idempotencyKey != null) {
            Optional<PaymentTransaction> existingTx =
                    transactionRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
            if (existingTx.isPresent()) {
                return handleIdempotentPaymentReplay(existingTx.get(), requestHash);
            }
        }

        // Verify order eligibility and trusted payable total outside any DB write transaction.
        OrderSummaryResponse order = orderClient.getOrderById(request.getOrderId(), bearerToken);
        validateOrderEligibility(order, customerId, requestedAmount);

        BigDecimal trustedAmount = order.getFinalAmount().setScale(2, RoundingMode.HALF_UP);

        PreparedCharge prepared = claimChargeAttempt(
                order.getId(), customerId, trustedAmount, currency,
                paymentMethod, idempotencyKey, requestHash);
        if (prepared.replayOutcome() != null) {
            return prepared.replayOutcome();
        }

        PaymentGateway.GatewayResponse gatewayResponse;
        try {
            gatewayResponse = paymentGateway.charge(new PaymentGateway.ChargeCommand(
                    order.getId(),
                    customerId,
                    prepared.transactionReference(),
                    trustedAmount,
                    currency,
                    paymentMethod,
                    request.getSimulatedOutcome()));
        } catch (ServiceUnavailableException ex) {
            // Gateway disabled prior to charging: mark FAILED so an eligible retry remains possible.
            finalizeChargeFailureBeforeExecution(
                    order.getId(), prepared.transactionId(), ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            // Unexpected gateway exception leaves the true outcome ambiguous; lock under UNKNOWN.
            finalizeChargeOutcome(
                    order.getId(),
                    prepared.transactionId(),
                    new PaymentGateway.GatewayResponse(
                            PaymentGateway.GatewayStatus.UNKNOWN,
                            null,
                            "Unexpected gateway error; outcome unknown pending reconciliation",
                            paymentGateway.isSimulated(),
                            paymentGateway.getProviderName()));
            throw new ServiceUnavailableException(
                    "Payment gateway communication failed with an unknown outcome",
                    "GATEWAY_OUTCOME_UNKNOWN",
                    ex);
        }

        Payment finalized = finalizeChargeOutcome(order.getId(), prepared.transactionId(), gatewayResponse);

        boolean dispatchSucceeded = true;
        if (finalized.getStatus() == Payment.PaymentStatus.COMPLETED
                || finalized.getStatus() == Payment.PaymentStatus.FAILED) {
            dispatchSucceeded = dispatchOutcomeEventSafely(finalized);
        }

        PaymentDTO dto = getPaymentDtoWithDetails(finalized.getId());
        return new ProcessOutcome(dto, false, dispatchSucceeded);
    }

    /**
     * Retries Kafka publication for a settled payment whose initial broker publish failed,
     * reusing the original {@code lastEventId} without charging again.
     */
    public PaymentDTO retryEventDispatch(Long paymentId, AuthenticatedUser currentUser) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + paymentId, "PAYMENT_NOT_FOUND"));
        enforcePaymentOwnership(payment, currentUser);

        if (payment.getStatus() != Payment.PaymentStatus.COMPLETED
                && payment.getStatus() != Payment.PaymentStatus.FAILED) {
            throw new PaymentStateException(
                    "Only COMPLETED or FAILED payments support notification event retry",
                    "INVALID_PAYMENT_STATE");
        }
        if (payment.getEventDispatchStatus() == Payment.EventDispatchStatus.SENT) {
            return getPaymentDtoWithDetails(payment.getId());
        }

        try {
            publishPaymentStatusEvent(payment);
            updateEventDispatchState(payment.getId(), Payment.EventDispatchStatus.SENT, null);
        } catch (ServiceUnavailableException ex) {
            updateEventDispatchState(payment.getId(), Payment.EventDispatchStatus.FAILED, ex.getMessage());
            throw ex;
        }

        return getPaymentDtoWithDetails(payment.getId());
    }

    /**
     * Executes an authorized refund against a settled payment while locking the payment row
     * so concurrent refund requests cannot exceed the remaining refundable balance.
     */
    public RefundOutcome refundPayment(
            Long paymentId,
            PaymentDTO.RefundRequest request,
            String headerIdempotencyKey) {
        String idempotencyKey = resolveIdempotencyKey(headerIdempotencyKey, request.getIdempotencyKey());
        String trimmedReason = request.getReason().trim();
        BigDecimal requestedAmount = request.getAmount() != null
                ? request.getAmount().setScale(2, RoundingMode.HALF_UP)
                : null;
        String requestHash = computeHash(
                paymentId + "|" + (requestedAmount != null ? requestedAmount.toPlainString() : "FULL")
                        + "|" + trimmedReason);

        PreparedRefund prepared = claimRefundAttempt(
                paymentId, requestedAmount, trimmedReason, idempotencyKey, requestHash);
        if (prepared.replayDto() != null) {
            return new RefundOutcome(prepared.replayDto(), true);
        }

        PaymentGateway.GatewayResponse gatewayResponse;
        try {
            gatewayResponse = paymentGateway.refund(new PaymentGateway.RefundCommand(
                    prepared.orderId(),
                    prepared.refundReference(),
                    prepared.originalGatewayTransactionId(),
                    prepared.refundAmount(),
                    prepared.currency(),
                    trimmedReason,
                    request.getSimulatedOutcome()));
        } catch (RuntimeException ex) {
            finalizeRefundOutcome(
                    paymentId,
                    prepared.refundId(),
                    prepared.priorPaymentStatus(),
                    new PaymentGateway.GatewayResponse(
                            PaymentGateway.GatewayStatus.FAILED,
                            null,
                            ex.getMessage(),
                            paymentGateway.isSimulated(),
                            paymentGateway.getProviderName()));
            if (ex instanceof ServiceUnavailableException || ex instanceof InvalidRequestException) {
                throw ex;
            }
            throw new ServiceUnavailableException("Refund execution failed at gateway", "REFUND_GATEWAY_ERROR", ex);
        }

        RefundFinalizeResult finalized = finalizeRefundOutcome(
                paymentId, prepared.refundId(), prepared.priorPaymentStatus(), gatewayResponse);

        if (finalized.refund().getStatus() == PaymentRefund.RefundStatus.COMPLETED) {
            try {
                eventProducer.publishPaymentRefundedEvent(finalized.payment(), finalized.refund());
            } catch (ServiceUnavailableException ex) {
                // Keep settled refund durable; Order/Notification reconciliation is tracked separately.
                logger.warn("Refund {} succeeded in DB, but PAYMENT_REFUNDED dispatch failed: {}",
                        finalized.refund().getRefundReference(), ex.getMessage());
            }
        }

        return new RefundOutcome(mapRefundToDTO(finalized.refund()), false);
    }

    @Transactional(readOnly = true)
    public PaymentDTO getPaymentById(Long id, AuthenticatedUser currentUser) {
        Payment payment = paymentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + id, "PAYMENT_NOT_FOUND"));
        enforcePaymentOwnership(payment, currentUser);
        return getPaymentDtoWithDetails(payment);
    }

    @Transactional(readOnly = true)
    public PaymentDTO getPaymentByOrderId(Long orderId, AuthenticatedUser currentUser) {
        Payment payment = paymentRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found for order: " + orderId, "PAYMENT_NOT_FOUND"));
        enforcePaymentOwnership(payment, currentUser);
        return getPaymentDtoWithDetails(payment);
    }

    @Transactional(readOnly = true)
    public List<PaymentDTO.RefundDTO> getRefundsForPayment(Long paymentId, AuthenticatedUser currentUser) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + paymentId, "PAYMENT_NOT_FOUND"));
        enforcePaymentOwnership(payment, currentUser);
        return refundRepository.findByPaymentIdOrderByCreatedAtDesc(paymentId).stream()
                .map(this::mapRefundToDTO)
                .toList();
    }

    @Transactional(readOnly = true)
    public Page<PaymentDTO> getCustomerPayments(Long customerId, int page, int size, AuthenticatedUser currentUser) {
        if (!currentUser.isAdmin() && !customerId.equals(currentUser.getUserId())) {
            throw new AccessDeniedException("You are not authorized to view payments for another customer");
        }
        validatePagination(page, size);
        Page<Payment> payments = paymentRepository.findByCustomerIdOrderByCreatedAtDesc(customerId, PageRequest.of(page, size));
        return mapPagedPaymentsWithBatchDetails(payments);
    }

    @Transactional(readOnly = true)
    public Page<PaymentDTO> getAllPayments(int page, int size, String statusFilter) {
        validatePagination(page, size);
        PageRequest pageable = PageRequest.of(page, size);
        Page<Payment> payments;
        if (statusFilter != null && !statusFilter.isBlank()) {
            Payment.PaymentStatus parsed = parsePaymentStatus(statusFilter);
            payments = paymentRepository.findByStatusOrderByCreatedAtDesc(parsed, pageable);
        } else {
            payments = paymentRepository.findAllByOrderByCreatedAtDesc(pageable);
        }
        return mapPagedPaymentsWithBatchDetails(payments);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getPaymentStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalPayments", paymentRepository.count());
        stats.put("successfulPayments", paymentRepository.countByStatus(Payment.PaymentStatus.COMPLETED));
        stats.put("failedPayments", paymentRepository.countByStatus(Payment.PaymentStatus.FAILED));
        stats.put("pendingPayments", paymentRepository.countByStatus(Payment.PaymentStatus.PENDING)
                + paymentRepository.countByStatus(Payment.PaymentStatus.INITIATED)
                + paymentRepository.countByStatus(Payment.PaymentStatus.PROCESSING));
        stats.put("refundedPayments", paymentRepository.countByStatus(Payment.PaymentStatus.REFUNDED)
                + paymentRepository.countByStatus(Payment.PaymentStatus.PARTIALLY_REFUNDED));
        return stats;
    }

    /**
     * Observes item-level {@code ORDER_CANCELLED} events without triggering automatic refunds,
     * because Order Service emits one event per product line rather than an explicit refund request.
     */
    @Transactional(readOnly = true)
    public void observeOrderCancelled(Long orderId) {
        paymentRepository.findByOrderId(orderId).ifPresent(payment -> {
            if (payment.getStatus() == Payment.PaymentStatus.COMPLETED
                    || payment.getStatus() == Payment.PaymentStatus.PARTIALLY_REFUNDED) {
                logger.warn("Observed ORDER_CANCELLED for already paid orderId={} (paymentRef={}); "
                        + "automatic refund requires explicit paid-order refund reconciliation",
                        orderId, payment.getPaymentReference());
            } else {
                logger.debug("Observed ORDER_CANCELLED for unpaid orderId={} with payment status={}",
                        orderId, payment.getStatus());
            }
        });
    }

    // ===================== Transactional State Helpers =====================

    private ProcessOutcome handleIdempotentPaymentReplay(PaymentTransaction existingTx, String incomingHash) {
        if (existingTx.getRequestHash() != null && !existingTx.getRequestHash().equals(incomingHash)) {
            throw new PaymentStateException(
                    "Idempotency key has already been used for a different payment request",
                    "IDEMPOTENCY_CONFLICT");
        }
        Payment payment = paymentRepository.findById(existingTx.getPayment().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found", "PAYMENT_NOT_FOUND"));

        boolean dispatchOk = payment.getEventDispatchStatus() == Payment.EventDispatchStatus.SENT
                || payment.getEventDispatchStatus() == Payment.EventDispatchStatus.NOT_REQUIRED;
        if (!dispatchOk && (payment.getStatus() == Payment.PaymentStatus.COMPLETED
                || payment.getStatus() == Payment.PaymentStatus.FAILED)) {
            dispatchOk = dispatchOutcomeEventSafely(payment);
        }
        return new ProcessOutcome(getPaymentDtoWithDetails(payment.getId()), true, dispatchOk);
    }

    private PreparedCharge claimChargeAttempt(
            Long orderId,
            Long customerId,
            BigDecimal trustedAmount,
            String currency,
            Payment.PaymentMethod paymentMethod,
            String idempotencyKey,
            String requestHash) {
        try {
            return transactionTemplate.execute(status -> {
                if (idempotencyKey != null) {
                    Optional<PaymentTransaction> existingTx =
                            transactionRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
                    if (existingTx.isPresent()) {
                        ProcessOutcome replay = handleIdempotentPaymentReplay(existingTx.get(), requestHash);
                        return new PreparedCharge(null, null, replay);
                    }
                }

                Payment payment = paymentRepository.findByOrderIdForUpdate(orderId).orElseGet(() -> {
                    Payment created = new Payment();
                    created.setPaymentReference(generatePaymentReference());
                    created.setOrderId(orderId);
                    created.setCustomerId(customerId);
                    created.setAmount(trustedAmount);
                    created.setCurrency(currency);
                    created.setRefundedAmount(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
                    created.setPaymentMethod(paymentMethod);
                    created.setStatus(Payment.PaymentStatus.INITIATED);
                    created.setSimulated(paymentGateway.isSimulated());
                    created.setEventDispatchStatus(Payment.EventDispatchStatus.PENDING);
                    return paymentRepository.saveAndFlush(created);
                });

                validatePaymentTransitionForCharge(payment);

                // Keep Payment's primary reference current with the active attempt while prior
                // attempts remain preserved in payment_transactions.
                payment.setStatus(Payment.PaymentStatus.PROCESSING);
                payment.setAmount(trustedAmount);
                payment.setCurrency(currency);
                payment.setPaymentMethod(paymentMethod);
                payment.setIdempotencyKey(idempotencyKey);
                payment.setRequestHash(requestHash);
                payment.setFailureReason(null);
                payment.setSimulated(paymentGateway.isSimulated());
                payment = paymentRepository.save(payment);

                int attemptNumber = (int) transactionRepository.countByPaymentId(payment.getId()) + 1;
                PaymentTransaction tx = new PaymentTransaction();
                tx.setPayment(payment);
                tx.setOrderId(orderId);
                tx.setCustomerId(customerId);
                tx.setTransactionReference(generateTransactionReference());
                tx.setTransactionType(PaymentTransaction.TransactionType.CHARGE);
                tx.setAttemptNumber(attemptNumber);
                tx.setAmount(trustedAmount);
                tx.setCurrency(currency);
                tx.setPaymentMethod(paymentMethod);
                tx.setStatus(PaymentTransaction.TransactionStatus.PROCESSING);
                tx.setIdempotencyKey(idempotencyKey);
                tx.setRequestHash(requestHash);
                tx.setSimulated(paymentGateway.isSimulated());

                tx = transactionRepository.saveAndFlush(tx);
                return new PreparedCharge(tx.getId(), tx.getTransactionReference(), null);
            });
        } catch (DataIntegrityViolationException ex) {
            // Handle concurrent same-order creation or same-key race cleanly without duplicate charges.
            if (idempotencyKey != null) {
                Optional<PaymentTransaction> existingTx =
                        transactionRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
                if (existingTx.isPresent()) {
                    return new PreparedCharge(null, null, handleIdempotentPaymentReplay(existingTx.get(), requestHash));
                }
            }
            throw new PaymentStateException(
                    "Concurrent payment request detected for order: " + orderId,
                    "CONCURRENT_PAYMENT_CONFLICT");
        }
    }

    private Payment finalizeChargeFailureBeforeExecution(Long orderId, Long transactionId, String reason) {
        return finalizeChargeOutcome(
                orderId,
                transactionId,
                new PaymentGateway.GatewayResponse(
                        PaymentGateway.GatewayStatus.FAILED,
                        null,
                        reason,
                        paymentGateway.isSimulated(),
                        paymentGateway.getProviderName()));
    }

    private Payment finalizeChargeOutcome(
            Long orderId,
            Long transactionId,
            PaymentGateway.GatewayResponse gatewayResponse) {
        return requiresNewTransactionTemplate.execute(status -> {
            Payment payment = paymentRepository.findByOrderIdForUpdate(orderId)
                    .orElseThrow(() -> new ResourceNotFoundException("Payment not found for order: " + orderId, "PAYMENT_NOT_FOUND"));
            PaymentTransaction tx = transactionRepository.findById(transactionId)
                    .orElseThrow(() -> new ResourceNotFoundException("Transaction not found: " + transactionId, "TRANSACTION_NOT_FOUND"));

            LocalDateTime now = LocalDateTime.now();
            payment.setTransactionDate(now);
            payment.setGatewayTransactionId(gatewayResponse.gatewayReferenceId());
            tx.setGatewayTransactionId(gatewayResponse.gatewayReferenceId());

            switch (gatewayResponse.status()) {
                case SUCCEEDED -> {
                    payment.setStatus(Payment.PaymentStatus.COMPLETED);
                    payment.setFailureReason(null);
                    payment.setLastEventId(UUID.randomUUID().toString());
                    payment.setEventDispatchStatus(Payment.EventDispatchStatus.PENDING);
                    payment.setEventError(null);
                    tx.setStatus(PaymentTransaction.TransactionStatus.SUCCEEDED);
                }
                case FAILED -> {
                    payment.setStatus(Payment.PaymentStatus.FAILED);
                    payment.setFailureReason(truncateReason(gatewayResponse.failureReason()));
                    payment.setLastEventId(UUID.randomUUID().toString());
                    payment.setEventDispatchStatus(Payment.EventDispatchStatus.PENDING);
                    payment.setEventError(null);
                    tx.setStatus(PaymentTransaction.TransactionStatus.FAILED);
                    tx.setFailureReason(truncateReason(gatewayResponse.failureReason()));
                }
                case UNKNOWN -> {
                    payment.setStatus(Payment.PaymentStatus.UNKNOWN);
                    payment.setFailureReason(truncateReason(gatewayResponse.failureReason()));
                    payment.setEventDispatchStatus(Payment.EventDispatchStatus.NOT_REQUIRED);
                    tx.setStatus(PaymentTransaction.TransactionStatus.UNKNOWN);
                    tx.setFailureReason(truncateReason(gatewayResponse.failureReason()));
                }
            }

            transactionRepository.save(tx);
            return paymentRepository.save(payment);
        });
    }

    private boolean dispatchOutcomeEventSafely(Payment payment) {
        try {
            publishPaymentStatusEvent(payment);
            updateEventDispatchState(payment.getId(), Payment.EventDispatchStatus.SENT, null);
            return true;
        } catch (ServiceUnavailableException ex) {
            // Preserve the settled payment status; surface notification failure for retry.
            updateEventDispatchState(payment.getId(), Payment.EventDispatchStatus.FAILED, ex.getMessage());
            logger.error("Payment {} finalized as {} but Kafka dispatch failed: {}",
                    payment.getPaymentReference(), payment.getStatus(), ex.getMessage());
            return false;
        }
    }

    private void publishPaymentStatusEvent(Payment payment) {
        if (payment.getStatus() == Payment.PaymentStatus.COMPLETED) {
            eventProducer.publishPaymentCompletedEvent(payment);
        } else if (payment.getStatus() == Payment.PaymentStatus.FAILED) {
            eventProducer.publishPaymentFailedEvent(payment);
        }
    }

    private void updateEventDispatchState(
            Long paymentId,
            Payment.EventDispatchStatus dispatchStatus,
            String error) {
        try {
            requiresNewTransactionTemplate.executeWithoutResult(status ->
                    paymentRepository.findByIdForUpdate(paymentId).ifPresent(p -> {
                        p.setEventDispatchStatus(dispatchStatus);
                        p.setEventError(truncateReason(error));
                        paymentRepository.save(p);
                    }));
        } catch (Exception ex) {
            logger.error("Could not update event dispatch status for paymentId={}: {}", paymentId, ex.getMessage());
        }
    }

    private PreparedRefund claimRefundAttempt(
            Long paymentId,
            BigDecimal requestedAmount,
            String reason,
            String idempotencyKey,
            String requestHash) {
        try {
            return transactionTemplate.execute(status -> {
                Payment payment = paymentRepository.findByIdForUpdate(paymentId)
                        .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + paymentId, "PAYMENT_NOT_FOUND"));

                if (idempotencyKey != null) {
                    Optional<PaymentRefund> existing =
                            refundRepository.findByPaymentIdAndIdempotencyKey(paymentId, idempotencyKey);
                    if (existing.isPresent()) {
                        PaymentRefund found = existing.get();
                        if (found.getRequestHash() != null && !found.getRequestHash().equals(requestHash)) {
                            throw new PaymentStateException(
                                    "Refund idempotency key has already been used for a different refund request",
                                    "IDEMPOTENCY_CONFLICT");
                        }
                        return new PreparedRefund(
                                null, null, null, null, null, null, null, mapRefundToDTO(found));
                    }
                }

                if (payment.getStatus() != Payment.PaymentStatus.COMPLETED
                        && payment.getStatus() != Payment.PaymentStatus.PARTIALLY_REFUNDED
                        && payment.getStatus() != Payment.PaymentStatus.REFUND_FAILED) {
                    throw new PaymentStateException(
                            "Payment in status " + payment.getStatus() + " is not eligible for refund",
                            "PAYMENT_NOT_REFUNDABLE");
                }

                // Lock held on payment row while checking remaining balance to prevent concurrent over-refunds.
                BigDecimal refundable = payment.getRefundableBalance().setScale(2, RoundingMode.HALF_UP);
                if (refundable.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new PaymentStateException("Payment has no remaining refundable balance", "ALREADY_FULLY_REFUNDED");
                }
                BigDecimal refundAmount = requestedAmount != null ? requestedAmount : refundable;
                if (refundAmount.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new InvalidRequestException("Refund amount must be positive", "INVALID_REFUND_AMOUNT");
                }
                if (refundAmount.compareTo(refundable) > 0) {
                    throw new PaymentStateException(
                            "Requested refund amount (" + refundAmount + ") exceeds refundable balance (" + refundable + ")",
                            "REFUND_AMOUNT_EXCEEDS_BALANCE");
                }

                Payment.PaymentStatus priorStatus = payment.getStatus();
                payment.setStatus(Payment.PaymentStatus.REFUND_PENDING);
                paymentRepository.save(payment);

                PaymentRefund refund = new PaymentRefund();
                refund.setRefundReference(generateRefundReference());
                refund.setPayment(payment);
                refund.setOrderId(payment.getOrderId());
                refund.setCustomerId(payment.getCustomerId());
                refund.setAmount(refundAmount);
                refund.setCurrency(payment.getCurrency());
                refund.setStatus(PaymentRefund.RefundStatus.PENDING);
                refund.setReason(reason);
                refund.setIdempotencyKey(idempotencyKey);
                refund.setRequestHash(requestHash);
                refund.setSimulated(payment.isSimulated());

                refund = refundRepository.saveAndFlush(refund);
                return new PreparedRefund(
                        refund.getId(),
                        refund.getRefundReference(),
                        payment.getOrderId(),
                        payment.getGatewayTransactionId(),
                        refundAmount,
                        payment.getCurrency(),
                        priorStatus,
                        null);
            });
        } catch (DataIntegrityViolationException ex) {
            if (idempotencyKey != null) {
                Optional<PaymentRefund> existing =
                        refundRepository.findByPaymentIdAndIdempotencyKey(paymentId, idempotencyKey);
                if (existing.isPresent()) {
                    PaymentRefund found = existing.get();
                    if (found.getRequestHash() != null && !found.getRequestHash().equals(requestHash)) {
                        throw new PaymentStateException(
                                "Refund idempotency key has already been used for a different refund request",
                                "IDEMPOTENCY_CONFLICT");
                    }
                    return new PreparedRefund(null, null, null, null, null, null, null, mapRefundToDTO(found));
                }
            }
            throw new PaymentStateException("Concurrent refund conflict for payment: " + paymentId, "CONCURRENT_REFUND_CONFLICT");
        }
    }

    private RefundFinalizeResult finalizeRefundOutcome(
            Long paymentId,
            Long refundId,
            Payment.PaymentStatus priorPaymentStatus,
            PaymentGateway.GatewayResponse gatewayResponse) {
        return requiresNewTransactionTemplate.execute(status -> {
            Payment payment = paymentRepository.findByIdForUpdate(paymentId)
                    .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentId, "PAYMENT_NOT_FOUND"));
            PaymentRefund refund = refundRepository.findById(refundId)
                    .orElseThrow(() -> new ResourceNotFoundException("Refund not found: " + refundId, "REFUND_NOT_FOUND"));

            refund.setGatewayRefundId(gatewayResponse.gatewayReferenceId());
            if (gatewayResponse.status() == PaymentGateway.GatewayStatus.SUCCEEDED) {
                refund.setStatus(PaymentRefund.RefundStatus.COMPLETED);
                refund.setFailureReason(null);

                BigDecimal updatedRefunded = payment.getRefundedAmount()
                        .add(refund.getAmount())
                        .setScale(2, RoundingMode.HALF_UP);
                payment.setRefundedAmount(updatedRefunded);
                payment.setStatus(updatedRefunded.compareTo(payment.getAmount()) >= 0
                        ? Payment.PaymentStatus.REFUNDED
                        : Payment.PaymentStatus.PARTIALLY_REFUNDED);

                PaymentTransaction tx = new PaymentTransaction();
                tx.setPayment(payment);
                tx.setOrderId(payment.getOrderId());
                tx.setCustomerId(payment.getCustomerId());
                tx.setTransactionReference(generateTransactionReference());
                tx.setGatewayTransactionId(gatewayResponse.gatewayReferenceId());
                tx.setTransactionType(PaymentTransaction.TransactionType.REFUND);
                tx.setAttemptNumber((int) transactionRepository.countByPaymentId(paymentId) + 1);
                tx.setAmount(refund.getAmount());
                tx.setCurrency(refund.getCurrency());
                tx.setPaymentMethod(payment.getPaymentMethod());
                tx.setStatus(PaymentTransaction.TransactionStatus.SUCCEEDED);
                tx.setSimulated(payment.isSimulated());
                transactionRepository.save(tx);
            } else {
                refund.setStatus(PaymentRefund.RefundStatus.FAILED);
                refund.setFailureReason(truncateReason(gatewayResponse.failureReason()));
                payment.setStatus(priorPaymentStatus == Payment.PaymentStatus.PARTIALLY_REFUNDED
                        ? Payment.PaymentStatus.PARTIALLY_REFUNDED
                        : Payment.PaymentStatus.REFUND_FAILED);
            }

            Payment savedPayment = paymentRepository.save(payment);
            PaymentRefund savedRefund = refundRepository.save(refund);
            return new RefundFinalizeResult(savedPayment, savedRefund);
        });
    }

    // ===================== Validation & Mapping Helpers =====================

    private void validateOrderEligibility(
            OrderSummaryResponse order,
            Long authenticatedCustomerId,
            BigDecimal requestedAmount) {
        if (!order.getCustomerId().equals(authenticatedCustomerId)) {
            throw new AccessDeniedException("You are not authorized to pay for this order");
        }
        if (order.getFinalAmount() == null || order.getFinalAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ServiceUnavailableException("Order service returned an invalid payable amount", "INVALID_ORDER_TOTAL");
        }
        BigDecimal trustedTotal = order.getFinalAmount().setScale(2, RoundingMode.HALF_UP);
        if (requestedAmount != null && requestedAmount.compareTo(trustedTotal) != 0) {
            throw new InvalidRequestException(
                    "Payment amount (" + requestedAmount + ") does not match trusted order total (" + trustedTotal + ")",
                    "AMOUNT_MISMATCH");
        }
        if ("CANCELLED".equalsIgnoreCase(order.getOrderStatus())) {
            throw new PaymentStateException("Cannot process payment for a cancelled order", "ORDER_CANCELLED");
        }
        if ("FAILED".equalsIgnoreCase(order.getOrderStatus())) {
            throw new PaymentStateException("Cannot process payment for a failed order", "ORDER_FAILED");
        }
        if ("COMPLETED".equalsIgnoreCase(order.getPaymentStatus())) {
            throw new PaymentStateException("Order has already been paid", "ORDER_ALREADY_PAID");
        }
        if (!"PENDING".equalsIgnoreCase(order.getOrderStatus())) {
            throw new PaymentStateException(
                    "Order is not eligible for payment in status: " + order.getOrderStatus(),
                    "ORDER_NOT_ELIGIBLE");
        }
        if (!"RESERVED".equalsIgnoreCase(order.getInventoryStatus())) {
            throw new PaymentStateException(
                    "Cannot initiate payment before inventory reservations complete (inventoryStatus="
                            + order.getInventoryStatus() + ")",
                    "INVENTORY_NOT_RESERVED");
        }
    }

    private void validatePaymentTransitionForCharge(Payment payment) {
        switch (payment.getStatus()) {
            case INITIATED, FAILED -> {
                // Allowed: initial execution or eligible retry after prior failure.
            }
            case COMPLETED, REFUND_PENDING, PARTIALLY_REFUNDED, REFUNDED, REFUND_FAILED ->
                    throw new PaymentStateException("Payment has already succeeded for this order", "ORDER_ALREADY_PAID");
            case PENDING, PROCESSING ->
                    throw new PaymentStateException("A payment attempt is already in progress for this order", "PAYMENT_IN_PROGRESS");
            case UNKNOWN ->
                    throw new PaymentStateException(
                            "Previous gateway outcome is unknown; reconcile before retrying",
                            "PAYMENT_OUTCOME_UNKNOWN");
        }
    }

    private void enforceSimulationPrivilege(String simulatedOutcome, AuthenticatedUser currentUser) {
        if (simulatedOutcome != null && !simulatedOutcome.isBlank() && !currentUser.isAdmin()) {
            throw new AccessDeniedException("Simulated gateway outcome overrides require ADMIN privileges");
        }
    }

    private void enforcePaymentOwnership(Payment payment, AuthenticatedUser currentUser) {
        if (!currentUser.isAdmin() && !payment.getCustomerId().equals(currentUser.getUserId())) {
            throw new AccessDeniedException("You are not authorized to access this payment");
        }
    }

    private Payment.PaymentMethod parsePaymentMethod(String rawMethod) {
        if (rawMethod == null || rawMethod.isBlank()) {
            throw new InvalidRequestException("Payment method is required", "INVALID_PAYMENT_METHOD");
        }
        try {
            return Payment.PaymentMethod.valueOf(rawMethod.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new InvalidRequestException("Unsupported payment method: " + rawMethod, "INVALID_PAYMENT_METHOD");
        }
    }

    private Payment.PaymentStatus parsePaymentStatus(String rawStatus) {
        try {
            return Payment.PaymentStatus.valueOf(rawStatus.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new InvalidRequestException("Invalid payment status filter: " + rawStatus, "INVALID_STATUS_FILTER");
        }
    }

    private String resolveCurrency(String requestedCurrency) {
        if (requestedCurrency == null || requestedCurrency.isBlank()) {
            return defaultCurrency;
        }
        String normalized = requestedCurrency.trim().toUpperCase(Locale.ROOT);
        if (!defaultCurrency.equals(normalized)) {
            throw new InvalidRequestException(
                    "Unsupported currency: " + normalized + ". Only " + defaultCurrency + " is supported",
                    "UNSUPPORTED_CURRENCY");
        }
        return normalized;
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

    private void validatePagination(int page, int size) {
        if (page < 0) {
            throw new InvalidRequestException("Page index must be 0 or greater", "INVALID_PAGINATION");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidRequestException("Page size must be between 1 and " + MAX_PAGE_SIZE, "INVALID_PAGINATION");
        }
    }

    private String computeHash(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private String truncateReason(String reason) {
        if (reason == null) {
            return null;
        }
        return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH);
    }

    private String generatePaymentReference() {
        return "PAY-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }

    private String generateTransactionReference() {
        return "TXN-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase(Locale.ROOT);
    }

    private String generateRefundReference() {
        return "RFND-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase(Locale.ROOT);
    }

    private PaymentDTO getPaymentDtoWithDetails(Long paymentId) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + paymentId, "PAYMENT_NOT_FOUND"));
        return getPaymentDtoWithDetails(payment);
    }

    private PaymentDTO getPaymentDtoWithDetails(Payment payment) {
        List<PaymentTransaction> txs = transactionRepository.findByPaymentIdOrderByAttemptNumberAsc(payment.getId());
        List<PaymentRefund> refunds = refundRepository.findByPaymentIdOrderByCreatedAtDesc(payment.getId());
        return mapToDTO(payment, txs, refunds);
    }

    private Page<PaymentDTO> mapPagedPaymentsWithBatchDetails(Page<Payment> page) {
        if (page.isEmpty()) {
            return Page.empty(page.getPageable());
        }
        List<Long> paymentIds = page.getContent().stream().map(Payment::getId).toList();
        Map<Long, List<PaymentTransaction>> txMap = transactionRepository.findByPaymentIdInOrderByAttemptNumberAsc(paymentIds)
                .stream().collect(Collectors.groupingBy(tx -> tx.getPayment().getId()));
        Map<Long, List<PaymentRefund>> refundMap = refundRepository.findByPaymentIdInOrderByCreatedAtDesc(paymentIds)
                .stream().collect(Collectors.groupingBy(r -> r.getPayment().getId()));

        List<PaymentDTO> dtos = page.getContent().stream()
                .map(p -> mapToDTO(p, txMap.getOrDefault(p.getId(), List.of()), refundMap.getOrDefault(p.getId(), List.of())))
                .toList();
        return new PageImpl<>(dtos, page.getPageable(), page.getTotalElements());
    }

    private PaymentDTO mapToDTO(
            Payment payment,
            List<PaymentTransaction> transactions,
            List<PaymentRefund> refunds) {
        PaymentDTO dto = new PaymentDTO();
        dto.setId(payment.getId());
        dto.setPaymentReference(payment.getPaymentReference());
        dto.setOrderId(payment.getOrderId());
        dto.setCustomerId(payment.getCustomerId());
        dto.setAmount(payment.getAmount());
        dto.setCurrency(payment.getCurrency());
        dto.setRefundedAmount(payment.getRefundedAmount());
        dto.setRefundableBalance(payment.getRefundableBalance());
        dto.setPaymentMethod(payment.getPaymentMethod().name());
        dto.setStatus(payment.getStatus().name());
        dto.setGatewayTransactionId(payment.getGatewayTransactionId());
        dto.setSimulated(payment.isSimulated());
        dto.setProvider(paymentGateway.getProviderName());
        dto.setEventDispatchStatus(payment.getEventDispatchStatus() != null ? payment.getEventDispatchStatus().name() : null);
        dto.setEventError(payment.getEventError());
        dto.setTransactionDate(payment.getTransactionDate());
        dto.setFailureReason(payment.getFailureReason());
        dto.setCreatedAt(payment.getCreatedAt());
        dto.setTransactions(transactions.stream().map(this::mapTxToDTO).toList());
        dto.setRefunds(refunds.stream().map(this::mapRefundToDTO).toList());
        return dto;
    }

    private PaymentDTO.TransactionDTO mapTxToDTO(PaymentTransaction tx) {
        PaymentDTO.TransactionDTO dto = new PaymentDTO.TransactionDTO();
        dto.setId(tx.getId());
        dto.setTransactionReference(tx.getTransactionReference());
        dto.setGatewayTransactionId(tx.getGatewayTransactionId());
        dto.setTransactionType(tx.getTransactionType().name());
        dto.setAttemptNumber(tx.getAttemptNumber());
        dto.setAmount(tx.getAmount());
        dto.setCurrency(tx.getCurrency());
        dto.setPaymentMethod(tx.getPaymentMethod().name());
        dto.setStatus(tx.getStatus().name());
        dto.setSimulated(tx.isSimulated());
        dto.setFailureReason(tx.getFailureReason());
        dto.setCreatedAt(tx.getCreatedAt());
        return dto;
    }

    private PaymentDTO.RefundDTO mapRefundToDTO(PaymentRefund refund) {
        PaymentDTO.RefundDTO dto = new PaymentDTO.RefundDTO();
        dto.setId(refund.getId());
        dto.setRefundReference(refund.getRefundReference());
        dto.setPaymentId(refund.getPayment() != null ? refund.getPayment().getId() : null);
        dto.setOrderId(refund.getOrderId());
        dto.setAmount(refund.getAmount());
        dto.setCurrency(refund.getCurrency());
        dto.setStatus(refund.getStatus().name());
        dto.setReason(refund.getReason());
        dto.setGatewayRefundId(refund.getGatewayRefundId());
        dto.setSimulated(refund.isSimulated());
        dto.setFailureReason(refund.getFailureReason());
        dto.setCreatedAt(refund.getCreatedAt());
        return dto;
    }

    public record ProcessOutcome(PaymentDTO payment, boolean idempotentReplay, boolean eventDispatched) {}

    public record RefundOutcome(PaymentDTO.RefundDTO refund, boolean idempotentReplay) {}

    private record PreparedCharge(Long transactionId, String transactionReference, ProcessOutcome replayOutcome) {}

    private record PreparedRefund(
            Long refundId,
            String refundReference,
            Long orderId,
            String originalGatewayTransactionId,
            BigDecimal refundAmount,
            String currency,
            Payment.PaymentStatus priorPaymentStatus,
            PaymentDTO.RefundDTO replayDto) {}

    private record RefundFinalizeResult(Payment payment, PaymentRefund refund) {}
}
