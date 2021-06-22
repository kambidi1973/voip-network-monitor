package com.voipmonitor.analyzer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Packet loss analysis for VoIP RTP streams.
 *
 * <p>Distinguishes between random and bursty packet loss patterns,
 * which have different impacts on perceived voice quality. Burst losses
 * (consecutive packet drops) are more damaging than random losses of
 * the same overall percentage because codec PLC (Packet Loss Concealment)
 * algorithms cannot interpolate over long gaps.</p>
 *
 * <p>Classification follows the Gilbert-Elliott burst/gap model used in
 * ITU-T G.107 Appendix I for effective impairment calculation.</p>
 *
 * @author Gopala Rao Kambidi
 * @since 1.2.0
 */
@Component
public class PacketLossAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(PacketLossAnalyzer.class);

    /**
     * Calculates packet loss statistics from sequence number analysis.
     *
     * @param expectedCount total packets expected based on RTP timing
     * @param receivedCount total packets actually received
     * @return loss statistics
     */
    public PacketLossStats calculateLossStats(long expectedCount, long receivedCount) {
        if (expectedCount <= 0) {
            return PacketLossStats.empty();
        }
        long lostCount = Math.max(0, expectedCount - receivedCount);
        double lossPercent = (lostCount * 100.0) / expectedCount;

        return new PacketLossStats(expectedCount, receivedCount, lostCount, lossPercent);
    }

    /**
     * Analyzes burst/gap loss patterns from a boolean sequence of received packets.
     *
     * <p>A burst is defined as a sequence of 4 or more consecutive lost packets
     * (or a lost packet preceded/followed by other lost packets within a window
     * of 4 packets). Gap periods represent intervals with random, isolated losses.</p>
     *
     * @param packetReceived boolean array where true = received, false = lost
     * @return burst/gap analysis result
     */
    public BurstGapAnalysis analyzeBurstGapPattern(boolean[] packetReceived) {
        if (packetReceived == null || packetReceived.length == 0) {
            return BurstGapAnalysis.empty();
        }

        int burstCount = 0;
        int totalBurstLength = 0;
        int currentBurstLength = 0;
        int maxBurstLength = 0;
        int gapLostPackets = 0;
        int gapPackets = 0;
        int burstLostPackets = 0;
        int burstPackets = 0;
        boolean inBurst = false;

        for (int i = 0; i < packetReceived.length; i++) {
            if (!packetReceived[i]) {
                currentBurstLength++;
                if (currentBurstLength >= 4 && !inBurst) {
                    inBurst = true;
                    burstCount++;
                }
            } else {
                if (inBurst) {
                    totalBurstLength += currentBurstLength;
                    burstLostPackets += currentBurstLength;
                    burstPackets += currentBurstLength;
                    maxBurstLength = Math.max(maxBurstLength, currentBurstLength);
                    inBurst = false;
                } else if (currentBurstLength > 0) {
                    gapLostPackets += currentBurstLength;
                }
                currentBurstLength = 0;
                if (!inBurst) {
                    gapPackets++;
                }
            }
        }

        // Handle trailing burst
        if (inBurst) {
            totalBurstLength += currentBurstLength;
            burstLostPackets += currentBurstLength;
            burstPackets += currentBurstLength;
            maxBurstLength = Math.max(maxBurstLength, currentBurstLength);
        } else if (currentBurstLength > 0) {
            gapLostPackets += currentBurstLength;
        }

        double avgBurstLength = burstCount > 0 ? (double) totalBurstLength / burstCount : 0.0;
        double burstDensity = burstPackets > 0 ? (double) burstLostPackets / burstPackets : 0.0;
        double gapDensity = gapPackets > 0 ? (double) gapLostPackets / gapPackets : 0.0;

        log.debug("Burst/gap analysis: bursts={}, avgLen={:.1f}, maxLen={}, " +
                "burstDensity={:.3f}, gapDensity={:.3f}",
                burstCount, avgBurstLength, maxBurstLength, burstDensity, gapDensity);

        return new BurstGapAnalysis(
                burstCount, avgBurstLength, maxBurstLength,
                burstDensity, gapDensity, burstLostPackets, gapLostPackets
        );
    }

    /**
     * Evaluates the impact of current packet loss on voice quality.
     *
     * @param lossPercent overall packet loss percentage
     * @param burstDensity burst loss density (0.0-1.0)
     * @return quality impact assessment
     */
    public String assessLossImpact(double lossPercent, double burstDensity) {
        if (lossPercent < 0.5 && burstDensity < 0.1) return "Negligible";
        if (lossPercent < 1.0 && burstDensity < 0.2) return "Minor";
        if (lossPercent < 3.0 && burstDensity < 0.4) return "Moderate";
        if (lossPercent < 5.0) return "Significant";
        return "Severe";
    }

    /**
     * Basic packet loss statistics.
     */
    public record PacketLossStats(
            long expectedCount,
            long receivedCount,
            long lostCount,
            double lossPercent
    ) {
        public static PacketLossStats empty() {
            return new PacketLossStats(0, 0, 0, 0.0);
        }
    }

    /**
     * Burst/gap loss pattern analysis following the Gilbert-Elliott model.
     */
    public record BurstGapAnalysis(
            int burstCount,
            double avgBurstLength,
            int maxBurstLength,
            double burstDensity,
            double gapDensity,
            int burstLostPackets,
            int gapLostPackets
    ) {
        public static BurstGapAnalysis empty() {
            return new BurstGapAnalysis(0, 0, 0, 0, 0, 0, 0);
        }
    }
}
