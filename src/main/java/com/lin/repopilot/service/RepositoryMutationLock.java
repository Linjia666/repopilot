package com.lin.repopilot.service;

import org.springframework.stereotype.Component;

/**
 * Single monitor shared by repository mutations (create/sync/delete) and index job creation, so a
 * repository cannot be deleted between the active-index check and the insertion of a new index job.
 * The critical sections only wrap short DB work and never network or worker execution.
 */
@Component
public class RepositoryMutationLock {
}
