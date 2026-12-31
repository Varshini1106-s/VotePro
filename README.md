# VotePro — Election Management Platform

VotePro is a full-stack institutional and educational election management platform built with **Java 17**, **Spring Boot 4.0.5**, **Spring Data JPA**, and **MySQL 8.0**. Designed as a modular monolithic application, it separates voter-facing ballot workflows from an ERP-style administrator console governing multi-election lifecycles, candidate and symbol allocations, election-specific electoral rolls, automated result declarations, and audit-grade reporting.

> **Educational & Institutional Simulation Scope:** VotePro is built for institutional demonstrations and engineering portfolios using synthetic data. It does not perform government identity verification and is **not** certified or intended for public or governmental elections without independent security, legal, and compliance assessment.

---

## 1. Project Overview

Institutional elections require strict separation between voter identity verification, ballot secrecy, election-specific eligibility, and post-closure result governance. VotePro addresses these requirements in a single cohesive platform:

- **Voter Portal**: Provides guided registration, admin-issued account activation, election-specific ballot rendering, transactional vote casting with duplicate-vote prevention, confirmation receipts, and printable A4 voting acknowledgements.
- **Administrator Console**: Delivers role-based governance (`ADMIN` and `READ_ONLY_ADMIN`) across election scheduling, live polling extensions, candidate/symbol management, electoral roll approvals, automated winner/tie/NOTA detection, and historical archives.
- **Audit & Reporting Engine**: Generates election-scoped CSV, multi-sheet Excel (`.xlsx`), and A4 PDF reports—including participation records, consolidated analytical summaries, and cancellation reports—without compromising Secret Ballot confidentiality.

---

## 2. Technology Stack

| Layer | Technology / Library | Purpose |
| :--- | :--- | :--- |
| **Language & Runtime** | Java 17 | Core backend language |
| **Application Framework** | Spring Boot 4.0.5 (`spring-boot-starter-webmvc`, `spring-boot-starter-data-jpa`) | REST APIs, MVC routing, transaction management, JPA/Hibernate persistence |
| **Security & Crypto** | `spring-security-crypto`, ZXing `3.5.3` | PBKDF2-HMAC-SHA256 password hashing, TOTP 2FA secret/QR generation, CSRF & session controls |
| **Database** | MySQL 8.0.16+ (`mysql-connector-j`, InnoDB) | Relational persistence, unique constraints, pessimistic row locking, `Asia/Kolkata` scheduling |
| **Reporting & Exports** | Apache POI `5.4.0` (`poi-ooxml`), OpenPDF `2.0.3`, Java2D | Multi-sheet `.xlsx` workbooks, styled A4 PDF documents, embedded analytical charts |
| **Frontend** | HTML5, CSS3, ES6 JavaScript | Dark-and-gold voter portal, collapsible ERP admin console, `@media print` receipts |
| **Build & Testing** | Maven (`mvnw` / `mvnw.cmd`), JUnit 5, Spring Boot Test | Dependency management, packaging, unit and integration test suites |

---

## 3. Core Features

### Voter Portal
- **Registration & Account Activation**: Server-side and real-time client validation (18+ age verification, Voter ID format `[A-Z]{3}[0-9]{7}`, 12-digit synthetic Aadhaar, 10-digit phone) with admin-issued one-time activation links (`activate.html`, `setpassword.html`).
- **Dynamic Homepage & Ballot Preview**: Live read-only preview on `home.html` synchronized with the active election lifecycle (`OPEN`, `SCHEDULED`, `CLOSED`, `RESULTS_DECLARED`, or `No Active Election` empty state).
- **Election-Specific Eligibility**: Enforces backend authorization so voters can access and cast ballots only in elections where they hold an `APPROVED` entry in `election_electors`.
- **Transactional Vote Submission & Duplicate Prevention**: Persists anonymous ballot selections and election-specific participation records within a single database transaction protected by pessimistic row locking and unique constraints.
- **Printable Voting Acknowledgements**: Displays an on-screen confirmation receipt and a dedicated white-and-gold A4 `@media print` acknowledgement slip (`vote.html`).

