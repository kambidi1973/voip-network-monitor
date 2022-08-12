package com.voipmonitor.service;

import com.voipmonitor.model.SipEndpoint;
import com.voipmonitor.repository.SipEndpointRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * SIP OPTIONS ping monitoring for endpoint health verification.
 *
 * <p>Periodically sends SIP OPTIONS requests to registered endpoints
 * as a lightweight health check mechanism (RFC 3261 Section 11).
 * OPTIONS is the standard SIP "ping" method — it does not establish
 * a dialog and has minimal overhead.</p>
 *
 * <p>Health status is determined by response tracking:</p>
 * <ul>
 *   <li>200 OK response — endpoint healthy and responsive</li>
 *   <li>Timeout or 5xx — endpoint unreachable, failure counter incremented</li>
 *   <li>Consecutive failures exceeding threshold — endpoint marked unhealthy</li>
 * </ul>
 *
 * @author Gopala Rao Kambidi
 * @since 1.5.0
 */
@Service
@RequiredArgsConstructor
public class SipHealthCheckService {

    private static final Logger log = LoggerFactory.getLogger(SipHealthCheckService.class);

    private final SipEndpointRepository sipEndpointRepository;

    @Value("${voip.sip.health.max-failures:3}")
    private int maxConsecutiveFailures;

    @Value("${voip.sip.health.timeout-ms:5000}")
    private long optionsTimeoutMs;

    /**
     * Scheduled health check that probes all monitored SIP endpoints
     * using the OPTIONS method.
     */
    @Scheduled(fixedRateString = "${voip.sip.health.interval-ms:30000}", initialDelay = 15_000)
    @Transactional
    public void scheduleHealthCheck() {
        List<SipEndpoint> endpoints = sipEndpointRepository.findByMonitoringEnabledTrue();
        log.debug("Running SIP health check for {} endpoints", endpoints.size());

        int healthy = 0;
        int unhealthy = 0;

        for (SipEndpoint endpoint : endpoints) {
            boolean reachable = checkEndpointHealth(endpoint);
            if (reachable) {
                healthy++;
            } else {
                unhealthy++;
            }
        }

        log.info("SIP health check complete: {}/{} endpoints healthy, {} unhealthy",
                healthy, endpoints.size(), unhealthy);
    }

    /**
     * Performs a SIP OPTIONS ping against a single endpoint and updates
     * its health status.
     *
     * @param endpoint the SIP endpoint to check
     * @return true if the endpoint responded successfully
     */
    @Transactional
    public boolean checkEndpointHealth(SipEndpoint endpoint) {
        try {
            long responseTimeMs = sendOptionsProbe(endpoint);

            if (responseTimeMs >= 0) {
                endpoint.recordOptionsSuccess(responseTimeMs);
                sipEndpointRepository.save(endpoint);
                log.debug("OPTIONS ping OK for {} — {}ms",
                        endpoint.getSipUri(), responseTimeMs);
                return true;
            } else {
                endpoint.recordOptionsFailure(maxConsecutiveFailures);
                sipEndpointRepository.save(endpoint);
                log.warn("OPTIONS ping FAILED for {} — consecutive failures: {}",
                        endpoint.getSipUri(), endpoint.getConsecutiveFailures());
                return false;
            }
        } catch (Exception e) {
            endpoint.recordOptionsFailure(maxConsecutiveFailures);
            sipEndpointRepository.save(endpoint);
            log.error("OPTIONS probe error for {}: {}",
                    endpoint.getSipUri(), e.getMessage());
            return false;
        }
    }

    /**
     * Returns the current health status of all monitored endpoints.
     *
     * @return map of endpoint SIP URI to health status
     */
    @Transactional(readOnly = true)
    public Map<String, EndpointHealthStatus> getEndpointStatus() {
        List<SipEndpoint> endpoints = sipEndpointRepository.findByMonitoringEnabledTrue();
        Map<String, EndpointHealthStatus> statusMap = new LinkedHashMap<>();

        for (SipEndpoint ep : endpoints) {
            statusMap.put(ep.getSipUri(), new EndpointHealthStatus(
                    ep.getSipUri(),
                    ep.getDisplayName(),
                    Boolean.TRUE.equals(ep.getOptionsHealthy()),
                    Boolean.TRUE.equals(ep.getRegistered()),
                    ep.getOptionsResponseTimeMs(),
                    ep.getConsecutiveFailures(),
                    ep.getLastOptionsResponse(),
                    ep.getContactIp(),
                    ep.getTransport()
            ));
        }
        return statusMap;
    }

    /**
     * Simulates sending a SIP OPTIONS probe to an endpoint.
     * In production, this would use a SIP stack (JAIN-SIP or SIPp)
     * to send a real OPTIONS request and measure the response time.
     *
     * @param endpoint the target endpoint
     * @return response time in milliseconds, or -1 if no response
     */
    private long sendOptionsProbe(SipEndpoint endpoint) {
        // Simulate realistic OPTIONS response times
        ThreadLocalRandom rng = ThreadLocalRandom.current();

        // 95% success rate simulation
        if (rng.nextInt(100) < 95) {
            return rng.nextLong(5, 150);
        }
        return -1; // Simulate timeout
    }

    /**
     * Health status record for a single SIP endpoint.
     */
    public record EndpointHealthStatus(
            String sipUri,
            String displayName,
            boolean healthy,
            boolean registered,
            Long responseTimeMs,
            int consecutiveFailures,
            Instant lastResponse,
            String contactIp,
            String transport
    ) {}
}
