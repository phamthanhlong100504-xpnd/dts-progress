package com.dts.progress.messaging;

import com.dts.progress.dto.event.UserEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserEventConsumerTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private UserEventConsumer userEventConsumer;

    @Test
    @DisplayName("USER_DELETED - Cleans up remaining question progress tables")
    void testHandleUserDeleted_CleansQuestionProgressTables() {
        UUID userId = UUID.randomUUID();
        UserEvent event = new UserEvent("USER_DELETED", userId, "testuser", "test@example.com", "Test User");

        userEventConsumer.handleUserEvent(event);

        verify(jdbcTemplate).update("DELETE FROM user_question_progress WHERE user_id = ?", userId);
        verify(jdbcTemplate).update("DELETE FROM user_simulation_progress WHERE user_id = ?", userId);
        verify(jdbcTemplate).update("DELETE FROM learning_cursors WHERE user_id = ?", userId);
        verify(jdbcTemplate).update("DELETE FROM progress_event_inbox WHERE user_id = ?", userId);
        verifyNoMoreInteractions(jdbcTemplate);
    }

    @Test
    @DisplayName("USER_CREATED and null userId are ignored safely")
    void testHandleNonDeleteEvents_Ignored() {
        userEventConsumer.handleUserEvent(new UserEvent("USER_CREATED", UUID.randomUUID(), "u", "e", "n"));
        userEventConsumer.handleUserEvent(new UserEvent("USER_DELETED", null, "u", "e", "n"));
        verifyNoInteractions(jdbcTemplate);
    }
}
