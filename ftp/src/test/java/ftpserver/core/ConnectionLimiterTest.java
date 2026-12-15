package ftpserver.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ConnectionLimiterTest {

    @Test
    void enforcesPerIpAndGlobalLimitsAndReleasesCapacity() {
        ConnectionLimiter limiter = new ConnectionLimiter(2, 1);

        assertEquals(ConnectionLimiter.Result.ACQUIRED, limiter.tryAcquire("192.0.2.1"));
        assertEquals(ConnectionLimiter.Result.PER_IP_LIMIT, limiter.tryAcquire("192.0.2.1"));
        assertEquals(ConnectionLimiter.Result.ACQUIRED, limiter.tryAcquire("192.0.2.2"));
        assertEquals(ConnectionLimiter.Result.GLOBAL_LIMIT, limiter.tryAcquire("192.0.2.3"));

        limiter.release("192.0.2.1");

        assertEquals(ConnectionLimiter.Result.ACQUIRED, limiter.tryAcquire("192.0.2.1"));
    }

    @Test
    void rejectsReleaseForUnknownIp() {
        ConnectionLimiter limiter = new ConnectionLimiter(1, 1);

        assertThrows(IllegalStateException.class, () -> limiter.release("192.0.2.1"));
    }
}
