package org.edu_sharing.repository.server.tools.security;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * the X-Edu-User-Id of an app request may only be trusted if it is part of the signed data,
 * in the format {@code <signed data>;user=<userId>}
 */
class SignatureVerifierUserSignedTest {

    private static HttpServletRequest request(String signed, String userIdHeader) {
        HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
        when(request.getHeader("X-Edu-App-Signed")).thenReturn(signed);
        when(request.getHeader("X-Edu-User-Id")).thenReturn(userIdHeader);
        return request;
    }

    @Test
    void userSigned() {
        assertTrue(SignatureVerifier.isUserSigned("student", request("moodlenode11700000000000;user=student", "student")));
    }

    @Test
    void otherUserSigned() {
        assertFalse(SignatureVerifier.isUserSigned("teacher", request("moodlenode11700000000000;user=student", "teacher")));
    }

    @Test
    void userWithoutPrefixIsNotSigned() {
        // contained in the signed data, but not in the expected format
        assertFalse(SignatureVerifier.isUserSigned("student", request("moodlenode1student1700000000000", "student")));
    }

    @Test
    void partOfSignedDataIsNotAUser() {
        assertFalse(SignatureVerifier.isUserSigned("moodle", request("moodlenode11700000000000;user=student", "moodle")));
        assertFalse(SignatureVerifier.isUserSigned("stud", request("moodlenode11700000000000;user=student", "stud")));
        assertFalse(SignatureVerifier.isUserSigned("student", request("moodlenode11700000000000;user=student2", "student")));
    }

    @Test
    void userContainingPrefixMustMatchCompletely() {
        // the app signed the user "a;user=b", so "b" must not be accepted
        assertFalse(SignatureVerifier.isUserSigned("b", request("moodle1700000000000;user=a;user=b", "b")));
        assertTrue(SignatureVerifier.isUserSigned("a;user=b", request("moodle1700000000000;user=a;user=b", "a;user=b")));
    }

    @Test
    void urlEncodedUserSigned() {
        // header is url encoded, the app signed the encoded value
        assertTrue(SignatureVerifier.isUserSigned("max müller", request("moodle1700000000000;user=max%20m%C3%BCller", "max%20m%C3%BCller")));
    }

    @Test
    void decodedUserSigned() {
        assertTrue(SignatureVerifier.isUserSigned("max müller", request("moodle1700000000000;user=max müller", "max%20m%C3%BCller")));
    }

    @Test
    void missingUserOrSignedData() {
        assertFalse(SignatureVerifier.isUserSigned(null, request("moodle1700000000000;user=", null)));
        assertFalse(SignatureVerifier.isUserSigned("", request("moodle1700000000000;user=", "")));
        assertFalse(SignatureVerifier.isUserSigned("student", request(null, "student")));
    }
}
