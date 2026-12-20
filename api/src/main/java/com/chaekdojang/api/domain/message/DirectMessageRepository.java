package com.chaekdojang.api.domain.message;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface DirectMessageRepository extends JpaRepository<DirectMessage, Long> {

    /** 내 쪽에서 지우지 않은 쪽지, 최신순 (대화 목록을 만드는 데 쓴다) */
    @Query("""
            SELECT m FROM DirectMessage m
            JOIN FETCH m.sender JOIN FETCH m.receiver
            WHERE (m.sender.id = :userId AND m.senderDeletedAt IS NULL)
               OR (m.receiver.id = :userId AND m.receiverDeletedAt IS NULL)
            ORDER BY m.id DESC
            """)
    List<DirectMessage> findVisibleForUser(@Param("userId") Long userId, Pageable pageable);

    /** 한 상대와 주고받은 쪽지 중 내 쪽에 남은 것, 최신순. beforeId 보다 오래된 것만 (처음엔 Long.MAX_VALUE) */
    @Query("""
            SELECT m FROM DirectMessage m
            JOIN FETCH m.sender JOIN FETCH m.receiver
            WHERE ((m.sender.id = :userId AND m.receiver.id = :partnerId AND m.senderDeletedAt IS NULL)
                OR (m.sender.id = :partnerId AND m.receiver.id = :userId AND m.receiverDeletedAt IS NULL))
              AND m.id < :beforeId
            ORDER BY m.id DESC
            """)
    List<DirectMessage> findConversation(@Param("userId") Long userId,
                                         @Param("partnerId") Long partnerId,
                                         @Param("beforeId") Long beforeId,
                                         Pageable pageable);

    @Query("""
            SELECT COUNT(m) FROM DirectMessage m
            WHERE m.receiver.id = :userId AND m.readAt IS NULL AND m.receiverDeletedAt IS NULL
            """)
    long countUnread(@Param("userId") Long userId);

    long countBySenderIdAndCreatedAtAfter(Long senderId, LocalDateTime after);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE DirectMessage m SET m.readAt = :now
            WHERE m.receiver.id = :userId AND m.sender.id = :partnerId AND m.readAt IS NULL
            """)
    int markConversationRead(@Param("userId") Long userId,
                             @Param("partnerId") Long partnerId,
                             @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE DirectMessage m SET m.senderDeletedAt = :now
            WHERE m.sender.id = :userId AND m.receiver.id = :partnerId AND m.senderDeletedAt IS NULL
            """)
    int hideSentInConversation(@Param("userId") Long userId,
                               @Param("partnerId") Long partnerId,
                               @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE DirectMessage m SET m.receiverDeletedAt = :now
            WHERE m.receiver.id = :userId AND m.sender.id = :partnerId AND m.receiverDeletedAt IS NULL
            """)
    int hideReceivedInConversation(@Param("userId") Long userId,
                                   @Param("partnerId") Long partnerId,
                                   @Param("now") LocalDateTime now);

    /** 탈퇴: 그 사람이 보낸 쪽지를 그 사람 쪽에서 모두 숨긴다 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE DirectMessage m SET m.senderDeletedAt = :now
            WHERE m.sender.id = :userId AND m.senderDeletedAt IS NULL
            """)
    int hideAllSentBy(@Param("userId") Long userId, @Param("now") LocalDateTime now);

    /** 탈퇴: 그 사람이 받은 쪽지를 그 사람 쪽에서 모두 숨기고 읽음 처리한다 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE DirectMessage m SET m.receiverDeletedAt = :now, m.readAt = COALESCE(m.readAt, :now)
            WHERE m.receiver.id = :userId AND m.receiverDeletedAt IS NULL
            """)
    int hideAllReceivedBy(@Param("userId") Long userId, @Param("now") LocalDateTime now);

    /** 한 사람이 관련된 쪽지 중 양쪽 모두 지운 것을 완전히 삭제한다 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            DELETE FROM DirectMessage m
            WHERE m.senderDeletedAt IS NOT NULL AND m.receiverDeletedAt IS NOT NULL
              AND (m.sender.id = :userId OR m.receiver.id = :userId)
            """)
    int purgeHiddenByBothFor(@Param("userId") Long userId);

    /** 정기 삭제: 양쪽 모두 지웠거나 보관 기간(cutoff 이전)이 지난 쪽지를 완전히 삭제한다 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            DELETE FROM DirectMessage m
            WHERE (m.senderDeletedAt IS NOT NULL AND m.receiverDeletedAt IS NOT NULL)
               OR m.createdAt < :cutoff
            """)
    int purgeExpired(@Param("cutoff") LocalDateTime cutoff);
}
