package com.voipmonitor;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * VoIP Network Monitor — Enterprise VoIP monitoring and analytics platform.
 *
 * Provides real-time monitoring of SIP call quality, trunk utilization,
 * device health, and network performance across VoIP infrastructure.
 */
@SpringBootApplication
@EnableAsync
@EnableScheduling
public class VoipMonitorApplication {

    public static void main(String[] args) {
        SpringApplication.run(VoipMonitorApplication.class, args);
    }
}
