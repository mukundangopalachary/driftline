package com.driftline.api.alert;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{projectId}")
public class AlertController {

	public record AlertIdsRequest(@NotEmpty List<UUID> alertIds) {
	}

	public record SnoozeRequest(@NotEmpty List<UUID> alertIds, @NotNull Integer days) {
	}

	public record AlertModeRequest(String alertMode) {
	}

	public record SlackRequest(String webhookUrl) {
	}

	private final AlertService alerts;

	public AlertController(AlertService alerts) {
		this.alerts = alerts;
	}

	private static UUID me(Authentication authentication) {
		return UUID.fromString(authentication.getName());
	}

	@GetMapping("/alerts")
	public AlertService.AlertList list(Authentication authentication, @PathVariable UUID projectId,
			@RequestParam(defaultValue = "false") boolean includeAcknowledged) {
		return alerts.list(me(authentication), projectId, includeAcknowledged);
	}

	@PostMapping("/alerts/acknowledge")
	public Map<String, Integer> acknowledge(Authentication authentication, @PathVariable UUID projectId,
			@Valid @RequestBody AlertIdsRequest body) {
		return Map.of("updated", alerts.acknowledge(me(authentication), projectId, body.alertIds()));
	}

	@PostMapping("/alerts/snooze")
	public Map<String, Integer> snooze(Authentication authentication, @PathVariable UUID projectId,
			@Valid @RequestBody SnoozeRequest body) {
		return Map.of("updated", alerts.snooze(me(authentication), projectId, body.alertIds(), body.days()));
	}

	@GetMapping("/alert-settings")
	public AlertService.Settings settings(Authentication authentication, @PathVariable UUID projectId) {
		return alerts.settings(me(authentication), projectId);
	}

	@PutMapping("/alert-settings/mode")
	public AlertService.Settings setMode(Authentication authentication, @PathVariable UUID projectId,
			@RequestBody AlertModeRequest body) {
		return alerts.setAlertMode(me(authentication), projectId, body.alertMode());
	}

	@PutMapping("/alert-settings/slack")
	public AlertService.Settings setSlack(Authentication authentication, @PathVariable UUID projectId,
			@RequestBody SlackRequest body) {
		return alerts.setSlackWebhook(me(authentication), projectId, body.webhookUrl());
	}

	@PutMapping("/mutes/{vendorId}")
	public AlertService.Settings mute(Authentication authentication, @PathVariable UUID projectId,
			@PathVariable UUID vendorId) {
		return alerts.mute(me(authentication), projectId, vendorId, true);
	}

	@DeleteMapping("/mutes/{vendorId}")
	public AlertService.Settings unmute(Authentication authentication, @PathVariable UUID projectId,
			@PathVariable UUID vendorId) {
		return alerts.mute(me(authentication), projectId, vendorId, false);
	}
}
