# VotePro — Election Management Platform

VotePro is an educational and institutional election management platform built with **Java 17**, **Spring Boot 4.0.5**, and **MySQL 8.0+**. It provides a dark-and-gold voter portal with transactional ballot persistence alongside an ERP-style administrator console for managing multi-election lifecycles, candidates, election symbols, election-specific electoral rolls, result declarations, and downloadable audit reports.

> **Educational & Institutional Simulation Only:** Use synthetic demonstration data throughout. VotePro does not perform official government identity verification and is **not** certified or intended for public/governmental elections without independent security and legal assessment.

---

## Core Features

### Voter Portal
- **Dynamic Homepage & Ballot Preview**: Live read-only ballot preview synchronized with the current permitted election lifecycle (`SCHEDULED`, `OPEN`, `CLOSED`, `RESULTS_DECLARED`, `CANCELLED`, or `NO_ACTIVE_ELECTION`).
- **Registration, Activation & Authentication**: Server-side field validation (18+ age check, Voter ID `[A-Z]{3}[0-9]{7}`, 12-digit synthetic Aadhaar, 10-digit phone), salted **PBKDF2-HMAC-SHA256** password hashing, admin-issued one-time account activation links, and `HttpOnly` / `SameSite=Strict` servlet sessions (15-minute idle timeout).
- **Election-Specific Authorization & Transactional Voting**: Enforces election-specific approved electoral roll membership on the backend, InnoDB row-level duplicate-vote prevention, confirmation receipt, and a printable white-and-gold A4 **Voting Acknowledgement Slip**.
- **Public Results**: Displays official published results, winner/tie/NOTA declarations, and administrator remarks when enabled.

### Administrator Console
- **Authentication & Security**: Separate admin login (`/admin-login.html`), RBAC (`ADMIN` and `READ_ONLY_ADMIN`), rate limiting & temporary account lockout, TOTP Two-Factor Authentication with local QR code & recovery codes, CSRF protection, password change, and re-authentication for sensitive actions.
- **Election Lifecycle Management**: `DRAFT → SCHEDULED → OPEN → CLOSED → RESULTS_DECLARED → ARCHIVED` plus terminal `CANCELLED` state. Supports automatic IST (`Asia/Kolkata`) scheduled opening/closing, unused `DRAFT` deletion, and `SCHEDULED`/`OPEN` election cancellation with mandatory reason and vote preservation.
- **Candidate & Symbol Management**: 25 preloaded SVG election symbols, custom symbol uploads, election-scoped symbol allocation constraints, candidate photo uploads, CSV import with preview/validation, and ballot card previews.
- **Voter Management & Electoral Roll**: Admin voter registration, masked list views with re-auth-gated full synthetic profile reveal, individual and bulk assignment to unlocked elections, CSV elector import, and roll locking once polling starts.
- **Results, Reports & Historical Archives**:
  - Automated winner, tie, NOTA, and zero-vote detection with immutable `PublishedResult` snapshots.
  - **Voter Participation Report** (CSV, Excel `.xlsx`, landscape A4 PDF).
  - **Open Ballot Demo Individual Selection Report** (strictly restricted to synthetic `OPEN_BALLOT_DEMO` elections).
  - **Election Result Analysis Report** & **Consolidated Election Report** (5-sheet Excel, A4 PDF with embedded Java2D charts, CSV, JSON preview).
  - **Cancellation Summary Report** (Preview, CSV, 3-sheet Excel, A4 PDF labeled `CANCELLED ELECTION — NO OFFICIAL RESULT DECLARED`).
  - **Print Summary**: Dedicated printable analytical summary (`@media print`).
  - **Archived & Cancelled Elections**: Read-only historical inspection and report downloads.

---

## Technology Stack
- **Backend**: Java 17, Spring Boot 4.0.5 (Spring Web MVC, Spring Data JPA, Spring Security Crypto)
- **Database**: MySQL 8.0.16+ (InnoDB, `Asia/Kolkata` schedule handling, `hibernate.ddl-auto=validate`)
- **Reporting & 2FA**: OpenPDF `2.0.3`, Apache POI `5.4.0` (`poi-ooxml`), ZXing `3.5.3`
- **Frontend**: Vanilla HTML5, CSS3, ES6 JavaScript

---

## Database Design & Migrations

Versioned, idempotent MySQL 8.0 migrations live in `src/main/resources/db/migration/`:
- `V1__baseline_schema.sql`: Core `users` and `ballots` tables.
- `V2__admin_and_election_management.sql`: `admins`, `elections`, `symbols`, `candidates`, `symbol_allocations`, `voter_participations`, `published_results`, `audit_logs`, `system_settings`.
- `V3__seed_symbols_and_default_election.sql`: 25 default symbols and Election `#1` compatibility seed.
- `V4__open_ballot_demo_mode.sql`: `voting_mode` (`SECRET_BALLOT` / `OPEN_BALLOT_DEMO`) and demo participation metadata.
- `V5__electoral_roll_and_election_isolation.sql`: `election_electors` table and election isolation flags.
- `V6__election_cancellation_and_draft_delete.sql`: Cancellation metadata (`cancelled_at`, `cancelled_by_admin_id`, `cancelled_by_username`, `cancellation_reason`, `previous_status`).

---

## Prerequisites & Fresh Installation

- **JDK 17**
- **MySQL 8.0.16+** running on `localhost:3306` with `mysql` CLI
- **PowerShell 5.1+ / 7+** (Windows) or compatible shell

### 1. Provision Databases & Local Environment
Run from the repository root (`setup-demo.ps1` creates `votepro_demo` and `votepro_test` with least-privilege accounts and writes `.env.local.ps1`, which is git-ignored):

```powershell
.\setup-demo.ps1 -Mysql 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
```

### 2. Apply Migrations (V2–V6) & Grants
```powershell
.\migrate-demo.ps1 -Mysql 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe' -Admin root
```

### 3. Configure Environment Variables
See `.env.example` for required variables (never commit `.env.local.ps1` or real credentials):

```powershell
$env:VOTEPRO_DB_PASSWORD = "<local-demo-db-password>"
$env:VOTEPRO_TEST_PASSWORD = "<local-test-db-password>"
$env:VOTEPRO_ADMIN_USERNAME = "<initial-admin-username>"
$env:VOTEPRO_ADMIN_PASSWORD = "<initial-admin-password-12-to-128-chars>"
```

### 4. Build, Test & Start
```powershell
. .\.env.local.ps1
.\mvnw.cmd clean package
java -jar target/voting-portal-0.0.1-SNAPSHOT.jar
```

To run tests only (isolated against `votepro_test`):
```powershell
. .\.env.local.ps1
.\mvnw.cmd test
```

---

## Application Links (Default Loopback `127.0.0.1:8081`)
- **Voter Homepage**: `http://127.0.0.1:8081/home.html`
- **Voter Login / Registration**: `http://127.0.0.1:8081/index.html`
- **Public Results**: `http://127.0.0.1:8081/results.html`
- **Administrator Login**: `http://127.0.0.1:8081/admin-login.html`
- **Administrator Console**: `http://127.0.0.1:8081/admin.html`

---

## Secret Ballot vs. Open Ballot Demo
- **Secret Ballot (Default)**: Individual voter-to-candidate choices are never stored on `voter_participations` or exposed in UI, APIs, participation reports, or receipts.
- **Open Ballot Demo**: Intended strictly for synthetic classroom/institutional demonstrations; displays an explicit disclosure to voters before casting and enables identifiable demo selection reports for authorized administrators.
