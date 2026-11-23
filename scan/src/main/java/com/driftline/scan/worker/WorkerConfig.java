package com.driftline.scan.worker;

import com.driftline.scan.analysis.SdkCatalog;
import com.driftline.scan.analysis.TreeSitterLanguages;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
@EnableConfigurationProperties(ScanProperties.class)
public class WorkerConfig {

	@Bean
	TreeSitterLanguages treeSitterLanguages() {
		return TreeSitterLanguages.fromSystemProperty();
	}

	@Bean
	SdkCatalog sdkCatalog() {
		return SdkCatalog.load("sdk");
	}

	/**
	 * Repositories connected through the GitHub App are downloaded from GitHub. Others (development, tests) come
	 * from the local archive folder.
	 */
	@Bean
	ArchiveSource archiveSource(ScanProperties props, Environment env) {
		LocalArchiveSource local = new LocalArchiveSource(props.archiveDir());
		String appId = env.getProperty("GITHUB_APP_ID", "");
		String key = env.getProperty("GITHUB_APP_PRIVATE_KEY_B64", "");
		if (appId.isBlank() || key.isBlank()) {
			return local;
		}
		GithubArchiveSource github = new GithubArchiveSource(env.getProperty("GITHUB_API_URL", "https://api.github.com"),
				appId, key);
		return (repository, sha, target, maxBytes) -> {
			if (repository.installationId() != null) {
				github.fetch(repository, sha, target, maxBytes);
			}
			else {
				local.fetch(repository, sha, target, maxBytes);
			}
		};
	}
}
