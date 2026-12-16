package com.dts.progress.messaging;

import com.dts.progress.dto.event.UserEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class UserEventConsumer {

    private final JdbcTemplate jdbcTemplate;

    @KafkaListener(topics = "${spring.kafka.topics.user-events}", groupId = "${spring.kafka.consumer.group-id}")
    @Transactional
    public void handleUserEvent(UserEvent event) {
        if (event == null || event.eventType() == null) {
            log.warn("Received null or typeless user event, skipping");
            return;
        }
        if (!"USER_DELETED".equals(event.eventType())) {
            log.debug("Ignored user event type: {}", event.eventType());
            return;
        }
        UUID userId = event.userId();
        if (userId == null) {
            log.warn("User delete event without userId, skipping");
            return;
        }
        jdbcTemplate.update("DELETE FROM user_question_progress WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM user_simulation_progress WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM learning_cursors WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM progress_event_inbox WHERE user_id = ?", userId);
        log.info("Cleaned up question and simulation progress tables for deleted userId={}", userId);
    }
}