### Admin Console
- **Election Creation & Scheduling**: Supports `SECRET_BALLOT` (default) and synthetic `OPEN_BALLOT_DEMO` modes, candidate rules, NOTA configuration, and IST (`Asia/Kolkata`) opening/closing windows.
- **Automatic Polling Lifecycle**: Synchronizes `SCHEDULED -> OPEN` and `OPEN -> CLOSED` transitions automatically via scheduled backend checks without prematurely publishing results.
- **Extend Polling Time**: Allows authorized `ADMIN` users to extend an `OPEN` election's closing deadline via quick presets (`+15m`, `+30m`, `+1h`, `+2h`, `+24h`) or a custom IST timestamp with mandatory reason, re-authentication, and live countdown sync.
- **Election Cancellation & Draft Deletion**: Permanently deletes unused `DRAFT` elections (requiring typed `DELETE` confirmation and re-authentication) and cancels `SCHEDULED` or `OPEN` elections into a terminal `CANCELLED` state while preserving existing ballots and audit history.
- **Candidate & Symbol Management**: Includes 25 preloaded SVG symbols, custom symbol uploads, election-scoped symbol allocation uniqueness, candidate photo uploads, and bulk CSV candidate import with validation preview.
- **Individual & Bulk Electoral Roll Assignment**: Supports adding electors, bulk CSV import, assigning existing registered voters individually or in bulk to unlocked `DRAFT`/`SCHEDULED` elections, and locking the roll once polling opens.
- **Result Declaration & Historical Management**: Automatically detects winners, ties, NOTA outcomes, and zero-vote scenarios; publishes immutable `PublishedResult` snapshots with optional administrator remarks; and preserves `ARCHIVED` and `CANCELLED` records for read-only inspection.

### Reporting
- **Participation & Turnout Analysis**: Election-scoped `Voted` / `Not Voted` participation reports with masked Aadhaar and phone identifiers, search/filter controls, and CSV/Excel/PDF exports.
- **Candidate Results & Winner Analysis**: Post-closure rankings, vote counts, vote share percentages, winning margins, and embedded charts.
- **Consolidated Analytical Reports**: Multi-section executive reports (5-sheet `.xlsx`, A4 PDF with Java2D charts, CSV, and JSON preview).
- **Open Ballot Demo Individual Selection Report**: Strictly gated to synthetic `OPEN_BALLOT_DEMO` elections; blocked at the backend for `SECRET_BALLOT` elections.
- **Cancellation Summary Reports**: Dedicated preview, CSV, 3-sheet Excel, and A4 PDF exports clearly marked `CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED`.
- **Print Summary**: Dedicated analytical print view (`@media print`) from the Reports & Exports console.

---

## 4. Architecture

VotePro is implemented as a **modular monolithic Spring Boot application** with clear separation between voter endpoints, administrative governance, reporting services, and relational persistence.

