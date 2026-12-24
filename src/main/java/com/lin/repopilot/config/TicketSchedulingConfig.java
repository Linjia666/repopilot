package com.lin.repopilot.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables the ticket reconciliation scheduler. The interval is configured through
 * {@code repopilot.ticket.reconcile-interval-ms} with a 2000 ms default in the job itself, so no
 * application.properties change is required.
 */
@Configuration
@EnableScheduling
public class TicketSchedulingConfig {
}
