package dev.acip.aitasks.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.acip.aitasks.domain.AiTaskStatus;
import dev.acip.aitasks.domain.RunMetadata;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** Messages de l'API interne du worker. Miroir de contracts/ai-task.v1.schema.json. */
public final class WorkerContracts {

	private WorkerContracts() {
	}

	public record LeaseRequest(@NotBlank @Size(max = 100) String workerId, @NotEmpty List<@NotBlank String> types) {
	}

	public record LeasedTask(UUID id, String type, Map<String, Object> payload, int priority, int attempt,
			int maxAttempts, UUID leaseToken, Instant leaseExpiresAt) {
	}

	public record HeartbeatRequest(@NotNull UUID leaseToken) {
	}

	public record RunMetadataDto(String model, String modelDigest, String promptVersion, @NotNull Instant startedAt,
			@PositiveOrZero long durationMs, @PositiveOrZero Integer promptTokens,
			@PositiveOrZero Integer outputTokens) {

		RunMetadata toDomain() {
			return new RunMetadata(this.model, this.modelDigest, this.promptVersion, this.startedAt, this.durationMs,
					this.promptTokens, this.outputTokens);
		}
	}

	public record CompleteRequest(@NotNull UUID leaseToken, @NotNull Map<String, Object> result,
			@NotNull @Valid RunMetadataDto run) {
	}

	public record FailRequest(@NotNull UUID leaseToken, @NotBlank @Size(max = 4000) String error, boolean retryable,
			@Valid RunMetadataDto run) {
	}

	public record FailResponse(AiTaskStatus status) {
	}

	public record ReleaseRequest(@NotNull UUID leaseToken, @Min(0) @Max(3600) int delaySeconds,
			@NotBlank @Size(max = 1000) String reason) {
	}
}
