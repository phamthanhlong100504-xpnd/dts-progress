-- Drop redundant legacy and Kafka simulation tables/views; retain only user_question_progress, learning_cursors, and practice_learning_event_inbox.
DROP VIEW IF EXISTS simulation_performance_practice_facts CASCADE;
DROP VIEW IF EXISTS simulation_performance_exam_facts CASCADE;
DROP TRIGGER IF EXISTS simulation_projection_evidence_guard ON simulation_performance_inbox;
DROP FUNCTION IF EXISTS simulation_projection_evidence_guard();
DROP TABLE IF EXISTS simulation_performance_inbox CASCADE;
DROP TABLE IF EXISTS simulation_performance_state CASCADE;
DROP TABLE IF EXISTS chapter_progress CASCADE;
DROP TABLE IF EXISTS study_sessions CASCADE;
DROP TABLE IF EXISTS user_progress CASCADE;
