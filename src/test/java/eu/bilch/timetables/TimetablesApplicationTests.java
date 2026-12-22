package eu.bilch.timetables;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
		"bahn.api.client-id=test",
		"bahn.api.key=test"
})
class TimetablesApplicationTests {

	@Test
	void contextLoads() {
	}

}
