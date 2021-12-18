package com.voipmonitor.service;

import com.voipmonitor.analyzer.JitterAnalyzer;
import com.voipmonitor.analyzer.MosCalculator;
import com.voipmonitor.analyzer.PacketLossAnalyzer;
import com.voipmonitor.analyzer.TrendAnalyzer;
import com.voipmonitor.dto.QosReportDto;
import com.voipmonitor.model.QosMetrics;
import com.voipmonitor.repository.QosMetricsRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Service for QoS analysis including MOS score calculation using the
 * ITU-T G.107 E-model and R-factor computation.
 *
 * <p>Processes periodic QoS samples collected from RTP/RTCP streams and
 * computes real-time quality scores. Supports both per-call analysis
 * and aggregate reporting across the entire VoIP infrastructure.</p>
 *
 * <p>Quality thresholds per industry standards:</p>
 * <ul>
 *   <li>MOS &ge; 4.0 — Toll quality (target for enterprise voice)</li>
 *   <li>MOS 3.6-4.0 — Acceptable quality</li>
 *   <li>MOS &lt; 3.5 — Degraded, triggers alert</li>
 *   <li>R-factor &ge; 80 — Good quality</li>
 *   <li>R-factor 70-80 — Acceptable</li>
 *   <li>R-factor &lt; 70 — Poor quality, user complaints likely</li>
 * </ul>
 *
 * @author Gopala Rao Kambidi
 * @since 1.0.0
 */
