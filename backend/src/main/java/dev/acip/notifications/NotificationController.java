package dev.acip.notifications;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.acip.notifications.NotificationService.Notification;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/notifications")
class NotificationController {

	private final NotificationService notifications;

	NotificationController(NotificationService notifications) {
		this.notifications = notifications;
	}

	@GetMapping
	List<Notification> list(@RequestParam(defaultValue = "false") boolean unread) {
		return this.notifications.list(unread);
	}

	@GetMapping("/summary")
	Map<String, Object> summary() {
		return Map.of("unread", this.notifications.unread(), "email", this.notifications.emailEnabled());
	}

	@PostMapping("/{id}/read")
	ResponseEntity<Void> read(@PathVariable UUID id) {
		this.notifications.markRead(id);
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/read-all")
	ResponseEntity<Void> readAll() {
		this.notifications.markAllRead();
		return ResponseEntity.noContent().build();
	}
}
