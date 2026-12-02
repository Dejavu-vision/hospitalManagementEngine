package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.StaffChatMessage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface StaffChatMessageRepository extends JpaRepository<StaffChatMessage, Long> {

    @Query("""
            SELECT m FROM StaffChatMessage m
            WHERE m.tenantId = :tenantId
              AND m.groupId IS NULL
              AND ((m.senderId = :userA AND m.recipientId = :userB)
                OR (m.senderId = :userB AND m.recipientId = :userA))
            ORDER BY m.createdAt DESC
            """)
    List<StaffChatMessage> findRecentConversation(
            @Param("tenantId") Long tenantId,
            @Param("userA") Long userA,
            @Param("userB") Long userB,
            Pageable pageable);

    @Query("""
            SELECT m FROM StaffChatMessage m
            WHERE m.tenantId = :tenantId
              AND m.groupId = :groupId
            ORDER BY m.createdAt DESC
            """)
    List<StaffChatMessage> findRecentGroupMessages(
            @Param("tenantId") Long tenantId,
            @Param("groupId") Long groupId,
            Pageable pageable);

    @Modifying
    @Query("""
            UPDATE StaffChatMessage m
            SET m.isRead = true
            WHERE m.tenantId = :tenantId
              AND m.groupId IS NULL
              AND m.senderId = :senderId
              AND m.recipientId = :recipientId
              AND m.isRead = false
            """)
    int markConversationAsRead(
            @Param("tenantId") Long tenantId,
            @Param("senderId") Long senderId,
            @Param("recipientId") Long recipientId);

    @Query("""
            SELECT m.senderId, COUNT(m) FROM StaffChatMessage m
            WHERE m.tenantId = :tenantId
              AND m.groupId IS NULL
              AND m.recipientId = :recipientId
              AND m.isRead = false
            GROUP BY m.senderId
            """)
    List<Object[]> countUnreadBySender(
            @Param("tenantId") Long tenantId,
            @Param("recipientId") Long recipientId);
}
