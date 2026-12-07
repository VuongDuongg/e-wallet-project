package com.meme.vwallet.repository;

import com.meme.vwallet.entity.Transaction;
import com.meme.vwallet.entity.enums.TransactionStatus;
import com.meme.vwallet.entity.enums.TransactionType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public interface TransactionRepository extends JpaRepository<Transaction, Long>, JpaSpecificationExecutor<Transaction> {

    Optional<Transaction> findByIdempotencyKey(String idempotencyKey);

    // Khóa dòng giao dịch khi xử lý IPN VNPay để 2 callback trùng không thể cùng cộng tiền một giao dịch
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM Transaction t WHERE t.id = :id")
    Optional<Transaction> findByIdForUpdate(@Param("id") Long id);

    // Nạp sẵn thông tin ví và user đối tác trong cùng câu truy vấn để tránh N+1 và lỗi lazy khi open-in-view=false
    @Override
    @EntityGraph(attributePaths = {"senderWallet", "senderWallet.user", "receiverWallet", "receiverWallet.user"})
    Page<Transaction> findAll(Specification<Transaction> spec, Pageable pageable);

    // Cập nhật nguyên tử theo điều kiện status='PENDING' giúp tránh xung đột với IPN webhook chạy song song
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE Transaction t
               SET t.status = :failedStatus
             WHERE t.type = :topupType
               AND t.status = :pendingStatus
               AND t.createdAt < :cutoff
            """)
    int expireStalePendingTransactions(
            @Param("topupType") TransactionType topupType,
            @Param("pendingStatus") TransactionStatus pendingStatus,
            @Param("failedStatus") TransactionStatus failedStatus,
            @Param("cutoff") Instant cutoff
    );
}
