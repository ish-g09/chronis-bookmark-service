package com.chronis.bookmark;

import org.springframework.boot.SpringApplication;

public class TestChronisBookmarkServiceApplication {

	public static void main(String[] args) {
		SpringApplication.from(ChronisBookmarkServiceApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
