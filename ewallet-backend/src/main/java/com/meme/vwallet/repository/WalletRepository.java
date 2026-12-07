package com.meme.vwallet.repository;

import com.meme.vwallet.entity.Wallet;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface WalletRepository extends JpaRepository<Wallet, Long> {

    // Khóa ghi bi quan (SELECT ... FOR UPDATE) để chặn hai giao dịch đồng thời sửa chung số dư ví
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM Wallet w WHERE w.id = :id")
    Optional<Wallet> findByIdForUpdate(@Param("id") Long id);

    @Query("SELECT w FROM Wallet w WHERE w.user.id = :userId")
    Optional<Wallet> findByUserId(@Param("userId") Long userId);

    // Trả về ID thuần bằng native query để tránh nạp entity Wallet vào JPA L1 cache trước khi gọi findByIdForUpdate
    @Query(value = "SELECT id FROM wallets WHERE user_id = :userId", nativeQuery = true)
    Optional<Long> findIdByUserId(@Param("userId") Long userId);
}
