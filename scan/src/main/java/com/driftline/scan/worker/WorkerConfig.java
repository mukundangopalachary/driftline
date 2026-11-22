package com.driftline.scan.worker;

import com.driftline.scan.analysis.SdkCatalog;
import com.driftline.scan.analysis.TreeSitterLanguages;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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

	/** Local archives until the GitHub App connection exists (Stage 4 step 4). */
	@Bean
	ArchiveSource archiveSource(ScanProperties props) {
		return new LocalArchiveSource(props.archiveDir());
	}
}
