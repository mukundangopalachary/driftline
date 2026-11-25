package com.driftline.api.runtime;

import java.util.UUID;

/** Puts a cleaned batch on the runtime topic (decisions/0034). Throws when it could not be handed to the broker. */
public interface RuntimeBatchPublisher {

	void publish(UUID projectId, IngestBatch batch);
}
