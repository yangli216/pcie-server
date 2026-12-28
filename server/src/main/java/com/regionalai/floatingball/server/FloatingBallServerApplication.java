package com.regionalai.floatingball.server;

import com.regionalai.floatingball.server.common.config.BuildIdentity;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class FloatingBallServerApplication {

    public static void main(String[] args) {
        String commit = BuildIdentity.sourceCommit();
        System.out.println("[PCIE Build] serverCommit=" + (commit == null ? "unknown" : commit));
        SpringApplication.run(FloatingBallServerApplication.class, args);
    }
}
