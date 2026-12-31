package com.voting.votingportal;

import com.voting.votingportal.admin.ResultsAndReportsService;
import com.voting.votingportal.admin.TotpService;
import com.voting.votingportal.admin.VoterManagementService;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdminUnitTests {
    @Test
    void totpGenerationVerificationAndRecoveryCodes() {
        TotpService totp = new TotpService();
        String secret = totp.generateSecret();
        assertNotNull(secret);
        assertTrue(secret.length() >= 16);

        long step = Instant.now().getEpochSecond() / 30L;
        String code = totp.generateCodeForStep(secret, step);
        assertTrue(code.matches("\\d{6}"));
        assertTrue(totp.verifyCode(secret, code));
        assertFalse(totp.verifyCode(secret, "000000") && !"000000".equals(code));

        String uri = totp.buildOtpAuthUri("VotePro", "admin1", secret);
        assertTrue(uri.startsWith("otpauth://totp/VotePro:admin1?secret=" + secret));

        var codes = totp.generateRecoveryCodes(8);
        assertEquals(8, codes.size());
        assertEquals(totp.hashRecoveryCode(codes.get(0)),
                totp.hashRecoveryCode(codes.get(0).replace("-", "").toLowerCase()));
    }

    @Test
    void csvFormulaInjectionProtection() {
        assertEquals("\"'=SUM(A1:A2)\"", ResultsAndReportsService.csvCell("=SUM(A1:A2)"));
        assertEquals("\"'+1+1\"", ResultsAndReportsService.csvCell("+1+1"));
        assertEquals("\"'-cmd\"", ResultsAndReportsService.csvCell("-cmd"));
        assertEquals("\"'@IMPORT\"", ResultsAndReportsService.csvCell("@IMPORT"));
        assertEquals("\"Normal \"\"Text\"\"\"", ResultsAndReportsService.csvCell("Normal \"Text\""));
    }

    @Test
    void voterIdentifierMasking() {
        assertEquals("•••• •••• 0001", VoterManagementService.maskAadhar("000000000001"));
        assertEquals("DEM••••001", VoterManagementService.maskVoterId("DEM0000001"));
        assertEquals("••••••0000", VoterManagementService.maskPhone("9000000000"));
    }
}
