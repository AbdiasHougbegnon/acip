package dev.acip;

import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "acip.internal.token=test-token")
class BackendApplicationTests {

	@Test
	void contextLoadsAndMigrationsApply() {
	}

}
