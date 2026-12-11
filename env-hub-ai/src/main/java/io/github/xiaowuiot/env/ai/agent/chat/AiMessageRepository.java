package io.github.xiaowuiot.env.ai.agent.chat;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface AiMessageRepository extends JpaRepository<AiMessage, Long> {

    List<AiMessage> findByConversationIdOrderBySeqDesc(long conversationId, Pageable pageable);

    List<AiMessage> findByConversationIdOrderBySeqAsc(long conversationId);

    @Modifying
    @Query("delete from AiMessage m where m.conversationId = :conversationId")
    int deleteByConversation(@Param("conversationId") long conversationId);
}