```mermaid
flowchart TD
    VoterUI["Voter Portal (home.html, index.html, register.html, vote.html, results.html)"]
    AdminUI["Admin Console (admin-login.html, admin.html, admin.js, admin.css)"]

    subgraph WebLayer["REST Controllers & Session Boundary"]
        UserCtrl["UserController (/api/register, /api/login, /api/vote, /api/ballot)"]
        PublicCtrl["PublicResultsController (/api/public/results, /api/public/ballot-preview)"]
        AdminAuthCtrl["AdminAuthController (/api/admin/auth/*, 2FA, Re-Auth)"]
        AdminMgmtCtrl["AdminManagementController (/api/admin/*)"]
    end

    subgraph SecurityLayer["Authentication, RBAC & Audit"]
        AuthSvc["AdminAuthService & TotpService (PBKDF2, TOTP, Lockout, CSRF)"]
        AuditSvc["AuditService (Immutable Audit Trail)"]
    end

    subgraph ServiceLayer["Business & Reporting Services"]
        UserSvc["UserService (Voter Auth & Transactional Voting)"]
        ElectionSvc["ElectionService (Lifecycle, Scheduler, Polling Extension, Cancellation)"]
        RollSvc["ElectoralRollService & VoterManagementService"]
        CandSvc["CandidateSymbolService"]
        ReportSvc["ResultsAndReportsService, ComprehensiveReportService, VoterParticipationReportService, OpenBallotReportService"]
    end

    subgraph DataLayer["Spring Data JPA Repositories"]
        Repos["UserRepository, AdminUserRepository, ElectionRepository, CandidateRepository, SymbolRepository, SymbolAllocationRepository, ElectionElectorRepository, VoterParticipationRepository, BallotRepository, PublishedResultRepository, AuditLogRepository, SystemSettingRepository"]
    end

    MySQL[("MySQL 8.0 Database (InnoDB)")]

    VoterUI --> UserCtrl
    VoterUI --> PublicCtrl
    AdminUI --> AdminAuthCtrl
    AdminUI --> AdminMgmtCtrl

    AdminAuthCtrl --> AuthSvc
    AdminMgmtCtrl --> AuthSvc
    UserCtrl --> UserSvc
    PublicCtrl --> ElectionSvc
    PublicCtrl --> ReportSvc

    AdminMgmtCtrl --> ElectionSvc
    AdminMgmtCtrl --> RollSvc
    AdminMgmtCtrl --> CandSvc
    AdminMgmtCtrl --> ReportSvc

    UserSvc --> ElectionSvc
    UserSvc --> RollSvc
    ElectionSvc --> AuditSvc
    RollSvc --> AuditSvc
    CandSvc --> AuditSvc
    ReportSvc --> AuditSvc

    UserSvc --> Repos
    AuthSvc --> Repos
    AuditSvc --> Repos
    ElectionSvc --> Repos
    RollSvc --> Repos
    CandSvc --> Repos
    ReportSvc --> Repos

    Repos --> MySQL
```

---

## 5. Election Lifecycle

VotePro enforces a strict, database-backed election state machine evaluated in `Asia/Kolkata` (IST):

```mermaid
stateDiagram-v2
    [*] --> DRAFT: Create Election
    DRAFT --> [*]: Delete Draft (unused only, typed DELETE + re-auth)
    DRAFT --> SCHEDULED: Set IST Opening/Closing Windows
    DRAFT --> OPEN: Manual Open Polling (readiness checks pass)
    SCHEDULED --> OPEN: Automatic Scheduler or Manual Open
    OPEN --> OPEN: Extend Polling Time (re-auth + reason)
    OPEN --> CLOSED: Automatic Scheduler or Manual Close
    CLOSED --> RESULTS_DECLARED: Publish Results (re-auth + immutable snapshot)
    RESULTS_DECLARED --> ARCHIVED: Archive Election (read-only)

    SCHEDULED --> CANCELLED: Cancel Election (re-auth + mandatory reason)
    OPEN --> CANCELLED: Cancel Election (terminates voting, preserves ballots)
```

- **Readiness Guards**: Opening an election requires valid IST schedules, at least 2 active candidates with valid symbol allocations, at least 1 approved elector on the electoral roll, and no conflicting open election.
- **Polling Extension (`OPEN`)**: Extends the closing deadline atomically under pessimistic locking, refreshes the scheduler and countdowns across both portals, and logs an `ELECTION_POLLING_EXTENDED` audit entry.
- **Draft Deletion (`DRAFT`)**: Permitted only when polling has never opened and zero ballots, participations, or published results depend on the election.
- **Cancellation (`SCHEDULED` / `OPEN`)**: Immediately blocks ballot submissions and scheduler reopening while preserving all pre-existing ballots, participation records, and configuration for Cancellation Summary reporting.

---

## 6. Security and Data Integrity

