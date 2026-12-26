# One-time provisioning. Requires PowerShell 7 and a local MySQL administrator.
param([string]$Mysql = 'mysql', [string]$Admin = 'root')
$ErrorActionPreference = 'Stop'
$local = Join-Path $PSScriptRoot '.env.local.ps1'
if (Test-Path $local) { throw 'Local credentials already exist. Refusing to overwrite.' }
function New-DemoPassword {
    [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)) + 'xZ9!'
}
$demo = New-DemoPassword
$test = New-DemoPassword
$sql = foreach ($mode in 'demo','test') {
    $db = "votepro_$mode"
    $secret = if ($mode -eq 'demo') { $demo } else { $test }
    # Fail on existing schemas or accounts. Never grant global permissions.
    @"
CREATE DATABASE $db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs;
USE $db;
CREATE TABLE users (
 user_id BIGINT AUTO_INCREMENT PRIMARY KEY,
 voter_id VARCHAR(255) NOT NULL UNIQUE,
 aadhar_id VARCHAR(255) NOT NULL UNIQUE,
 name VARCHAR(255) NOT NULL, dob VARCHAR(255) NOT NULL,
 gender VARCHAR(255) NOT NULL, phone VARCHAR(255) NOT NULL,
 password VARCHAR(255) NOT NULL, has_voted BIT(1) NOT NULL DEFAULT 0
) ENGINE=InnoDB;
CREATE TABLE ballots (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 candidate VARCHAR(32) NOT NULL,
 CONSTRAINT valid_choice CHECK (candidate IN ('Candidate A','Candidate B','Candidate C','NOTA'))
) ENGINE=InnoDB;
CREATE USER '$db'@'localhost' IDENTIFIED BY '$secret';
GRANT SELECT, INSERT, UPDATE ON $db.users TO '$db'@'localhost';
GRANT SELECT, INSERT ON $db.ballots TO '$db'@'localhost';
"@
}
# Use stdin for SQL and an interactive prompt for the administrator password.
$auth = if ($env:MYSQL_PWD) { '--skip-reconnect' } else { '--password' }
$sql | & $Mysql --no-defaults --host=localhost --port=3306 "--user=$Admin" $auth --batch
if ($LASTEXITCODE) { throw 'Provisioning stopped. Check existing schemas and accounts before retrying.' }
@"
`$env:VOTEPRO_DB_PASSWORD='$demo'
`$env:VOTEPRO_TEST_PASSWORD='$test'
"@ | Set-Content -LiteralPath $local -Encoding utf8
Write-Host 'Demo and test schemas created. Load .env.local.ps1 in your shell.'
