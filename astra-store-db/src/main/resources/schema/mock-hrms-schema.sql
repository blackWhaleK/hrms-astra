CREATE TABLE IF NOT EXISTS mock_hrms_departments (
    dept_id        VARCHAR(64) PRIMARY KEY,
    name           VARCHAR(128) NOT NULL,
    parent_dept_id VARCHAR(64)
);

CREATE TABLE IF NOT EXISTS mock_hrms_employees (
    rlzy_id         VARCHAR(64) PRIMARY KEY,
    name            VARCHAR(128) NOT NULL,
    dept_id         VARCHAR(64) NOT NULL,
    manager_rlzy_id VARCHAR(64),
    role            VARCHAR(32) NOT NULL CHECK (role IN ('EMPLOYEE', 'MANAGER', 'HRBP', 'ADMIN')),
    job_title       VARCHAR(128) NOT NULL,
    phone           VARCHAR(32) NOT NULL,
    identity_number VARCHAR(32) NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_mock_hrms_employee_manager ON mock_hrms_employees (manager_rlzy_id);
CREATE INDEX IF NOT EXISTS idx_mock_hrms_employee_department ON mock_hrms_employees (dept_id);

CREATE TABLE IF NOT EXISTS mock_hrms_hrbp_departments (
    rlzy_id VARCHAR(64) NOT NULL,
    dept_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (rlzy_id, dept_id)
);

CREATE TABLE IF NOT EXISTS mock_hrms_leave_balances (
    rlzy_id        VARCHAR(64) NOT NULL,
    leave_type     VARCHAR(32) NOT NULL,
    remaining_days NUMERIC(5,2) NOT NULL CHECK (remaining_days >= 0),
    PRIMARY KEY (rlzy_id, leave_type)
);

CREATE TABLE IF NOT EXISTS mock_hrms_leave_records (
    record_id   VARCHAR(64) PRIMARY KEY,
    rlzy_id     VARCHAR(64) NOT NULL,
    leave_type  VARCHAR(32) NOT NULL,
    start_date  VARCHAR(10) NOT NULL,
    end_date    VARCHAR(10) NOT NULL CHECK (end_date >= start_date),
    status      VARCHAR(32) NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_mock_hrms_leave_employee_date ON mock_hrms_leave_records (rlzy_id, start_date);

CREATE TABLE IF NOT EXISTS mock_hrms_attendance_records (
    rlzy_id     VARCHAR(64) NOT NULL,
    work_date   VARCHAR(10) NOT NULL,
    clock_in    TIME,
    clock_out   TIME,
    status      VARCHAR(32) NOT NULL,
    PRIMARY KEY (rlzy_id, work_date)
);

CREATE TABLE IF NOT EXISTS mock_hrms_payslips (
    rlzy_id     VARCHAR(64) NOT NULL,
    pay_month   VARCHAR(10) NOT NULL CHECK (SUBSTR(pay_month, 9, 2) = '01'),
    gross_pay   NUMERIC(12,2) NOT NULL,
    deductions  NUMERIC(12,2) NOT NULL,
    net_pay     NUMERIC(12,2) NOT NULL,
    PRIMARY KEY (rlzy_id, pay_month)
);

CREATE TABLE IF NOT EXISTS mock_hrms_write_receipts (
    effect_id       VARCHAR(64) PRIMARY KEY,
    rlzy_id         VARCHAR(64) NOT NULL,
    target_rlzy_id  VARCHAR(64),
    operation       VARCHAR(64) NOT NULL,
    arguments       TEXT NOT NULL,
    receipt_id      VARCHAR(64) NOT NULL UNIQUE,
    status          VARCHAR(32) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_mock_parent_department ON mock_hrms_departments (parent_dept_id);
CREATE INDEX IF NOT EXISTS idx_mock_hrbp_department ON mock_hrms_hrbp_departments (dept_id);
CREATE INDEX IF NOT EXISTS idx_mock_receipt_actor ON mock_hrms_write_receipts (rlzy_id);
CREATE INDEX IF NOT EXISTS idx_mock_receipt_target ON mock_hrms_write_receipts (target_rlzy_id);
