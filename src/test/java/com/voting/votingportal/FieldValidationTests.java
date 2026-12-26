package com.voting.votingportal;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.voting.votingportal.UserService.Details;

class FieldValidationTests {
    private final String cutoff = LocalDate.now().minusYears(18).toString();

    private Details details(String name, String aadhaar, String phone, String date) {
        return new Details(name, "abc1234567", aadhaar, date, "Other", phone);
    }

    @Test void voterIds() {
        assertEquals("ABC1234567", details("Jo", "000000000001", "9000000000", cutoff).voterId());
        for (String id : new String[]{"AB12345678","ABCD123456","ABC123456","ABC12345678","AB!1234567"})
            assertNull(UserService.normalizeVoterId(id));
    }

    @Test void names() {
        for (String value : new String[]{"Jo", "J. O’Neil-Smith", "María", "दीपक", "A".repeat(100)})
            assertTrue(details(value, "000000000001", "9000000000", cutoff).valid());
        for (String value : new String[]{"A", "A".repeat(101), "   ", "A9", "--", "A@B", "A\tB"})
            assertFalse(details(value, "000000000001", "9000000000", cutoff).valid());
    }

    @Test void numbers() {
        for (String phone : new String[]{"6000000000","7000000000","8000000000","9000000000"})
            assertTrue(details("Jo","000000000001",phone,cutoff).valid());
        for (String phone : new String[]{"5000000000","900000000","90000000000","9+00000000","90a0000000"})
            assertFalse(details("Jo","000000000001",phone,cutoff).valid());
        for (String id : new String[]{"12345678901","1234567890123","12345678901a","12345678901!"})
            assertFalse(details("Jo",id,"9000000000",cutoff).valid());
    }

    @Test void birthDates() {
        assertTrue(details("Jo","000000000001","9000000000",cutoff).valid());
        for (String date : new String[]{"2001-02-29","2000-04-31",LocalDate.now().plusDays(1).toString(),
                LocalDate.parse(cutoff).plusDays(1).toString()})
            assertFalse(details("Jo","000000000001","9000000000",date).valid());
    }

    @Test void passwords() {
        for (int size : new int[]{8,128}) assertTrue(UserService.validPassword("a".repeat(size)));
        for (String value : new String[]{"a".repeat(7),"a".repeat(129)," ".repeat(8)})
            assertFalse(UserService.validPassword(value));
        var controller = new UserController(null);
        for (String confirm : new String[]{null,"Abcdefgh","abcdefgh "})
            assertEquals(400, controller.register(new UserController.Registration("abcdefgh",confirm),null)
                    .getStatusCode().value());
    }
}
