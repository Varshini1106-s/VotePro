package com.voting.votingportal;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class VotingPortalApplication {

    public static void main(String[] args) {
        SpringApplication.run(VotingPortalApplication.class, args);
    }

}
