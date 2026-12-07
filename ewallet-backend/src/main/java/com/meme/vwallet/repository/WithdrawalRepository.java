package com.meme.vwallet.repository;

import com.meme.vwallet.entity.Withdrawal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface WithdrawalRepository extends JpaRepository<Withdrawal, Long> {

    @Query("SELECT w FROM Withdrawal w WHERE w.transaction.id = :transactionId")
    Optional<Withdrawal> findByTransactionId(@Param("transactionId") Long transactionId);
}