- **Role-Based Access Control (RBAC)**: Separates `VOTER`, `ADMIN`, and `READ_ONLY_ADMIN` privileges across all API routes. `READ_ONLY_ADMIN` accounts are blocked from mutating state or revealing unmasked synthetic identifiers.
- **Password Hashing**: Salted **PBKDF2-HMAC-SHA256** hashing via `spring-security-crypto` for both voter and administrator credentials.
- **Two-Factor Authentication (TOTP)**: Supports TOTP enrollment with locally generated QR codes (ZXing), 6-digit verification, recovery codes, and key regeneration.
- **Re-Authentication & Rate Limiting**: Sensitive operations (polling extension, election cancellation, draft deletion, result publication, full synthetic profile reveal) require recent password re-authentication. Failed admin logins trigger rate limiting and temporary account lockout.
- **CSRF & Session Hardening**: Enforces `VOTEPRO_SESSION` cookies with `HttpOnly=true`, `SameSite=Strict`, a 15-minute idle timeout, and session-bound CSRF token validation on state-changing requests.
- **Transactional Voting & Pessimistic Locking**: Vote submission executes inside a single transaction using `PESSIMISTIC_WRITE` locks and database unique constraints to prevent concurrent double-voting or race conditions with automatic election closure.
- **Election-Specific Constraints & Masked Identifiers**: Voter lists and participation reports mask Aadhaar (`**** **** 1234`) and phone numbers (`******3210`) by default; electoral rolls lock once polling opens.
- **Administrative Audit Logs**: Records authentication events, lifecycle transitions, polling extensions, cancellations, roll approvals, and report exports in `audit_logs`.

### Secret Ballot vs. Open Ballot Demo
- **Secret Ballot (`SECRET_BALLOT`, Default)**: Individual candidate choices are stored in `ballots` without any foreign key or reference to `user_id`. The `voter_participations` table records only that a voter participated in an election—never which candidate they selected. Identifiable candidate-selection reports are disabled at the API layer.
- **Open Ballot Demo (`OPEN_BALLOT_DEMO`)**: Explicitly labeled synthetic demonstration mode for classroom or institutional walkthroughs. Voters see an explicit disclosure before casting their vote, and authorized administrators can export identifiable demo selection reports and receipts.

---

## 7. Database Design

VotePro uses MySQL 8.0 (`InnoDB`, `hibernate.ddl-auto=validate`) with versioned, idempotent SQL migrations in `src/main/resources/db/migration/`:

| Migration | Tables / Changes | Purpose |
| :--- | :--- | :--- |
| `V1__baseline_schema.sql` | `users`, `ballots` | Core voter accounts and anonymous ballot records |
| `V2__admin_and_election_management.sql` | `admins`, `elections`, `symbols`, `candidates`, `symbol_allocations`, `voter_participations`, `published_results`, `audit_logs`, `system_settings` | Admin RBAC/2FA, multi-election schema, symbols, participation tracking, immutable results, audit trail |
| `V3__seed_symbols_and_default_election.sql` | Seed data in `symbols`, `elections`, `candidates`, `symbol_allocations` | 25 default SVG election symbols and baseline Election `#1` compatibility |
| `V4__open_ballot_demo_mode.sql` | `elections.voting_mode`, `voter_participations.candidate_id`, `selected_candidate_name` | Explicit opt-in synthetic Open Ballot Demo mode |
| `V5__electoral_roll_and_election_isolation.sql` | `election_electors`, `elections` isolation flags | Per-election electoral roll with approval status, authorizing admin, and isolation |
| `V6__election_cancellation_and_draft_delete.sql` | `elections.cancelled_at`, `cancelled_by_admin_id`, `cancelled_by_username`, `cancellation_reason`, `previous_status` | Terminal cancellation metadata and audit preservation |

### Key Entity Relationships
- `elections` 1 → N `candidates` and `symbol_allocations` (ensures a symbol is allocated to at most one candidate per election).
- `elections` 1 → N `election_electors` N ← 1 `users` (unique `(election_id, user_id)` electoral roll membership).
- `elections` 1 → N `voter_participations` N ← 1 `users` (unique `(election_id, user_id)` participation record).
- `elections` 1 → N `ballots` (anonymous candidate tally records; decoupled from `users` in `SECRET_BALLOT` mode).
- `elections` 1 → 1 `published_results` (immutable post-closure declaration snapshot).

---

## 8. Installation and Local Execution

### Prerequisites
- **Java Development Kit (JDK) 17**
- **MySQL 8.0.16+** running on `localhost:3306` with the `mysql` CLI available
- **PowerShell 5.1+ / 7+** (for the provided Windows provisioning/migration scripts)

### 1. Clone the Repository
```bash
git clone https://github.com/Varshini1106-s/VotePro.git
cd VotePro
```

### 2. Provision Isolated Demo & Test Databases
Run `setup-demo.ps1` from the repository root. It creates `votepro_demo` and `votepro_test` with least-privilege database users and generates a git-ignored `.env.local.ps1` file:

