package com.voipmonitor.service;

import com.voipmonitor.model.TrunkGroup;
import com.voipmonitor.repository.TrunkGroupRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Real-time trunk group capacity monitoring and Erlang traffic analysis.
 *
 * <p>Monitors SIP trunk utilization to prevent call blocking due to
 * trunk exhaustion. Provides Erlang-B traffic engineering calculations
 * for capacity planning.</p>
 *
 * <p>Erlang-B formula relates traffic intensity (Erlangs), number of
 * trunks, and Grade of Service (blocking probability):</p>
 * <pre>
 * B(N, A) = (A^N / N!) / sum(k=0..N, A^k / k!)
 * </pre>
 * <p>where A = traffic in Erlangs, N = number of trunks.</p>
 *
 * @author Gopala Rao Kambidi
 * @since 1.5.0
 */
@Service
@RequiredArgsConstructor
public class TrunkUtilizationService {

    private static final Logger log = LoggerFactory.getLogger(TrunkUtilizationService.class);

    private final TrunkGroupRepository trunkGroupRepository;

    /**
     * Returns current utilization data for all trunk groups.
     *
     * @return map of trunk group name to utilization details
     */
    @Transactional(readOnly = true)
    public Map<String, TrunkUtilizationDto> getTrunkUtilization() {
        List<TrunkGroup> trunks = trunkGroupRepository.findAll();
        Map<String, TrunkUtilizationDto> utilization = new LinkedHashMap<>();

        for (TrunkGroup trunk : trunks) {
            utilization.put(trunk.getName(), new TrunkUtilizationDto(
                    trunk.getName(),
                    trunk.getTotalChannels(),
                    trunk.getActiveChannels(),
                    trunk.getAvailableChannels(),
                    trunk.getReservedChannels(),
                    trunk.getUtilizationPercent(),
                    trunk.getPeakChannelsToday(),
                    trunk.getPeakTimeToday(),
                    Boolean.TRUE.equals(trunk.getInService()),
                    trunk.isAboveWarningThreshold(),
                    trunk.isAboveCriticalThreshold(),
                    trunk.getCarrier(),
                    trunk.getDirection()
            ));
        }
        return utilization;
    }

    /**
     * Forecasts trunk capacity needs based on current traffic patterns
     * and Erlang-B calculations.
     *
     * @param trunkGroupName the trunk group to analyze
     * @return capacity forecast with recommendations
     */
    @Transactional(readOnly = true)
    public CapacityForecast getCapacityForecast(String trunkGroupName) {
        TrunkGroup trunk = trunkGroupRepository.findByName(trunkGroupName)
                .orElseThrow(() -> new NoSuchElementException(
                        "Trunk group not found: " + trunkGroupName));

        double currentErlangs = trunk.getBusyHourErlangs() != null
                ? trunk.getBusyHourErlangs() : 0.0;
        int currentChannels = trunk.getTotalChannels();
        double currentGoS = trunk.getGradeOfService();

        // Calculate GoS for current configuration
        double calculatedGoS = erlangBBlockingProbability(currentChannels, currentErlangs);

        // Determine recommended channels for target GoS of 0.01 (P.01)
        int recommendedChannels = calculateRequiredChannels(currentErlangs, 0.01);

        // Forecast with 20% traffic growth
        double projectedErlangs = currentErlangs * 1.2;
        int channelsForGrowth = calculateRequiredChannels(projectedErlangs, 0.01);

        log.info("Capacity forecast for {}: current={:.1f}E/{} channels, " +
                "recommended={} channels, growth projection={} channels",
                trunkGroupName, currentErlangs, currentChannels,
                recommendedChannels, channelsForGrowth);

        return new CapacityForecast(
                trunkGroupName,
                currentErlangs,
                currentChannels,
                calculatedGoS,
                recommendedChannels,
                projectedErlangs,
                channelsForGrowth,
                channelsForGrowth - currentChannels
        );
    }

