package org.edu_sharing.spring.security.server.oauth2.delegated;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class RequestLocalSessionRequestTest {

    @Test
    @DisplayName("F-004 AC-22 concurrent first calls create one session")
    void concurrentFirstCallsCreateOneSession() throws Exception {
        // Arrange
        int threads = 16;
        RequestLocalSessionRequest request = new RequestLocalSessionRequest(mock(HttpServletRequest.class));
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Future<HttpSession>> results = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                boolean useNoArg = i % 2 == 0;
                Callable<HttpSession> task = () -> {
                    ready.countDown();
                    start.await();
                    return useNoArg ? request.getSession() : request.getSession(true);
                };
                results.add(executor.submit(task));
            }

            // Act
            ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            Set<HttpSession> distinct = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            for (Future<HttpSession> result : results) {
                distinct.add(result.get(10, TimeUnit.SECONDS));
            }

            // Assert
            assertEquals(1, distinct.size());
        } finally {
            executor.shutdownNow();
        }
    }
}
