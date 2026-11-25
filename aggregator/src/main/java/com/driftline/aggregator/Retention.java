package com.driftline.aggregator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Windows from decisions/0034: hourly rows are summed into daily rows after 30 days, daily rows go after 13 months,
 * endpoints unseen for 13 months go, processed batch ids go after 7 days (the topic's own retention).
 */
@Component
public class Retention {

	private static final Logger log = LoggerFactory.getLogger(Retention.class);

	private final JdbcTemplate jdbc;
	private final TransactionTemplate tx;

	public Retention(JdbcTemplate jdbc, TransactionTemplate tx) {
		this.jdbc = jdbc;
		this.tx = tx;
	}

	@Scheduled(cron = "0 15 3 * * *", zone = "UTC")
	public void daily() {
		try {
			run();
		}
		catch (RuntimeException ex) {
			log.error("runtime retention failed, will run again tomorrow", ex);
		}
	}

	public void run() {
		tx.executeWithoutResult(status -> {
			int rolled = jdbc.update("""
					insert into runtime_daily (project_id, vendor, method, path, api_version, status_class, day, calls)
					select project_id, vendor, method, path, api_version, status_class,
					       (bucket at time zone 'UTC')::date, sum(calls)
					from runtime_hourly where bucket < now() - interval '30 days'
					group by project_id, vendor, method, path, api_version, status_class, (bucket at time zone 'UTC')::date
					on conflict (project_id, vendor, method, path, api_version, status_class, day)
					do update set calls = runtime_daily.calls + excluded.calls""");
			int hourly = jdbc.update("delete from runtime_hourly where bucket < now() - interval '30 days'");
			int daily = jdbc.update("delete from runtime_daily where day < (now() - interval '13 months')::date");
			int endpoints = jdbc.update("delete from runtime_endpoints where last_seen < now() - interval '13 months'");
			int batches = jdbc.update("delete from runtime_batches where processed_at < now() - interval '7 days'");
			if (rolled + hourly + daily + endpoints + batches > 0) {
				log.info("runtime retention: {} daily rows written, {} hourly, {} daily, {} endpoints and {} batch ids deleted",
						rolled, hourly, daily, endpoints, batches);
			}
		});
	}
}
