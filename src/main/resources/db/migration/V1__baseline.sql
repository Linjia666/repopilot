CREATE TABLE IF NOT EXISTS repository (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner VARCHAR(100) NOT NULL,
    name VARCHAR(100) NOT NULL,
    full_name VARCHAR(201) NOT NULL,
    html_url VARCHAR(500) NOT NULL,
    default_branch VARCHAR(255) NOT NULL,
    size_kb BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_repository_owner_name (owner, name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS repository_snapshot (
    id BIGINT NOT NULL AUTO_INCREMENT,
    repository_id BIGINT NOT NULL,
    commit_sha CHAR(40) NOT NULL,
    branch VARCHAR(255) NOT NULL,
    workspace_path VARCHAR(255) NOT NULL,
    file_count INT NOT NULL DEFAULT 0,
    total_bytes BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_snapshot_repository_sha (repository_id, commit_sha),
    CONSTRAINT fk_snapshot_repository FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS clone_job (
    id BIGINT NOT NULL AUTO_INCREMENT,
    repository_id BIGINT NOT NULL,
    snapshot_id BIGINT NULL,
    status VARCHAR(16) NOT NULL,
    error_code VARCHAR(40) NULL,
    error_message VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME NULL,
    finished_at DATETIME NULL,
    PRIMARY KEY (id),
    KEY idx_clone_job_repository (repository_id),
    CONSTRAINT fk_clone_job_repository FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
    CONSTRAINT fk_clone_job_snapshot FOREIGN KEY (snapshot_id) REFERENCES repository_snapshot (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS analysis_task (
    id BIGINT NOT NULL AUTO_INCREMENT,
    repository_id BIGINT NOT NULL,
    snapshot_id BIGINT NULL,
    task_type VARCHAR(50) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_analysis_task_repository (repository_id),
    CONSTRAINT fk_analysis_task_repository FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
    CONSTRAINT fk_analysis_task_snapshot FOREIGN KEY (snapshot_id) REFERENCES repository_snapshot (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS index_job (
    id BIGINT NOT NULL AUTO_INCREMENT,
    snapshot_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    total_files INT NOT NULL DEFAULT 0,
    processed_files INT NOT NULL DEFAULT 0,
    parsed INT NOT NULL DEFAULT 0,
    parse_failed INT NOT NULL DEFAULT 0,
    skipped INT NOT NULL DEFAULT 0,
    skipped_sensitive INT NOT NULL DEFAULT 0,
    symbol_count INT NOT NULL DEFAULT 0,
    call_edge_count INT NOT NULL DEFAULT 0,
    resolved INT NOT NULL DEFAULT 0,
    unresolved INT NOT NULL DEFAULT 0,
    duration_ms BIGINT NULL,
    error_code VARCHAR(40) NULL,
    error_message VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    KEY idx_index_job_snapshot (snapshot_id),
    KEY idx_index_job_status (status),
    CONSTRAINT fk_index_job_snapshot FOREIGN KEY (snapshot_id) REFERENCES repository_snapshot (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS indexed_file (
    id BIGINT NOT NULL AUTO_INCREMENT,
    index_job_id BIGINT NOT NULL,
    path VARCHAR(700) NOT NULL,
    language VARCHAR(32) NULL,
    size_bytes BIGINT NOT NULL DEFAULT 0,
    line_count INT NULL,
    parse_status VARCHAR(24) NOT NULL,
    parse_error VARCHAR(500) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_indexed_file_job_path (index_job_id, path),
    CONSTRAINT fk_indexed_file_job FOREIGN KEY (index_job_id) REFERENCES index_job (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS code_symbol (
    id BIGINT NOT NULL AUTO_INCREMENT,
    index_job_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    parent_symbol_id BIGINT NULL,
    kind VARCHAR(16) NOT NULL,
    name VARCHAR(255) NOT NULL,
    qualified_name VARCHAR(1024) NOT NULL,
    signature VARCHAR(1024) NOT NULL,
    qualified_signature VARCHAR(1024) NULL,
    visibility VARCHAR(16) NOT NULL,
    start_line INT NOT NULL,
    end_line INT NOT NULL,
    PRIMARY KEY (id),
    KEY idx_code_symbol_job_name (index_job_id, name),
    KEY idx_code_symbol_file (file_id),
    KEY idx_code_symbol_parent (parent_symbol_id),
    CONSTRAINT fk_code_symbol_job FOREIGN KEY (index_job_id) REFERENCES index_job (id) ON DELETE CASCADE,
    CONSTRAINT fk_code_symbol_file FOREIGN KEY (file_id) REFERENCES indexed_file (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS call_edge (
    id BIGINT NOT NULL AUTO_INCREMENT,
    index_job_id BIGINT NOT NULL,
    caller_symbol_id BIGINT NOT NULL,
    callee_symbol_id BIGINT NULL,
    callee_name VARCHAR(255) NOT NULL,
    callee_signature VARCHAR(1024) NULL,
    callee_qualified_name VARCHAR(1024) NULL,
    call_file_id BIGINT NOT NULL,
    call_line INT NOT NULL,
    resolution_status VARCHAR(16) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_call_edge_job_callee (index_job_id, callee_symbol_id),
    KEY idx_call_edge_job_caller (index_job_id, caller_symbol_id),
    KEY idx_call_edge_file (call_file_id),
    KEY idx_call_edge_callee_symbol (callee_symbol_id),
    KEY idx_call_edge_caller_symbol (caller_symbol_id),
    CONSTRAINT fk_call_edge_job FOREIGN KEY (index_job_id) REFERENCES index_job (id) ON DELETE CASCADE,
    CONSTRAINT fk_call_edge_caller FOREIGN KEY (caller_symbol_id) REFERENCES code_symbol (id) ON DELETE CASCADE,
    CONSTRAINT fk_call_edge_callee FOREIGN KEY (callee_symbol_id) REFERENCES code_symbol (id) ON DELETE CASCADE,
    CONSTRAINT fk_call_edge_file FOREIGN KEY (call_file_id) REFERENCES indexed_file (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS investigation_task (
    id BIGINT NOT NULL AUTO_INCREMENT,
    snapshot_id BIGINT NOT NULL,
    index_job_id BIGINT NULL,
    question VARCHAR(2000) NOT NULL,
    status VARCHAR(20) NOT NULL,
    model_name VARCHAR(100) NOT NULL,
    max_steps INT NOT NULL DEFAULT 0,
    max_duration_seconds INT NOT NULL DEFAULT 0,
    step_count INT NOT NULL DEFAULT 0,
    llm_rounds INT NOT NULL DEFAULT 0,
    tool_call_count INT NOT NULL DEFAULT 0,
    duplicate_call_count INT NOT NULL DEFAULT 0,
    duration_ms BIGINT NULL,
    error_code VARCHAR(40) NULL,
    error_message VARCHAR(500) NULL,
    report_json MEDIUMTEXT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    KEY idx_investigation_task_snapshot (snapshot_id, id),
    KEY idx_investigation_task_status (status),
    CONSTRAINT fk_investigation_task_snapshot FOREIGN KEY (snapshot_id) REFERENCES repository_snapshot (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS investigation_step (
    id BIGINT NOT NULL AUTO_INCREMENT,
    task_id BIGINT NOT NULL,
    seq INT NOT NULL,
    step_type VARCHAR(20) NOT NULL,
    tool_name VARCHAR(50) NULL,
    tool_args TEXT NULL,
    result_summary TEXT NULL,
    result_status VARCHAR(24) NULL,
    evidence_refs TEXT NULL,
    duration_ms BIGINT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_investigation_step_task_seq (task_id, seq),
    CONSTRAINT fk_investigation_step_task FOREIGN KEY (task_id) REFERENCES investigation_task (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS patch_suggestion (
    id BIGINT NOT NULL AUTO_INCREMENT,
    investigation_task_id BIGINT NOT NULL,
    version INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    model_name VARCHAR(100) NOT NULL,
    diff_text MEDIUMTEXT NULL,
    edits_json MEDIUMTEXT NULL,
    validation_json MEDIUMTEXT NULL,
    error_code VARCHAR(40) NULL,
    error_message VARCHAR(500) NULL,
    duration_ms BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_patch_task_version (investigation_task_id, version),
    KEY idx_patch_task (investigation_task_id, id),
    CONSTRAINT fk_patch_task FOREIGN KEY (investigation_task_id) REFERENCES investigation_task (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS patch_validation (
    id BIGINT NOT NULL AUTO_INCREMENT,
    patch_suggestion_id BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL,
    error_code VARCHAR(40) NULL,
    error_message VARCHAR(500) NULL,
    log_text MEDIUMTEXT NULL,
    exit_code INT NULL,
    image VARCHAR(200) NULL,
    duration_ms BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    KEY idx_patch_validation_patch (patch_suggestion_id, id),
    CONSTRAINT fk_patch_validation_patch FOREIGN KEY (patch_suggestion_id)
        REFERENCES patch_suggestion (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS secret_scan (
    id BIGINT NOT NULL AUTO_INCREMENT,
    index_job_id BIGINT NOT NULL,
    files_scanned INT NOT NULL DEFAULT 0,
    files_skipped_sensitive INT NOT NULL DEFAULT 0,
    finding_count INT NOT NULL DEFAULT 0,
    truncated TINYINT(1) NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_secret_scan_job (index_job_id),
    CONSTRAINT fk_secret_scan_job FOREIGN KEY (index_job_id) REFERENCES index_job (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS secret_finding (
    id BIGINT NOT NULL AUTO_INCREMENT,
    index_job_id BIGINT NOT NULL,
    path VARCHAR(700) NOT NULL,
    line_no INT NOT NULL,
    finding_type VARCHAR(32) NOT NULL,
    masked_snippet VARCHAR(120) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_secret_finding_job (index_job_id, path, line_no),
    CONSTRAINT fk_secret_finding_job FOREIGN KEY (index_job_id) REFERENCES index_job (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS bug_ticket (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_no VARCHAR(32) NOT NULL,
    title VARCHAR(200) NOT NULL,
    description MEDIUMTEXT NOT NULL,
    priority VARCHAR(8) NOT NULL,
    bug_type VARCHAR(24) NOT NULL,
    status VARCHAR(24) NOT NULL,
    repository_id BIGINT NOT NULL,
    snapshot_id BIGINT NULL,
    commit_sha CHAR(40) NULL,
    branch VARCHAR(255) NULL,
    environment VARCHAR(64) NULL,
    trace_id VARCHAR(128) NULL,
    error_fingerprint CHAR(64) NULL,
    stack_log MEDIUMTEXT NULL,
    reporter VARCHAR(64) NOT NULL,
    assignee VARCHAR(64) NULL,
    resolution_code VARCHAR(24) NULL,
    resolution_summary TEXT NULL,
    resolved_at DATETIME NULL,
    rejected_reason VARCHAR(500) NULL,
    lock_version INT NOT NULL DEFAULT 0,
    deleted_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_bug_ticket_no (ticket_no),
    KEY idx_bug_ticket_status_priority (status, priority, created_at),
    KEY idx_bug_ticket_repository (repository_id, created_at),
    KEY idx_bug_ticket_trace (trace_id),
    KEY idx_bug_ticket_fingerprint (error_fingerprint),
    KEY idx_bug_ticket_snapshot (snapshot_id),
    CONSTRAINT fk_bug_ticket_repository FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE RESTRICT,
    CONSTRAINT fk_bug_ticket_snapshot FOREIGN KEY (snapshot_id) REFERENCES repository_snapshot (id) ON DELETE SET NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_investigation (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    investigation_task_id BIGINT NOT NULL,
    relation_type VARCHAR(24) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_ticket_investigation (ticket_id, investigation_task_id),
    KEY idx_ticket_investigation_ticket (ticket_id, id),
    KEY idx_ticket_investigation_task (investigation_task_id),
    CONSTRAINT fk_ticket_investigation_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE,
    CONSTRAINT fk_ticket_investigation_task FOREIGN KEY (investigation_task_id)
        REFERENCES investigation_task (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_audit (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    entity_type VARCHAR(32) NOT NULL,
    entity_id BIGINT NULL,
    action VARCHAR(48) NOT NULL,
    from_state VARCHAR(24) NULL,
    to_state VARCHAR(24) NULL,
    actor_type VARCHAR(16) NOT NULL,
    actor VARCHAR(64) NOT NULL,
    detail_json MEDIUMTEXT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_ticket_audit_ticket (ticket_id, created_at),
    KEY idx_ticket_audit_entity (entity_type, entity_id),
    CONSTRAINT fk_ticket_audit_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_comment (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    author VARCHAR(64) NOT NULL,
    comment_type VARCHAR(24) NOT NULL,
    content TEXT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_ticket_comment_ticket (ticket_id, id),
    CONSTRAINT fk_ticket_comment_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS business_module (
    id BIGINT NOT NULL AUTO_INCREMENT,
    repository_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    summary VARCHAR(500) NULL,
    description MEDIUMTEXT NULL,
    owner VARCHAR(64) NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    lock_version INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_business_module_repo_name (repository_id, name),
    KEY idx_business_module_repo_updated (repository_id, updated_at),
    CONSTRAINT fk_business_module_repository FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS business_asset (
    id BIGINT NOT NULL AUTO_INCREMENT,
    module_id BIGINT NOT NULL,
    asset_type VARCHAR(24) NOT NULL,
    name VARCHAR(200) NOT NULL,
    identifier VARCHAR(500) NULL,
    detail VARCHAR(2000) NULL,
    url VARCHAR(1000) NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_business_asset_module_type_name (module_id, asset_type, name),
    KEY idx_business_asset_module (module_id, id),
    CONSTRAINT fk_business_asset_module FOREIGN KEY (module_id) REFERENCES business_module (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS business_code_ref (
    id BIGINT NOT NULL AUTO_INCREMENT,
    module_id BIGINT NOT NULL,
    file_path VARCHAR(500) NOT NULL,
    qualified_name VARCHAR(300) NOT NULL,
    ref_key CHAR(64) NOT NULL,
    validation_status VARCHAR(16) NOT NULL,
    validated_snapshot_id BIGINT NULL,
    validated_index_job_id BIGINT NULL,
    validated_at DATETIME NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_business_code_ref_module_key (module_id, ref_key),
    KEY idx_business_code_ref_module (module_id, id),
    KEY idx_business_code_ref_status (validation_status),
    CONSTRAINT fk_business_code_ref_module FOREIGN KEY (module_id) REFERENCES business_module (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_business_module (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    module_id BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_ticket_business_module (ticket_id, module_id),
    KEY idx_ticket_business_module_module (module_id, id),
    CONSTRAINT fk_ticket_business_module_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE,
    CONSTRAINT fk_ticket_business_module_module FOREIGN KEY (module_id) REFERENCES business_module (id) ON DELETE RESTRICT
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS impact_analysis (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    repository_id BIGINT NOT NULL,
    base_snapshot_id BIGINT NOT NULL,
    base_index_job_id BIGINT NOT NULL,
    generated_by VARCHAR(64) NOT NULL,
    inference_status VARCHAR(24) NOT NULL DEFAULT 'NOT_REQUESTED',
    model_name VARCHAR(100) NULL,
    inference_error_code VARCHAR(48) NULL,
    inference_error_message VARCHAR(500) NULL,
    inference_note VARCHAR(1000) NULL,
    inference_generated_at DATETIME NULL,
    static_count INT NOT NULL DEFAULT 0,
    inference_count INT NOT NULL DEFAULT 0,
    confirmed_count INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_impact_analysis_ticket (ticket_id, id),
    KEY idx_impact_analysis_status (inference_status),
    CONSTRAINT fk_impact_analysis_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE,
    CONSTRAINT fk_impact_analysis_repository FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS impact_item (
    id BIGINT NOT NULL AUTO_INCREMENT,
    analysis_id BIGINT NOT NULL,
    item_status VARCHAR(24) NOT NULL,
    category VARCHAR(32) NOT NULL,
    title VARCHAR(200) NOT NULL,
    detail VARCHAR(2000) NULL,
    evidence_file VARCHAR(500) NULL,
    evidence_start_line INT NULL,
    evidence_end_line INT NULL,
    evidence_index_job_id BIGINT NULL,
    evidence_ref VARCHAR(500) NULL,
    related_module_id BIGINT NULL,
    related_module_name VARCHAR(100) NULL,
    related_asset_id BIGINT NULL,
    related_asset_name VARCHAR(200) NULL,
    confirmed_by VARCHAR(64) NULL,
    confirmed_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_impact_item_analysis (analysis_id, id),
    KEY idx_impact_item_status (analysis_id, item_status),
    CONSTRAINT fk_impact_item_analysis FOREIGN KEY (analysis_id) REFERENCES impact_analysis (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_patch_review (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    investigation_task_id BIGINT NOT NULL,
    patch_suggestion_id BIGINT NOT NULL,
    patch_version INT NOT NULL,
    patch_validation_id BIGINT NOT NULL,
    diff_hash CHAR(64) NOT NULL,
    decision VARCHAR(24) NOT NULL,
    reviewer VARCHAR(64) NOT NULL,
    reason VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_patch_review_ticket (ticket_id, id),
    KEY idx_patch_review_patch (patch_suggestion_id, id),
    CONSTRAINT fk_patch_review_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_patch_delivery (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    review_id BIGINT NOT NULL,
    patch_suggestion_id BIGINT NOT NULL,
    patch_version INT NOT NULL,
    patch_validation_id BIGINT NOT NULL,
    diff_hash CHAR(64) NOT NULL,
    filename VARCHAR(200) NOT NULL,
    diff_bytes BIGINT NOT NULL,
    delivered_by VARCHAR(64) NOT NULL,
    delivered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_patch_delivery_ticket (ticket_id),
    KEY idx_patch_delivery_review (review_id),
    CONSTRAINT fk_patch_delivery_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS test_quality_summary (
    id BIGINT NOT NULL AUTO_INCREMENT,
    patch_validation_id BIGINT NOT NULL,
    report_status VARCHAR(24) NOT NULL,
    reason_code VARCHAR(40) NULL,
    reason VARCHAR(500) NULL,
    parse_note VARCHAR(500) NULL,
    test_verdict VARCHAR(24) NOT NULL,
    validation_status VARCHAR(24) NOT NULL,
    total_count INT NULL,
    passed_count INT NULL,
    failed_count INT NULL,
    error_count INT NULL,
    skipped_count INT NULL,
    case_duration_ms BIGINT NULL,
    report_file_count INT NULL,
    cases_truncated TINYINT(1) NOT NULL DEFAULT 0,
    coverage_status VARCHAR(24) NOT NULL DEFAULT 'NOT_AVAILABLE',
    line_coverage_pct DECIMAL(5,2) NULL,
    branch_coverage_pct DECIMAL(5,2) NULL,
    baseline_validation_id BIGINT NULL,
    baseline_report_status VARCHAR(24) NULL,
    compare_status VARCHAR(24) NOT NULL DEFAULT 'NOT_COMPARED',
    compare_note VARCHAR(500) NULL,
    new_failure_count INT NULL,
    fixed_failure_count INT NULL,
    unchanged_failure_count INT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_test_quality_summary_validation (patch_validation_id),
    KEY idx_test_quality_summary_baseline (baseline_validation_id),
    CONSTRAINT fk_test_quality_summary_validation FOREIGN KEY (patch_validation_id)
        REFERENCES patch_validation (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS test_case_result (
    id BIGINT NOT NULL AUTO_INCREMENT,
    summary_id BIGINT NOT NULL,
    patch_validation_id BIGINT NOT NULL,
    suite_name VARCHAR(500) NULL,
    classname VARCHAR(500) NULL,
    test_name VARCHAR(500) NOT NULL,
    case_key_hash CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    duration_ms BIGINT NULL,
    failure_message VARCHAR(1000) NULL,
    failure_detail VARCHAR(4000) NULL,
    compare_tag VARCHAR(24) NOT NULL DEFAULT 'NONE',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_test_case_summary (summary_id, id),
    KEY idx_test_case_validation (patch_validation_id, id),
    KEY idx_test_case_status (summary_id, status),
    KEY idx_test_case_compare (summary_id, compare_tag),
    CONSTRAINT fk_test_case_summary FOREIGN KEY (summary_id)
        REFERENCES test_quality_summary (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS knowledge_entry (
    id BIGINT NOT NULL AUTO_INCREMENT,
    source_ticket_id BIGINT NOT NULL,
    source_task_id BIGINT NULL,
    repository_id BIGINT NOT NULL,
    error_fingerprint CHAR(64) NULL,
    title VARCHAR(200) NOT NULL,
    root_cause TEXT NOT NULL,
    fix_summary TEXT NOT NULL,
    verification_summary TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    redaction_applied TINYINT(1) NOT NULL DEFAULT 0,
    edited_by VARCHAR(64) NULL,
    published_by VARCHAR(64) NULL,
    published_at DATETIME NULL,
    lock_version INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_knowledge_source_ticket (source_ticket_id),
    KEY idx_knowledge_repo_status_fp (repository_id, status, error_fingerprint),
    KEY idx_knowledge_status_updated (status, updated_at),
    CONSTRAINT fk_knowledge_source_ticket FOREIGN KEY (source_ticket_id)
        REFERENCES bug_ticket (id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_repository FOREIGN KEY (repository_id)
        REFERENCES repository (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS knowledge_ref (
    id BIGINT NOT NULL AUTO_INCREMENT,
    knowledge_id BIGINT NOT NULL,
    ref_type VARCHAR(32) NOT NULL,
    ref_id BIGINT NOT NULL,
    ref_label VARCHAR(500) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_knowledge_ref (knowledge_id, ref_type, ref_id),
    KEY idx_knowledge_ref_type (ref_type, ref_id),
    CONSTRAINT fk_knowledge_ref_entry FOREIGN KEY (knowledge_id)
        REFERENCES knowledge_entry (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS event_service_mapping (
    id BIGINT NOT NULL AUTO_INCREMENT,
    service_name VARCHAR(100) NOT NULL,
    repository_id BIGINT NOT NULL,
    snapshot_id BIGINT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_event_service_name (service_name),
    KEY idx_event_service_repo (repository_id),
    CONSTRAINT fk_event_service_repository FOREIGN KEY (repository_id)
        REFERENCES repository (id) ON DELETE RESTRICT,
    CONSTRAINT fk_event_service_snapshot FOREIGN KEY (snapshot_id)
        REFERENCES repository_snapshot (id) ON DELETE SET NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS event_ingest (
    id BIGINT NOT NULL AUTO_INCREMENT,
    event_id VARCHAR(128) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    service_name VARCHAR(100) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    error_type VARCHAR(100) NULL,
    anomaly_code VARCHAR(100) NULL,
    error_fingerprint CHAR(64) NULL,
    fingerprint_source VARCHAR(16) NOT NULL DEFAULT 'STACK',
    merge_key CHAR(64) NULL,
    trace_id VARCHAR(128) NULL,
    environment VARCHAR(64) NULL,
    occurred_at DATETIME NULL,
    title VARCHAR(200) NOT NULL,
    description MEDIUMTEXT NOT NULL,
    stack_log MEDIUMTEXT NULL,
    business_context_json MEDIUMTEXT NULL,
    redaction_applied TINYINT(1) NOT NULL DEFAULT 0,
    status VARCHAR(24) NOT NULL,
    decision_reason VARCHAR(500) NULL,
    primary_event_id BIGINT NULL,
    ticket_id BIGINT NULL,
    merge_count INT NOT NULL DEFAULT 1,
    retry_count INT NOT NULL DEFAULT 0,
    last_error_code VARCHAR(48) NULL,
    last_error_message VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_event_ingest_event_id (event_id),
    KEY idx_event_ingest_merge (merge_key, created_at),
    KEY idx_event_ingest_service_created (service_name, created_at),
    KEY idx_event_ingest_fingerprint (error_fingerprint),
    KEY idx_event_ingest_status_retry (status, retry_count, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS runtime_log_entry (
    id BIGINT NOT NULL AUTO_INCREMENT,
    log_id VARCHAR(128) NOT NULL,
    service_name VARCHAR(100) NOT NULL,
    trace_id VARCHAR(128) NULL,
    level VARCHAR(16) NOT NULL,
    event_name VARCHAR(100) NULL,
    message MEDIUMTEXT NOT NULL,
    occurred_at DATETIME NULL,
    received_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    source VARCHAR(16) NOT NULL DEFAULT 'UPLOAD',
    payload_hash CHAR(64) NOT NULL,
    redaction_applied TINYINT(1) NOT NULL DEFAULT 0,
    retention_until DATETIME NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_runtime_log_id (log_id),
    KEY idx_runtime_log_trace (trace_id, occurred_at),
    KEY idx_runtime_log_service_time (service_name, occurred_at),
    KEY idx_runtime_log_level_time (service_name, level, occurred_at),
    KEY idx_runtime_log_retention (retention_until)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS runtime_business_record (
    id BIGINT NOT NULL AUTO_INCREMENT,
    service_name VARCHAR(100) NOT NULL,
    record_type VARCHAR(32) NOT NULL,
    record_key VARCHAR(128) NOT NULL,
    trace_id VARCHAR(128) NULL,
    occurred_at DATETIME NULL,
    captured_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    data_json MEDIUMTEXT NOT NULL,
    redaction_applied TINYINT(1) NOT NULL DEFAULT 0,
    payload_hash CHAR(64) NOT NULL,
    retention_until DATETIME NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_runtime_business_key (service_name, record_type, record_key, payload_hash),
    KEY idx_runtime_business_trace (service_name, trace_id),
    KEY idx_runtime_business_type_key (service_name, record_type, record_key),
    KEY idx_runtime_business_retention (retention_until)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS runtime_evidence_citation (
    id BIGINT NOT NULL AUTO_INCREMENT,
    task_id BIGINT NOT NULL,
    citation_type VARCHAR(24) NOT NULL,
    source_id VARCHAR(128) NOT NULL,
    trace_id VARCHAR(128) NULL,
    record_key VARCHAR(128) NULL,
    note VARCHAR(1000) NULL,
    queried_at DATETIME NOT NULL,
    verified_at DATETIME NOT NULL,
    status VARCHAR(16) NOT NULL,
    reject_reason VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_runtime_citation_task (task_id, status),
    KEY idx_runtime_citation_source (citation_type, source_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS patch_repair_loop (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    investigation_task_id BIGINT NOT NULL,
    initial_patch_suggestion_id BIGINT NOT NULL,
    initial_patch_version INT NOT NULL,
    initial_validation_id BIGINT NULL,
    status VARCHAR(24) NOT NULL,
    max_rounds INT NOT NULL,
    rounds_used INT NOT NULL DEFAULT 0,
    final_patch_suggestion_id BIGINT NULL,
    final_patch_version INT NULL,
    final_validation_id BIGINT NULL,
    error_code VARCHAR(40) NULL,
    error_message VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME NULL,
    finished_at DATETIME NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_repair_loop_initial_patch (ticket_id, investigation_task_id, initial_patch_suggestion_id),
    KEY idx_repair_loop_ticket (ticket_id, id),
    KEY idx_repair_loop_task (investigation_task_id, id),
    KEY idx_repair_loop_status (status),
    CONSTRAINT fk_repair_loop_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS patch_repair_round (
    id BIGINT NOT NULL AUTO_INCREMENT,
    loop_id BIGINT NOT NULL,
    ticket_id BIGINT NOT NULL,
    investigation_task_id BIGINT NOT NULL,
    round_no INT NOT NULL,
    status VARCHAR(24) NOT NULL,
    failure_stage VARCHAR(24) NULL,
    source_patch_suggestion_id BIGINT NOT NULL,
    source_patch_version INT NOT NULL,
    source_validation_id BIGINT NULL,
    feedback_summary VARCHAR(500) NULL,
    feedback_json MEDIUMTEXT NULL,
    generated_patch_suggestion_id BIGINT NULL,
    generated_patch_version INT NULL,
    patch_model_name VARCHAR(100) NULL,
    validation_id BIGINT NULL,
    validation_status VARCHAR(24) NULL,
    validation_error_code VARCHAR(40) NULL,
    validation_error_message VARCHAR(500) NULL,
    test_quality_summary_id BIGINT NULL,
    llm_call_count INT NOT NULL DEFAULT 0,
    error_code VARCHAR(40) NULL,
    error_message VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at DATETIME NULL,
    finished_at DATETIME NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_repair_round_loop_no (loop_id, round_no),
    KEY idx_repair_round_ticket (ticket_id, id),
    KEY idx_repair_round_loop (loop_id, round_no),
    CONSTRAINT fk_repair_round_loop FOREIGN KEY (loop_id) REFERENCES patch_repair_loop (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS ticket_pull_request (
    id BIGINT NOT NULL AUTO_INCREMENT,
    ticket_id BIGINT NOT NULL,
    delivery_id BIGINT NOT NULL,
    review_id BIGINT NOT NULL,
    patch_suggestion_id BIGINT NOT NULL,
    patch_version INT NOT NULL,
    patch_validation_id BIGINT NOT NULL,
    diff_hash CHAR(64) NOT NULL,
    repository_id BIGINT NOT NULL,
    base_branch VARCHAR(255) NOT NULL,
    base_commit_sha CHAR(40) NOT NULL,
    branch_name VARCHAR(255) NOT NULL,
    commit_sha CHAR(40) NOT NULL,
    pr_number INT NOT NULL,
    pr_url VARCHAR(500) NOT NULL,
    pr_state VARCHAR(16) NOT NULL,
    ci_status VARCHAR(16) NOT NULL,
    ci_summary VARCHAR(1000) NULL,
    ci_checked_at DATETIME NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_pr_ticket (ticket_id),
    UNIQUE KEY uk_pr_repo_branch (repository_id, branch_name),
    KEY idx_pr_repo (repository_id, id),
    CONSTRAINT fk_pr_ticket FOREIGN KEY (ticket_id) REFERENCES bug_ticket (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
