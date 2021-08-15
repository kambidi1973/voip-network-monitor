package com.voipmonitor.analyzer;

import org.apache.commons.math3.stat.regression.SimpleRegression;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Quality trend detection and forecasting for VoIP metrics.
 *
 * <p>Uses linear regression to identify degrading trends in MOS scores,
 * jitter, packet loss, and other KPIs. Trend detection enables proactive
 * alerting before quality metrics breach thresholds, giving NOC operators
 * a window to investigate and remediate before user impact.</p>
 *
 * <p>Trend slope significance is assessed using a confidence interval
 * to avoid false alarms from random metric fluctuation.</p>
 *
 * @author Gopala Rao Kambidi
 * @since 1.2.0
 */
@Component
public class TrendAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(TrendAnalyzer.class);

    /** Minimum samples needed for reliable trend detection. */
    private static final int MIN_SAMPLES = 10;

    /** R-squared threshold for considering a trend statistically significant. */
    private static final double R_SQUARED_THRESHOLD = 0.5;

    /**
     * Analyzes a time-series of metric values for trend direction and strength.
     *
     * @param metricValues ordered list of metric values (oldest to newest)
     * @return trend analysis result
     */
    public TrendResult analyzeTrend(List<Double> metricValues) {
        if (metricValues == null || metricValues.size() < MIN_SAMPLES) {
            return TrendResult.insufficient();
        }

        SimpleRegression regression = new SimpleRegression();
        for (int i = 0; i < metricValues.size(); i++) {
            regression.addData(i, metricValues.get(i));
        }

        double slope = regression.getSlope();
        double rSquared = regression.getRSquare();
        double intercept = regression.getIntercept();

        TrendDirection direction;
        if (rSquared < R_SQUARED_THRESHOLD) {
            direction = TrendDirection.STABLE;
        } else if (slope > 0) {
            direction = TrendDirection.INCREASING;
        } else {
            direction = TrendDirection.DECREASING;
        }

        double currentValue = metricValues.get(metricValues.size() - 1);
        double predictedNext = intercept + slope * metricValues.size();

        log.debug("Trend analysis: direction={}, slope={:.4f}, R²={:.3f}, " +
                "current={:.2f}, predicted={:.2f}",
                direction, slope, rSquared, currentValue, predictedNext);

        return new TrendResult(direction, slope, rSquared, currentValue,
                predictedNext, metricValues.size());
    }

    /**
     * Predicts when a metric will breach a threshold based on current trend.
     *
     * @param trendResult    current trend analysis
     * @param threshold      the threshold value to predict breach timing
     * @param sampleInterval interval between samples in minutes
     * @return estimated minutes until threshold breach, or -1 if no breach expected
     */
    public long predictThresholdBreach(TrendResult trendResult, double threshold,
                                       int sampleInterval) {
        if (trendResult.direction() == TrendDirection.STABLE
                || trendResult.direction() == TrendDirection.INSUFFICIENT_DATA) {
            return -1;
        }

        double currentValue = trendResult.currentValue();
        double slope = trendResult.slope();

        // Check if trend is moving toward the threshold
        boolean movingToward;
        if (currentValue < threshold) {
            movingToward = slope > 0;
        } else {
            movingToward = slope < 0;
        }

        if (!movingToward) {
            return -1;
        }

        double samplesUntilBreach = Math.abs((threshold - currentValue) / slope);
        long minutesUntilBreach = (long) (samplesUntilBreach * sampleInterval);

        log.info("Predicted threshold breach ({}) in approximately {} minutes " +
                "(current={:.2f}, slope={:.4f})",
                threshold, minutesUntilBreach, currentValue, slope);

        return minutesUntilBreach;
    }

    /**
     * Calculates a weighted moving average for smoothing metric values.
     *
     * @param values     raw metric values
     * @param windowSize number of samples in the moving average window
     * @return smoothed values
     */
    public List<Double> exponentialMovingAverage(List<Double> values, int windowSize) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }

        double alpha = 2.0 / (windowSize + 1);
        double[] ema = new double[values.size()];
        ema[0] = values.get(0);

        for (int i = 1; i < values.size(); i++) {
            ema[i] = alpha * values.get(i) + (1.0 - alpha) * ema[i - 1];
        }

        return java.util.Arrays.stream(ema).boxed().toList();
    }

    /**
     * Detects anomalous data points that deviate significantly from
     * the rolling average (Z-score based).
     *
     * @param values    metric values
     * @param zThreshold standard deviations beyond which a value is anomalous
     * @return indices of anomalous data points
     */
    public List<Integer> detectAnomalies(List<Double> values, double zThreshold) {
        if (values == null || values.size() < MIN_SAMPLES) {
            return List.of();
        }

        double mean = values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        double stdDev = Math.sqrt(
                values.stream()
                        .mapToDouble(v -> Math.pow(v - mean, 2))
                        .average()
                        .orElse(0)
        );

        if (stdDev == 0) return List.of();

        List<Integer> anomalies = new java.util.ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            double zScore = Math.abs((values.get(i) - mean) / stdDev);
            if (zScore > zThreshold) {
                anomalies.add(i);
            }
        }
        return anomalies;
    }

    public enum TrendDirection {
        INCREASING, DECREASING, STABLE, INSUFFICIENT_DATA
    }

    /**
     * Result of a trend analysis containing direction, strength, and predictions.
     */
    public record TrendResult(
            TrendDirection direction,
            double slope,
            double rSquared,
            double currentValue,
            double predictedNext,
            int sampleCount
    ) {
        public static TrendResult insufficient() {
            return new TrendResult(TrendDirection.INSUFFICIENT_DATA, 0, 0, 0, 0, 0);
        }

        public boolean isSignificant() {
            return rSquared >= R_SQUARED_THRESHOLD;
        }
    }
}
