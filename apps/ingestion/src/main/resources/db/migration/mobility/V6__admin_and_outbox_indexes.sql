CREATE INDEX ix_outbox_key_topic_seq ON pipeline_outbox(message_key, topic, sequence_id);
CREATE INDEX ix_import_op_created ON import_operation(created_at DESC);
CREATE INDEX ix_correction_created ON correction_revision(created_at DESC);