@Service
@RequiredArgsConstructor
public class QosAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(QosAnalysisService.class);

    private final QosMetricsRepository qosMetricsRepository;
    private final MosCalculator mosCalculator;
    private final JitterAnalyzer jitterAnalyzer;
    private final PacketLossAnalyzer packetLossAnalyzer;
    private final TrendAnalyzer trendAnalyzer;

    /**
     * Calculates the MOS score for a QoS metrics sample and persists
     * the computed quality scores.
     *
     * @param metrics the QoS metrics sample
     * @return the updated metrics with computed MOS and R-factor
     */
    @Transactional
    public QosMetrics calculateMos(QosMetrics metrics) {
        double delay = metrics.getOneWayDelay() != null ? metrics.getOneWayDelay() : 0.0;
        double packetLoss = metrics.getPacketLossPercent() != null ? metrics.getPacketLossPercent() : 0.0;
        double jitter = metrics.getJitterMs() != null ? metrics.getJitterMs() : 0.0;

        MosCalculator.Codec codec = resolveCodec(metrics);
        double rFactor = mosCalculator.calculateRFactor(delay, packetLoss, jitter, codec);
        double mos = mosCalculator.rFactorToMos(rFactor);

        metrics.setRFactor(rFactor);
        metrics.setMosScore(mos);

        double ieEff = calculateEffectiveImpairment(codec, packetLoss);
        metrics.setEffectiveImpairmentFactor(ieEff);

        log.debug("Computed QoS for call {}: MOS={:.2f}, R={:.1f}, codec={}",
                metrics.getCallId(), mos, rFactor, codec.name());

        return qosMetricsRepository.save(metrics);
    }

    /**
     * Computes the R-factor for given network parameters without persisting.
     *
     * @param delayMs       one-way delay in milliseconds
     * @param packetLossPct packet loss percentage
     * @param jitterMs      inter-arrival jitter in milliseconds
     * @return R-factor (0-100)
     */
    public double calculateRFactor(double delayMs, double packetLossPct, double jitterMs) {
        return mosCalculator.calculateRFactor(delayMs, packetLossPct, jitterMs);
    }

    /**
     * Performs comprehensive QoS analysis for a specific call,
     * evaluating all collected samples.
     *
     * @param callId the SIP Call-ID to analyze
     * @return QoS report for the call
     */
    @Transactional(readOnly = true)
    public QosReportDto analyzeQos(String callId) {
        List<QosMetrics> samples = qosMetricsRepository.findByCallIdOrderBySampleTimestampAsc(callId);

        if (samples.isEmpty()) {
            log.warn("No QoS samples found for call {}", callId);
            return QosReportDto.builder()
                    .totalSamples(0)
                    .build();
        }

        DoubleSummaryStatistics mosStats = samples.stream()
                .filter(s -> s.getMosScore() != null)
                .mapToDouble(QosMetrics::getMosScore)
                .summaryStatistics();

        DoubleSummaryStatistics jitterStats = samples.stream()
                .filter(s -> s.getJitterMs() != null)
                .mapToDouble(QosMetrics::getJitterMs)
                .summaryStatistics();

        DoubleSummaryStatistics lossStats = samples.stream()
                .filter(s -> s.getPacketLossPercent() != null)
                .mapToDouble(QosMetrics::getPacketLossPercent)
                .summaryStatistics();

        DoubleSummaryStatistics latencyStats = samples.stream()
                .filter(s -> s.getOneWayDelay() != null)
                .mapToDouble(QosMetrics::getOneWayDelay)
                .summaryStatistics();

        long degradedCount = samples.stream()
                .filter(QosMetrics::isQualityDegraded)
                .count();

        // Trend analysis on MOS scores
        List<Double> mosValues = samples.stream()
                .filter(s -> s.getMosScore() != null)
                .map(QosMetrics::getMosScore)
                .toList();
        TrendAnalyzer.TrendResult mosTrend = trendAnalyzer.analyzeTrend(mosValues);

        // MOS time series for charting
        List<Double> mosTimeSeries = samples.stream()
                .map(s -> s.getMosScore() != null ? s.getMosScore() : 0.0)
                .toList();

        // DSCP compliance check
        long dscpBreaches = samples.stream()
                .filter(s -> !s.isDscpPolicyCompliant())
                .count();
        Map<String, Long> dscpMap = new LinkedHashMap<>();
        dscpMap.put("compliant", samples.size() - dscpBreaches);
        dscpMap.put("non_compliant", dscpBreaches);

        return QosReportDto.builder()
                .avgMos(mosStats.getCount() > 0 ? mosStats.getAverage() : 0.0)
                .minMos(mosStats.getCount() > 0 ? mosStats.getMin() : 0.0)
                .maxMos(mosStats.getCount() > 0 ? mosStats.getMax() : 0.0)
                .avgRFactor(samples.stream()
                        .filter(s -> s.getRFactor() != null)
                        .mapToDouble(QosMetrics::getRFactor)
                        .average().orElse(0.0))
                .avgJitterMs(jitterStats.getCount() > 0 ? jitterStats.getAverage() : 0.0)
                .maxJitterMs(jitterStats.getCount() > 0 ? jitterStats.getMax() : 0.0)
                .avgPacketLossPercent(lossStats.getCount() > 0 ? lossStats.getAverage() : 0.0)
                .maxPacketLossPercent(lossStats.getCount() > 0 ? lossStats.getMax() : 0.0)
                .avgLatencyMs(latencyStats.getCount() > 0 ? latencyStats.getAverage() : 0.0)
                .totalSamples(samples.size())
                .degradedSamples(degradedCount)
                .degradedPercentage(samples.size() > 0 ? (degradedCount * 100.0 / samples.size()) : 0.0)
                .mosTrend(mosTrend.direction().name())
                .jitterTrend(analyzeTrendForMetric(samples, QosMetrics::getJitterMs))
                .packetLossTrend(analyzeTrendForMetric(samples, QosMetrics::getPacketLossPercent))
                .dscpComplianceBreaches(dscpMap)
                .mosTimeSeries(mosTimeSeries)
                .periodStart(samples.get(0).getSampleTimestamp())
                .periodEnd(samples.get(samples.size() - 1).getSampleTimestamp())
                .build();
    }

    /**
     * Retrieves QoS metrics history for a call within a time range.
     *
     * @param callId the SIP Call-ID
     * @param start  period start
     * @param end    period end
     * @return ordered list of QoS samples
     */
    @Transactional(readOnly = true)
    public List<QosMetrics> getQosHistory(String callId, Instant start, Instant end) {
        return qosMetricsRepository.findByCallIdAndSampleTimestampBetween(callId, start, end);
    }

    /**
     * Processes an incoming QoS metrics sample asynchronously, computes
     * quality scores, and stores the result.
     *
     * @param metrics raw QoS metrics from the collection agent
     */
    @Async("metricsPool")
    @Transactional
    public void processQosSample(QosMetrics metrics) {
        if (metrics.getSampleTimestamp() == null) {
            metrics.setSampleTimestamp(Instant.now());
        }

        // Calculate packet loss if raw counts are available
        if (metrics.getPacketsExpected() != null && metrics.getPacketsReceived() != null) {
            PacketLossAnalyzer.PacketLossStats lossStats =
                    packetLossAnalyzer.calculateLossStats(
                            metrics.getPacketsExpected(), metrics.getPacketsReceived());
            metrics.setPacketsLost(lossStats.lostCount());
            metrics.setPacketLossPercent(lossStats.lossPercent());
        }

        calculateMos(metrics);
        log.debug("Processed QoS sample for call {} — MOS: {}",
                metrics.getCallId(), metrics.getMosScore());
    }

    /**
     * Resolves the codec type from metrics context. Falls back to G.711
     * as the most common enterprise codec.
     */
    private MosCalculator.Codec resolveCodec(QosMetrics metrics) {
        // In production, codec info would come from SDP negotiation stored in CallRecord
        return MosCalculator.Codec.G711_ULAW;
    }

    /**
     * Helper to compute the effective impairment factor for a given codec
     * and packet loss level.
     */
    private double calculateEffectiveImpairment(MosCalculator.Codec codec, double packetLossPct) {
        double ie = codec.getIe();
        double bpl = codec.getBpl();
        double ppl = Math.max(0.0, packetLossPct);
        return ie + (95.0 - ie) * ppl / (ppl + bpl);
    }

    /**
     * Analyzes trend for a specific metric extracted from QoS samples.
     */
    private String analyzeTrendForMetric(List<QosMetrics> samples,
                                         java.util.function.Function<QosMetrics, Double> extractor) {
        List<Double> values = samples.stream()
                .map(extractor)
                .filter(Objects::nonNull)
                .toList();
        TrendAnalyzer.TrendResult result = trendAnalyzer.analyzeTrend(values);
        return result.direction().name();
    }
}
