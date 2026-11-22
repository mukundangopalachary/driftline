package com.driftline.api.collector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.driftline.api.TestcontainersConfiguration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The collector writes these tables from Python with no Java validation in between (decisions/0019), so the
 * database constraints are the guard. These tests check that the guard holds.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CollectorSchemaTests {

	@Autowired JdbcTemplate jdbc;

	UUID vendorId;
	UUID sourceId;
	UUID snapshotId;

	@BeforeEach
	void setUp() {
		vendorId = jdbc.queryForObject("select id from vendors where slug = 'stripe'", UUID.class);
		sourceId = jdbc.queryForObject("""
				insert into sources (source_key, vendor_id, kind, url)
				values (?, ?, 'openapi_spec', 'https://example.test/spec.json') returning id""", UUID.class,
				"test-" + UUID.randomUUID(), vendorId);
		snapshotId = newSnapshot();
	}

	private UUID newSnapshot() {
		return jdbc.queryForObject("""
				insert into source_snapshots (source_id, fetched_at, content_sha256, size_bytes, content_gzip)
				values (?, now(), ?, 3, '\\x010203') returning id""", UUID.class, sourceId, UUID.randomUUID().toString());
	}

	private UUID insertChange(String classifier, UUID llmId, Double confidence, String status, boolean reviewed,
			String quote, String dedupKey) {
		return jdbc.queryForObject("""
				insert into api_changes (vendor_id, source_id, to_snapshot_id, llm_extraction_id, change_type, severity,
				    summary, source_url, source_quote, classifier, confidence, status, reviewed_at, dedup_key, detected_at)
				values (?, ?, ?, ?, 'breaking', 'high', 'Field removed', 'https://example.test/spec.json', ?, ?, ?, ?,
				    case when ? then now() end, ?, now())
				returning id""", UUID.class, vendorId, sourceId, snapshotId, llmId, quote, classifier, confidence, status,
				reviewed, dedupKey);
	}

	private UUID specChange(String dedupKey) {
		return insertChange("spec_diff", null, null, "accepted", false, "\"rate\": {...}", dedupKey);
	}

	private UUID newExtraction() {
		return jdbc.queryForObject("""
				insert into llm_extractions (snapshot_id, input_sha256, model_id, prompt_version, settings, parsed_ok)
				values (?, 'abc', 'model-x', 'p1', '{}'::jsonb, true) returning id""", UUID.class, snapshotId);
	}

	@Test
	void aValidSpecDiffChangeAndItsEndpointsAreStored() {
		UUID changeId = specChange(UUID.randomUUID().toString());
		jdbc.update("insert into api_change_endpoints (api_change_id, http_method, path, field) values (?, 'GET', ?, ?)",
				changeId, "/v1/customers/{customer}", "response.rate");

		assertThat(jdbc.queryForObject("select count(*) from api_change_endpoints where api_change_id = ?", Long.class,
				changeId)).isEqualTo(1);
	}

	@Test
	void theSameDedupKeyCannotBeInsertedTwice() {
		String key = UUID.randomUUID().toString();
		specChange(key);
		assertThatThrownBy(() -> specChange(key)).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void anLlmChangeNeedsItsExtractionAndConfidence() {
		assertThatThrownBy(() -> insertChange("llm", null, 0.9, "accepted", false, "quote", UUID.randomUUID().toString()))
			.isInstanceOf(DataIntegrityViolationException.class);
		UUID llmId = newExtraction();
		assertThatThrownBy(() -> insertChange("llm", llmId, null, "accepted", false, "quote", UUID.randomUUID().toString()))
			.isInstanceOf(DataIntegrityViolationException.class);
		insertChange("llm", llmId, 0.85, "accepted", false, "quote", UUID.randomUUID().toString());
	}

	@Test
	void aSpecDiffChangeCannotPointAtAnExtraction() {
		UUID llmId = newExtraction();
		assertThatThrownBy(
				() -> insertChange("spec_diff", llmId, null, "accepted", false, "q", UUID.randomUUID().toString()))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void specDiffQuotesAreCappedAt1000CharactersButChangelogQuotesAreNot() {
		String longQuote = "x".repeat(1001);
		assertThatThrownBy(
				() -> insertChange("spec_diff", null, null, "accepted", false, longQuote, UUID.randomUUID().toString()))
			.isInstanceOf(DataIntegrityViolationException.class);
		insertChange("spec_diff", null, null, "accepted", false, "x".repeat(1000), UUID.randomUUID().toString());
		insertChange("llm", newExtraction(), 0.9, "accepted", false, longQuote, UUID.randomUUID().toString());
	}

	@Test
	void anEmptyQuoteIsRejected() {
		assertThatThrownBy(
				() -> insertChange("spec_diff", null, null, "accepted", false, "   ", UUID.randomUUID().toString()))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void reviewStatusAndReviewTimeMustAgree() {
		UUID llmId = newExtraction();
		// Pending items have not been reviewed.
		assertThatThrownBy(() -> insertChange("llm", llmId, 0.5, "pending_review", true, "q", UUID.randomUUID().toString()))
			.isInstanceOf(DataIntegrityViolationException.class);
		// Only the reviewer rejects, so a rejection carries a review time.
		assertThatThrownBy(() -> insertChange("llm", llmId, 0.5, "rejected", false, "q", UUID.randomUUID().toString()))
			.isInstanceOf(DataIntegrityViolationException.class);
		insertChange("llm", llmId, 0.5, "pending_review", false, "q", UUID.randomUUID().toString());
		insertChange("llm", llmId, 0.5, "rejected", true, "q", UUID.randomUUID().toString());
		insertChange("llm", llmId, 0.95, "accepted", false, "q", UUID.randomUUID().toString());
	}

	@Test
	void unknownEnumValuesAreRejected() {
		assertThatThrownBy(() -> jdbc.update(
				"update api_changes set severity = 'urgent' where id = ?", specChange(UUID.randomUUID().toString())))
			.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("update sources set health = 'meh' where id = ?", sourceId))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void snapshotContentCanBeDeletedButOnlyTogetherWithTheDeletionTime() {
		assertThatThrownBy(() -> jdbc.update("update source_snapshots set content_gzip = null where id = ?", snapshotId))
			.isInstanceOf(DataIntegrityViolationException.class);
		jdbc.update("update source_snapshots set content_gzip = null, content_deleted_at = now() where id = ?",
				snapshotId);
		// The row stays, so changes still point at their evidence.
		assertThat(jdbc.queryForObject("select count(*) from source_snapshots where id = ?", Long.class, snapshotId))
			.isEqualTo(1);
	}

	@Test
	void deletingAChangeRemovesItsEndpointsButASourceWithChangesCannotBeDeleted() {
		UUID changeId = specChange(UUID.randomUUID().toString());
		jdbc.update("insert into api_change_endpoints (api_change_id, path) values (?, '/v1/x')", changeId);

		assertThatThrownBy(() -> jdbc.update("delete from sources where id = ?", sourceId))
			.isInstanceOf(DataIntegrityViolationException.class);

		jdbc.update("delete from api_changes where id = ?", changeId);
		assertThat(jdbc.queryForObject("select count(*) from api_change_endpoints where api_change_id = ?", Long.class,
				changeId)).isZero();
	}
}
