package com.voipmonitor.analyzer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.DoubleSummaryStatistics;
import java.util.LinkedList;
import java.util.List;

/**
 * Jitter analysis engine implementing RFC 3550 inter-arrival time
 * variation calculations.
 *
 * <p>Jitter is a critical VoIP quality metric representing the variation
 * in packet arrival times. High jitter causes audio artifacts (choppy
 * voice) even when no packets are lost, as the jitter buffer cannot
 * compensate for excessive variation.</p>
 *
 * <p>The RFC 3550 jitter estimator uses an exponentially weighted moving
 * average with gain 1/16, providing a smoothed estimate that tracks
 * the inter-arrival variance.</p>
 *
 * <p>Acceptable thresholds per industry practice:</p>
 * <ul>
 *   <li>&lt; 20ms — Excellent, no perceptible impact</li>
 *   <li>20-30ms — Good, manageable by adaptive jitter buffers</li>
 *   <li>30-50ms — Fair, jitter buffer may discard late packets</li>
 *   <li>&gt; 50ms — Poor, significant voice quality degradation</li>
 * </ul>
 *
 * @author Gopala Rao Kambidi
 * @since 1.2.0
 * @see <a href="https://tools.ietf.org/html/rfc3550#section-6.4.1">RFC 3550 Section 6.4.1</a>
 */
@Component
public class JitterAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(JitterAnalyzer.class);

    /** RFC 3550 smoothing gain (1/16). */
    private static final double SMOOTHING_GAIN = 1.0 / 16.0;

    /**
     * Calculates the RFC 3550 inter-arrival jitter from a sequence of
     * inter-packet arrival times.
     *
     * <p>J(i) = J(i-1) + (|D(i-1,i)| - J(i-1)) / 16</p>
     * <p>where D(i-1,i) is the difference in transit time between consecutive packets.</p>
     *
     * @param arrivalTimesMs ordered list of packet arrival times in milliseconds
     * @param sendIntervalsMs ordered list of sender-side packet intervals in milliseconds
     * @return smoothed jitter estimate in milliseconds
     */
    public double calculateRfc3550Jitter(List<Double> arrivalTimesMs,
                                         List<Double> sendIntervalsMs) {
        if (arrivalTimesMs == null || sendIntervalsMs == null
                || arrivalTimesMs.size() < 2 || sendIntervalsMs.size() < 2) {
            return 0.0;
        }

        int count = Math.min(arrivalTimesMs.size(), sendIntervalsMs.size());
        double jitter = 0.0;

        for (int i = 1; i < count; i++) {
            double receiveInterval = arrivalTimesMs.get(i) - arrivalTimesMs.get(i - 1);
            double sendInterval = sendIntervalsMs.get(i) - sendIntervalsMs.get(i - 1);
            double transit = Math.abs(receiveInterval - sendInterval);
            jitter += (transit - jitter) * SMOOTHING_GAIN;
        }

        log.debug("RFC 3550 jitter calculated from {} samples: {:.2f}ms", count, jitter);
        return jitter;
    }

    /**
     * Calculates jitter statistics from a series of delay measurements.
     *
     * @param delayMeasurementsMs list of one-way delay measurements in milliseconds
     * @return jitter statistics result
     */
    public JitterStats analyzeJitter(List<Double> delayMeasurementsMs) {
        if (delayMeasurementsMs == null || delayMeasurementsMs.size() < 2) {
            return JitterStats.empty();
        }

        DoubleSummaryStatistics stats = delayMeasurementsMs.stream()
                .mapToDouble(Double::doubleValue)
                .summaryStatistics();

        double mean = stats.getAverage();

        // Calculate standard deviation (jitter)
        double variance = delayMeasurementsMs.stream()
                .mapToDouble(d -> Math.pow(d - mean, 2))
                .average()
                .orElse(0.0);
        double stdDev = Math.sqrt(variance);

        // Calculate peak-to-peak jitter
        double peakToPeak = stats.getMax() - stats.getMin();

        // Calculate inter-packet jitter (variation between consecutive packets)
        List<Double> interPacketDeltas = new LinkedList<>();
        for (int i = 1; i < delayMeasurementsMs.size(); i++) {
            interPacketDeltas.add(
                    Math.abs(delayMeasurementsMs.get(i) - delayMeasurementsMs.get(i - 1)));
        }
        double avgInterPacketJitter = interPacketDeltas.stream()
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);

        return new JitterStats(
                stdDev,
                peakToPeak,
                avgInterPacketJitter,
                stats.getMax(),
                stats.getMin(),
                mean,
                delayMeasurementsMs.size()
        );
    }

    /**
     * Recommends a jitter buffer size based on observed jitter characteristics.
     *
     * <p>The recommended buffer is set to 2x the average jitter plus 10ms
     * headroom, capped between 20ms and 200ms. Adaptive jitter buffers
     * should use this as a starting nominal depth.</p>
     *
     * @param avgJitterMs average jitter in milliseconds
     * @param maxJitterMs maximum observed jitter in milliseconds
     * @return recommended jitter buffer depth in milliseconds
     */
    public int recommendJitterBufferSize(double avgJitterMs, double maxJitterMs) {
        double recommended = (avgJitterMs * 2.0) + 10.0;
        recommended = Math.max(20.0, Math.min(200.0, recommended));

        if (maxJitterMs > avgJitterMs * 3.0) {
            recommended = Math.min(200.0, recommended * 1.5);
            log.info("High jitter variance detected — recommending larger buffer: {}ms",
                    (int) recommended);
        }
        return (int) Math.ceil(recommended);
    }

    /**
     * Returns a quality assessment label based on jitter value.
     *
     * @param jitterMs jitter in milliseconds
     * @return quality label
     */
    public String getJitterQualityLabel(double jitterMs) {
        if (jitterMs < 20.0) return "Excellent";
        if (jitterMs < 30.0) return "Good";
        if (jitterMs < 50.0) return "Fair";
        return "Poor";
    }

    /**
     * Aggregated jitter statistics for a measurement window.
     */
    public record JitterStats(
            double standardDeviation,
            double peakToPeak,
            double avgInterPacketJitter,
            double maxDelay,
            double minDelay,
            double meanDelay,
            int sampleCount
    ) {
        public static JitterStats empty() {
            return new JitterStats(0, 0, 0, 0, 0, 0, 0);
        }
    }
}
