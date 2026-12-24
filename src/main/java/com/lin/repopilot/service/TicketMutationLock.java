package com.lin.repopilot.service;

import org.springframework.stereotype.Component;

/**
 * Single in-process monitor shared by ticket writes (create/update/comment) and ticket workflow
 * actions (start investigation, confirm, reinvestigate, reject, delete, reconcile). It serializes
 * short DB sections so a state-changing action cannot interleave with a running investigation
 * link step and leave an unlinked task behind, and a ticket insert cannot race with repository
 * deletion. Cross-instance safety still relies on conditional UPDATEs (status + lock_version).
 */
@Component
public class TicketMutationLock {
}
