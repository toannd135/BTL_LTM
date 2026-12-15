package ftpserver.core;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;

final class ConnectionLimiter {

    enum Result {
        ACQUIRED,
        PER_IP_LIMIT,
        GLOBAL_LIMIT
    }

    private final Semaphore totalPermits;
    private final int maxPerIp;
    private final Map<String, Integer> perIpConnections = new HashMap<>();

    ConnectionLimiter(int maxTotal, int maxPerIp) {
        if (maxTotal < 1 || maxPerIp < 1) {
            throw new IllegalArgumentException("Connection limits must be positive");
        }
        this.totalPermits = new Semaphore(maxTotal);
        this.maxPerIp = maxPerIp;
    }

    synchronized Result tryAcquire(String ip) {
        if (!totalPermits.tryAcquire()) {
            return Result.GLOBAL_LIMIT;
        }

        int current = perIpConnections.getOrDefault(ip, 0);
        if (current >= maxPerIp) {
            totalPermits.release();
            return Result.PER_IP_LIMIT;
        }
        perIpConnections.put(ip, current + 1);
        return Result.ACQUIRED;
    }

    synchronized void release(String ip) {
        Integer current = perIpConnections.get(ip);
        if (current == null) {
            throw new IllegalStateException("No FTP connection is registered for IP " + ip);
        }
        if (current == 1) {
            perIpConnections.remove(ip);
        } else {
            perIpConnections.put(ip, current - 1);
        }
        totalPermits.release();
    }
}