    /**
     * Returns Erlang traffic metrics for a trunk group.
     *
     * @param trunkGroupName the trunk group name
     * @return Erlang metrics including traffic intensity, ASR, and BHCA
     */
    @Transactional(readOnly = true)
    public ErlangMetrics getErlangMetrics(String trunkGroupName) {
        TrunkGroup trunk = trunkGroupRepository.findByName(trunkGroupName)
                .orElseThrow(() -> new NoSuchElementException(
                        "Trunk group not found: " + trunkGroupName));

        double trafficErlangs = trunk.getBusyHourErlangs() != null
                ? trunk.getBusyHourErlangs() : 0.0;

        // Calculate from BHCA and average hold time if Erlang value not set
        if (trafficErlangs == 0.0 && trunk.getBusyHourCallAttempts() != null
                && trunk.getAvgCallDurationSeconds() != null) {
            trafficErlangs = (trunk.getBusyHourCallAttempts()
                    * trunk.getAvgCallDurationSeconds()) / 3600.0;
        }

        double goS = erlangBBlockingProbability(trunk.getTotalChannels(), trafficErlangs);

        return new ErlangMetrics(
                trunkGroupName,
                trafficErlangs,
                trunk.getTotalChannels(),
                goS,
                trunk.getBusyHourCallAttempts() != null ? trunk.getBusyHourCallAttempts() : 0,
                trunk.getAvgCallDurationSeconds() != null ? trunk.getAvgCallDurationSeconds() : 0.0,
                trunk.getAnswerSeizureRatio() != null ? trunk.getAnswerSeizureRatio() : 0.0,
                trunk.getAvgPostDialDelay() != null ? trunk.getAvgPostDialDelay() : 0.0,
                trunk.getCallsToday() != null ? trunk.getCallsToday() : 0,
                trunk.getFailedCallsToday() != null ? trunk.getFailedCallsToday() : 0,
                trunk.getBlockedCallsToday() != null ? trunk.getBlockedCallsToday() : 0
        );
    }

    /**
     * Computes the Erlang-B blocking probability using iterative calculation
     * (more numerically stable than the direct factorial formula).
     *
     * @param numChannels number of trunk channels (N)
     * @param trafficLoad traffic intensity in Erlangs (A)
     * @return blocking probability (0.0 to 1.0)
     */
    public double erlangBBlockingProbability(int numChannels, double trafficLoad) {
        if (numChannels <= 0 || trafficLoad <= 0) return 0.0;

        // Iterative Erlang-B: B(0,A) = 1, B(n,A) = A*B(n-1,A) / (n + A*B(n-1,A))
        double b = 1.0;
        for (int n = 1; n <= numChannels; n++) {
            b = (trafficLoad * b) / (n + trafficLoad * b);
        }
        return b;
    }

    /**
     * Calculates the minimum number of channels needed to achieve a
     * target Grade of Service for a given traffic load.
     *
     * @param trafficLoad    traffic intensity in Erlangs
     * @param targetGoS      target blocking probability (e.g. 0.01 for P.01)
     * @return minimum channel count
     */
    private int calculateRequiredChannels(double trafficLoad, double targetGoS) {
        if (trafficLoad <= 0) return 1;

        for (int n = 1; n <= 10000; n++) {
            double goS = erlangBBlockingProbability(n, trafficLoad);
            if (goS <= targetGoS) {
                return n;
            }
        }
        return (int) Math.ceil(trafficLoad) + 1;
    }

    public record TrunkUtilizationDto(
            String name,
            int totalChannels,
            int activeChannels,
            int availableChannels,
            int reservedChannels,
            double utilizationPercent,
            int peakChannelsToday,
            java.time.Instant peakTimeToday,
            boolean inService,
            boolean warningLevel,
            boolean criticalLevel,
            String carrier,
            String direction
    ) {}

    public record CapacityForecast(
            String trunkGroup,
            double currentErlangs,
            int currentChannels,
            double currentGoS,
            int recommendedChannels,
            double projectedErlangs,
            int channelsForGrowth,
            int additionalChannelsNeeded
    ) {}

    public record ErlangMetrics(
            String trunkGroup,
            double trafficErlangs,
            int totalChannels,
            double gradeOfService,
            long busyHourCallAttempts,
            double avgCallDurationSeconds,
            double answerSeizureRatio,
            double avgPostDialDelayMs,
            long totalCallsToday,
            long failedCallsToday,
            long blockedCallsToday
    ) {}
}
