# VotePro

A local, single-election voting simulation built with Java 17, Spring Boot 4.0.5 and MySQL 8. Register a fictional voter, sign in, choose one of three candidates or NOTA, and print a confirmation after the transaction commits.

**Educational project only.** Use synthetic information throughout. The application does not verify real identities, guarantee ballot anonymity or implement the safeguards required for public elections.

## How it works

The Spring Boot application serves HTML, CSS and vanilla JavaScript alongside a same-origin JSON API. Spring MVC handles requests, a service enforces voting rules, and Spring Data JPA writes to MySQL InnoDB.

- Registration uses a temporary server-side draft. The server checks age (18+), identifier formats, required fields and password length. MySQL enforces unique identifiers.
- Spring Security Crypto hashes passwords with salted PBKDF2-HMAC-SHA256. Login creates a fresh servlet session. Its HttpOnly, SameSite=Strict cookie expires with the session, which times out after 15 minutes of inactivity.
- A conditional update marks an eligible account as having voted. A second statement inserts the validated choice into `ballots`. Both operations commit or roll back together. Concurrent requests compete for the same user row.
- The `users` table holds participation. The `ballots` table contains only an independent row ID and choice. The printable confirmation omits the voter and selection.

## Run locally

Requires JDK 17, MySQL 8.0.16+ running on localhost port 3306, the MySQL command-line client, and PowerShell 7. The Maven wrapper is included. Run from the repository root.

### 1. Provision once

```powershell
.\setup-demo.ps1 -Mysql 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
```

If `mysql` is on PATH, omit `-Mysql`. Enter the local administrator password at the prompt. Use `-Admin` to specify a different administrator. The script creates **new** databases and restricted localhost accounts named `votepro_demo` and `votepro_test`. It stops on existing names. It never drops tables or imports historical records.

Generated credentials go into ignored `.env.local.ps1`. Keep it private. See `.env.example` for variable names. The application does not load dotenv files automatically. Hibernate validates the schema at startup and never creates or upgrades it.

### 2. Build, test and start

```powershell
. .\.env.local.ps1
.\mvnw.cmd clean package
java -jar target/voting-portal-0.0.1-SNAPSHOT.jar
```

Open [VotePro](http://127.0.0.1:8081/home.html). On subsequent starts, load the local variables in the current shell and run the JAR. Use Ctrl+C to stop.

### 3. Try a synthetic ballot

Register **Demo Voter** with voter ID `DEM0000001`, dummy identifier `000000000001`, date of birth `2000-01-01`, phone `9000000000`, any listed gender and a unique demo password of 8–128 characters. Log in, select a candidate, and submit. Return home to log out. Sign in again to verify a second submission is declined. Change both identifiers for another account.

To inspect aggregate counts in the demo database:

```sql
SELECT COUNT(*) AS participants FROM votepro_demo.users WHERE has_voted = 1;
SELECT candidate, COUNT(*) AS votes FROM votepro_demo.ballots GROUP BY candidate;
```

## Tests

Run `.\mvnw.cmd test` after loading the local environment. Integration tests use a random HTTP port and pin a separate MySQL URL, username and password. They check the database and account before each test. Runs append synthetic fixtures to `votepro_test`. No test needs administrator access.

Coverage includes registration, password handling, login, invalid input, unauthenticated voting, concurrent submissions, rollback, logout and duplicate rejection after signing in again.

## Scope and privacy

One fixed candidate list and one election per database. No official identity checks, public results, administrator console or cryptographic receipt. Local HTTP is intended for loopback only. Profile fields are stored in the demo schema, so never enter real personal data. Keep environment files, logs, exports and backups out of version control.
