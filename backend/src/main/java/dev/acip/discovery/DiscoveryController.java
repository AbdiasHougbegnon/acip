package dev.acip.discovery;

import java.util.List;
import java.util.UUID;

import dev.acip.discovery.DiscoveryService.Run;
import dev.acip.discovery.DiscoveryService.SourceView;
import tools.jackson.databind.JsonNode;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Sources de collecte : liste, réglages, historique des passages, collecte immédiate. */
@RestController
@RequestMapping("/api/v1/discovery")
class DiscoveryController {

	private final DiscoveryService discovery;

	DiscoveryController(DiscoveryService discovery) {
		this.discovery = discovery;
	}

	record SourceUpdate(Boolean enabled, JsonNode config) {
	}

	@GetMapping("/sources")
	List<SourceView> sources() {
		return this.discovery.sources();
	}

	@PutMapping("/sources/{id}")
	ResponseEntity<Void> update(@PathVariable UUID id, @RequestBody SourceUpdate update) {
		this.discovery.update(id, update.enabled(), update.config());
		return ResponseEntity.noContent().build();
	}

	@GetMapping("/runs")
	List<Run> runs() {
		return this.discovery.runs();
	}

	@PostMapping("/run")
	List<Run> run() {
		return this.discovery.runAll();
	}
}
