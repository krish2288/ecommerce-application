package com.ecommerce.payment.repository;

import com.ecommerce.payment.entity.PaymentTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Repository for immutable charge and refund attempt ledger entries.
 */
@Repository
public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, Long> {

    Optional<PaymentTransaction> findByCustomerIdAndIdempotencyKey(Long customerId, String idempotencyKey);

    List<PaymentTransaction> findByPaymentIdOrderByAttemptNumberAsc(Long paymentId);

    List<PaymentTransaction> findByPaymentIdInOrderByAttemptNumberAsc(Collection<Long> paymentIds);

    long countByPaymentId(Long paymentId);
}