```powershell
.\setup-demo.ps1 -Mysql 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
```

### 3. Apply Migrations (V2–V6) & Table Grants
```powershell
.\migrate-demo.ps1 -Mysql 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe' -Admin root
```

### 4. Configure Environment Variables
Reference `.env.example` for required environment variables (never commit `.env.local.ps1` or real credentials):

```powershell
$env:VOTEPRO_DB_PASSWORD = "<local-demo-db-password>"
$env:VOTEPRO_TEST_PASSWORD = "<local-test-db-password>"
$env:VOTEPRO_ADMIN_USERNAME = "<initial-admin-username>"
$env:VOTEPRO_ADMIN_PASSWORD = "<initial-admin-password>"
```

### 5. Build and Run
```powershell
. .\.env.local.ps1
.\mvnw.cmd clean package
java -jar target/voting-portal-0.0.1-SNAPSHOT.jar
```

### 6. Default Application Links (`127.0.0.1:8081`)
- **Voter Homepage**: `http://127.0.0.1:8081/home.html`
- **Voter Login**: `http://127.0.0.1:8081/index.html`
- **Voter Registration**: `http://127.0.0.1:8081/register.html`
- **Public Results**: `http://127.0.0.1:8081/results.html`
- **Administrator Login**: `http://127.0.0.1:8081/admin-login.html`
- **Administrator Console**: `http://127.0.0.1:8081/admin.html`

---

## 9. Testing

Automated tests run against the isolated `votepro_test` schema without modifying `votepro_demo` or any historical records:

```powershell
. .\.env.local.ps1
.\mvnw.cmd test
```

- **Latest Verified Result**: **28/28 tests passed** (`Failures: 0`, `Errors: 0`, `Skipped: 0`).
- **Coverage Overview**:
  - `AdminPortalIntegrationTests`: End-to-end API, RBAC, lockout, TOTP 2FA, electoral roll isolation, scheduling/timezone transitions, polling extension concurrency, draft deletion, cancellation, result declaration, and CSV/Excel/PDF report verification.
  - `AdminUnitTests`: Unit tests for TOTP generation/verification, masking, and election lifecycle helpers.
  - `FieldValidationTests`: Input validation rules for registration, Voter ID, Aadhaar, phone, and age constraints.
  - `VotingPortalApplicationTests`: Spring application context and JPA schema validation.

---

## 10. Project Structure

```text
voting-portal/
├── src/
│   ├── main/
│   │   ├── java/com/voting/votingportal/
│   │   │   ├── admin/                # Admin auth, 2FA, elections, electoral roll, results, reports
│   │   │   └── ...                   # Voter entities, UserController, UserService, VotingPortalApplication
│   │   └── resources/
│   │       ├── db/migration/         # Versioned MySQL migrations (V1–V6)
│   │       ├── static/               # Voter & admin HTML/CSS/JS pages and static assets
│   │       └── application.properties
│   └── test/java/com/voting/votingportal/
│       ├── AdminPortalIntegrationTests.java
│       ├── AdminUnitTests.java
│       ├── FieldValidationTests.java
│       └── VotingPortalApplicationTests.java
├── .env.example                      # Environment variable template
├── migrate-demo.ps1                  # Idempotent V2–V6 migration runner for demo/test DBs
├── setup-demo.ps1                    # Isolated local DB & least-privilege user setup
├── mvnw / mvnw.cmd                   # Maven Wrapper
├── pom.xml                           # Maven configuration & dependencies
└── README.md
```

---

## 11. Limitations and Future Scope

- **Current Scope**: VotePro is an educational and institutional demonstration platform. It uses local MySQL persistence, synthetic voter identifiers, and single-node Spring `@Scheduled` lifecycle synchronization on loopback (`127.0.0.1:8081`).
- **Potential Future Enhancements**:
  - Distributed scheduler locking (e.g., ShedLock) for multi-instance deployments.
  - External SMTP/SMS notification delivery for voter activation links and election reminders.
  - Multi-constituency or ranked-choice ballot rule engines.
  - Automated CI pipeline integration for regression testing and dependency scanning.

---

## 12. Author

Developed by **[Varshini1106-s](https://github.com/Varshini1106-s)**.
