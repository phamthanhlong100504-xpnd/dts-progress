package com.dts.progress.adminreport;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ProgressEventReadService {
    private final JdbcTemplate jdbc;

    public ProgressEventReadService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> list(int page, int size, String status, String keyword) {
        if (page < 0 || page > 1000 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Invalid event page or size");
        }
        String state = status == null || status.isBlank() ? "ALL" : status;
        if (!List.of("ALL", "APPLIED", "PENDING").contains(state)) {
            throw new IllegalArgumentException("Unknown event status");
        }
        UUID eventId = null;
        if (keyword != null && !keyword.isBlank()) {
            if (keyword.length() > 36) {
                throw new IllegalArgumentException("Invalid event identifier");
            }
            try {
                eventId = UUID.fromString(keyword);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Event keyword must be UUID", e);
            }
        }
        StringBuilder predicate = new StringBuilder(" WHERE 1=1");
        var args = new java.util.ArrayList<Object>();
        if ("PENDING".equals(state)) {
            predicate.append(" AND FALSE");
        }
        if (eventId != null) {
            predicate.append(" AND event_id=?");
            args.add(eventId);
        }
        Long found = jdbc.queryForObject("SELECT COUNT(*) FROM practice_learning_event_inbox" + predicate, Long.class, args.toArray());
        var pageArgs = new java.util.ArrayList<Object>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<Map<String, Object>> items = jdbc.queryForList("""
            SELECT event_id, 'QUESTION_PROGRESS_CHANGED'::text AS event_type,
                   event_sequence, received_at AS occurred_at, received_at, TRUE AS applied
            FROM practice_learning_event_inbox
            """ + predicate + " ORDER BY received_at DESC, event_sequence DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        var out = new LinkedHashMap<String, Object>();
        out.put("sourceService", "dts-progress");
        out.put("dataStatus", "READY");
        out.put("asOf", Instant.now());
        out.put("page", page);
        out.put("size", size);
        out.put("totalElements", found == null ? 0 : found);
        out.put("items", items);
        out.put("producerAcknowledged", null);
        out.put("deliveryStatus", "CONSUMER_OBSERVED");
        out.put("warning", "Inbox observation reflects practice_learning_event_inbox entries");
        return out;
    }
}
