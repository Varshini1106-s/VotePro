# Apply VotePro V2 & V3 migrations and least-privilege grants ONLY to votepro_demo and votepro_test.
param([string]$Mysql = 'mysql', [string]$Admin = 'root')
$ErrorActionPreference = 'Stop'

$v2 = Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'src\main\resources\db\migration\V2__admin_and_election_management.sql')
$v3 = Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'src\main\resources\db\migration\V3__seed_symbols_and_default_election.sql')
$v4 = Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'src\main\resources\db\migration\V4__open_ballot_demo_mode.sql')
$v5 = Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'src\main\resources\db\migration\V5__electoral_roll_and_election_isolation.sql')
$v6 = Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'src\main\resources\db\migration\V6__election_cancellation_and_draft_delete.sql')

# Strictly target only votepro_demo and votepro_test; never touch voting_db.
$targetDatabases = @('votepro_demo', 'votepro_test')
$sql = foreach ($db in $targetDatabases) {
    @"
USE $db;
$v2
$v3
$v4
$v5
$v6
GRANT SELECT, INSERT, UPDATE ON $db.admins TO '$db'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON $db.elections TO '$db'@'localhost';
GRANT SELECT, INSERT, UPDATE ON $db.symbols TO '$db'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON $db.candidates TO '$db'@'localhost';
GRANT SELECT, INSERT, DELETE ON $db.symbol_allocations TO '$db'@'localhost';
GRANT SELECT, INSERT ON $db.voter_participations TO '$db'@'localhost';
GRANT SELECT, INSERT, UPDATE ON $db.published_results TO '$db'@'localhost';
GRANT SELECT, INSERT ON $db.audit_logs TO '$db'@'localhost';
GRANT SELECT, INSERT, UPDATE ON $db.system_settings TO '$db'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE ON $db.election_electors TO '$db'@'localhost';
FLUSH PRIVILEGES;
"@
}

$auth = if ($env:MYSQL_PWD) { '--skip-reconnect' } else { '--password' }
$sql | & $Mysql --no-defaults --host=localhost --port=3306 "--user=$Admin" $auth --batch
if ($LASTEXITCODE) { throw 'Migration failed. Check MySQL administrator credentials and existing schema.' }
Write-Host 'VotePro V2 & V3 migrations applied safely to votepro_demo and votepro_test.'
