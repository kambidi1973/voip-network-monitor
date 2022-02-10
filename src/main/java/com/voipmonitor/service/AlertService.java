package com.voipmonitor.service;

import com.voipmonitor.model.Alert;
import com.voipmonitor.model.QosMetrics;
import com.voipmonitor.model.enums.AlertSeverity;
import com.voipmonitor.repository.AlertRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Alert management service with configurable thresholds for VoIP quality
 * degradation, packet loss, jitter, and device health.
 *
 * <p>Implements alert deduplication to prevent notification flooding.
 * When a matching alert already exists within the suppression window,
 * the existing alert's repeat count is incremented instead of creating
 * a duplicate.</p>
 *
 * @author Gopala Rao Kambidi
 * @since 1.0.0
 */
@Service
@RequiredArgsConstructor
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    private final AlertRepository alertRepository;

    @Value("${voip.alert.mos-warning-threshold:3.5}")
    private double mosWarningThreshold;

    @Value("${voip.alert.mos-critical-threshold:2.5}")
    private double mosCriticalThreshold;

    @Value("${voip.alert.packet-loss-warning:1.0}")
    private double packetLossWarningThreshold;

    @Value("${voip.alert.packet-loss-critical:5.0}")
    private double packetLossCriticalThreshold;

    @Value("${voip.alert.jitter-warning:30.0}")
    private double jitterWarningThreshold;

    @Value("${voip.alert.jitter-critical:50.0}")
    private double jitterCriticalThreshold;

    @Value("${voip.alert.dedup-window-minutes:15}")
    private int dedupWindowMinutes;

    /**
     * Evaluates QoS metrics against configured thresholds and generates
     * alerts for any violations detected.
     *
     * @param metrics the QoS sample to evaluate
     * @return list of alerts generated (may be empty if within thresholds)
     */
    @Transactional
    public List<Alert> evaluateThresholds(QosMetrics metrics) {
        List<Alert> alerts = new ArrayList<>();

        // MOS degradation check
        if (metrics.getMosScore() != null) {
            if (metrics.getMosScore() < mosCriticalThreshold) {
                alerts.add(createOrDeduplicate("MOS_CRITICAL", AlertSeverity.CRITICAL,
                        "Critical MOS degradation detected",
                        String.format("MOS score %.2f below critical threshold %.1f for call %s",
                                metrics.getMosScore(), mosCriticalThreshold, metrics.getCallId()),
                        metrics.getDeviceIp(), metrics.getCallId(),
                        "mos_score", metrics.getMosScore(), mosCriticalThreshold));
            } else if (metrics.getMosScore() < mosWarningThreshold) {
                alerts.add(createOrDeduplicate("MOS_WARNING", AlertSeverity.WARNING,
                        "MOS score below warning threshold",
                        String.format("MOS score %.2f below threshold %.1f for call %s",
                                metrics.getMosScore(), mosWarningThreshold, metrics.getCallId()),
                        metrics.getDeviceIp(), metrics.getCallId(),
                        "mos_score", metrics.getMosScore(), mosWarningThreshold));
            }
        }

        // Packet loss check
        if (metrics.getPacketLossPercent() != null) {
            if (metrics.getPacketLossPercent() > packetLossCriticalThreshold) {
                alerts.add(createOrDeduplicate("PACKET_LOSS_CRITICAL", AlertSeverity.CRITICAL,
                        "Critical packet loss detected",
                        String.format("Packet loss %.2f%% exceeds critical threshold %.1f%% for call %s",
                                metrics.getPacketLossPercent(), packetLossCriticalThreshold, metrics.getCallId()),
                        metrics.getDeviceIp(), metrics.getCallId(),
                        "packet_loss_percent", metrics.getPacketLossPercent(), packetLossCriticalThreshold));
            } else if (metrics.getPacketLossPercent() > packetLossWarningThreshold) {
                alerts.add(createOrDeduplicate("PACKET_LOSS_WARNING", AlertSeverity.WARNING,
                        "Packet loss above warning threshold",
                        String.format("Packet loss %.2f%% exceeds threshold %.1f%% for call %s",
                                metrics.getPacketLossPercent(), packetLossWarningThreshold, metrics.getCallId()),
                        metrics.getDeviceIp(), metrics.getCallId(),
                        "packet_loss_percent", metrics.getPacketLossPercent(), packetLossWarningThreshold));
            }
        }

        // Jitter check
        if (metrics.getJitterMs() != null) {
            if (metrics.getJitterMs() > jitterCriticalThreshold) {
                alerts.add(createOrDeduplicate("JITTER_CRITICAL", AlertSeverity.CRITICAL,
                        "Critical jitter level detected",
                        String.format("Jitter %.1fms exceeds critical threshold %.1fms for call %s",
                                metrics.getJitterMs(), jitterCriticalThreshold, metrics.getCallId()),
                        metrics.getDeviceIp(), metrics.getCallId(),
                        "jitter_ms", metrics.getJitterMs(), jitterCriticalThreshold));
            } else if (metrics.getJitterMs() > jitterWarningThreshold) {
                alerts.add(createOrDeduplicate("JITTER_WARNING", AlertSeverity.WARNING,
                        "Jitter above warning threshold",
                        String.format("Jitter %.1fms exceeds threshold %.1fms for call %s",
                                metrics.getJitterMs(), jitterWarningThreshold, metrics.getCallId()),
                        metrics.getDeviceIp(), metrics.getCallId(),
                        "jitter_ms", metrics.getJitterMs(), jitterWarningThreshold));
            }
        }

        return alerts;
    }

    /**
     * Creates a new alert or deduplicates against an existing one.
     */
    private Alert createOrDeduplicate(String alertType, AlertSeverity severity,
                                       String title, String description,
                                       String sourceDevice, String callId,
                                       String metricName, double metricValue,
                                       double thresholdValue) {
        Instant dedupWindow = Instant.now().minus(dedupWindowMinutes, ChronoUnit.MINUTES);
        Optional<Alert> existing = alertRepository.findDuplicateAlert(
                sourceDevice, alertType, dedupWindow);

        if (existing.isPresent()) {
            Alert alert = existing.get();
            alert.incrementRepeat();
            alert.setMetricValue(metricValue);
            log.debug("Deduplicated alert {} — repeat count: {}", alertType, alert.getRepeatCount());
            return alertRepository.save(alert);
        }

        return createAlert(alertType, severity, title, description,
                sourceDevice, callId, metricName, metricValue, thresholdValue);
    }

    /**
     * Creates and persists a new alert.
     */
    @Transactional
    public Alert createAlert(String alertType, AlertSeverity severity,
                             String title, String description,
                             String sourceDevice, String callId,
                             String metricName, double metricValue,
                             double thresholdValue) {
        Alert alert = Alert.builder()
                .alertType(alertType)
                .severity(severity)
                .title(title)
                .description(description)
                .sourceDevice(sourceDevice)
                .callId(callId)
                .metricName(metricName)
                .metricValue(metricValue)
                .thresholdValue(thresholdValue)
                .triggeredAt(Instant.now())
                .build();

        Alert saved = alertRepository.save(alert);
        log.info("Alert created: [{}] {} — {} (value={}, threshold={})",
                severity, alertType, title, metricValue, thresholdValue);
        return saved;
    }

    /**
     * Returns all currently active (OPEN or ACKNOWLEDGED) alerts.
     *
     * @return list of active alerts ordered by severity and time
     */
    @Transactional(readOnly = true)
    public List<Alert> getActiveAlerts() {
        return alertRepository.findActiveAlerts();
    }

    /**
     * Acknowledges an alert by an operator.
     *
     * @param alertId  the alert UUID
     * @param operator the operator username
     * @return the updated alert
     */
    @Transactional
    public Alert acknowledgeAlert(UUID alertId, String operator) {
        Alert alert = alertRepository.findById(alertId)
                .orElseThrow(() -> new NoSuchElementException("Alert not found: " + alertId));
        alert.acknowledge(operator);
        log.info("Alert {} acknowledged by {}", alertId, operator);
        return alertRepository.save(alert);
    }

    /**
     * Resolves an alert, marking it as no longer active.
     *
     * @param alertId the alert UUID
     * @return the resolved alert
     */
    @Transactional
    public Alert resolveAlert(UUID alertId) {
        Alert alert = alertRepository.findById(alertId)
                .orElseThrow(() -> new NoSuchElementException("Alert not found: " + alertId));
        alert.resolve();
        log.info("Alert {} resolved — duration: {}s", alertId, alert.getDurationSeconds());
        return alertRepository.save(alert);
    }
}
