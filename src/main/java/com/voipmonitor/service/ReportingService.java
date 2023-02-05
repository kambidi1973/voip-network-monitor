package com.voipmonitor.service;

import com.voipmonitor.dto.CallStatsDto;
import com.voipmonitor.dto.QosReportDto;
import com.voipmonitor.repository.AlertRepository;
import com.voipmonitor.repository.CallRecordRepository;
import com.voipmonitor.repository.QosMetricsRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Historical reporting service for VoIP network performance analysis.
 *
 * <p>Generates daily, weekly, and monthly reports covering call quality,
 * trunk utilization, alert trends, and capacity planning metrics.
 * Reports support NOC daily handoff briefings and management reviews.</p>
 *
 * @author Gopala Rao Kambidi
 * @since 2.0.0
 */
@Service
@RequiredArgsConstructor
public class ReportingService {

    private static final Logger log = LoggerFactory.getLogger(ReportingService.class);

    private final CallRecordRepository callRecordRepository;
    private final QosMetricsRepository qosMetricsRepository;
    private final AlertRepository alertRepository;
    private final CallMonitorService callMonitorService;
    private final TrunkUtilizationService trunkUtilizationService;

    /**
     * Generates a comprehensive daily report for the specified date.
     *
     * @param date the report date
     * @return daily report containing call stats, QoS summary, and alert counts
     */
    @Transactional(readOnly = true)
    public Map<String, Object> generateDailyReport(LocalDate date) {
        Instant startOfDay = date.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant endOfDay = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("reportDate", date.toString());
        report.put("generatedAt", Instant.now().toString());

        // Call statistics
        CallStatsDto callStats = callMonitorService.getCallStatistics(startOfDay, endOfDay);
        report.put("callStatistics", callStats);

        // QoS summary
        Double avgMos = callRecordRepository.getAverageMos(startOfDay, endOfDay);
        report.put("averageMos", avgMos != null ? avgMos : 0.0);

        Double asr = callRecordRepository.getAnswerSeizureRatio(startOfDay, endOfDay);
        report.put("answerSeizureRatio", asr != null ? asr : 0.0);

        Double avgDuration = callRecordRepository.getAverageCallDuration(startOfDay, endOfDay);
        report.put("avgCallDurationSeconds", avgDuration != null ? avgDuration : 0.0);

        // Alert summary
        long alertCount = alertRepository.countByTriggeredAtBetween(startOfDay, endOfDay);
        report.put("totalAlerts", alertCount);

        List<Object[]> alertsByType = alertRepository.countAlertsByType(startOfDay, endOfDay);
        Map<String, Long> alertTypeMap = new LinkedHashMap<>();
        for (Object[] row : alertsByType) {
            alertTypeMap.put((String) row[0], (Long) row[1]);
        }
        report.put("alertsByType", alertTypeMap);

        // Hourly call distribution
        List<Object[]> hourlyData = callRecordRepository.getHourlyCallDistribution(
                startOfDay, endOfDay);
        Map<Integer, Long> hourlyDistribution = new LinkedHashMap<>();
        for (Object[] row : hourlyData) {
            hourlyDistribution.put(((Number) row[0]).intValue(), ((Number) row[1]).longValue());
        }
        report.put("hourlyCallDistribution", hourlyDistribution);

        // Low quality calls
        var lowQualityCalls = callRecordRepository.findLowQualityCalls(
                3.5, startOfDay, endOfDay);
        report.put("lowQualityCallCount", lowQualityCalls.size());

        log.info("Generated daily report for {} — {} calls, avg MOS: {}, {} alerts",
                date, callStats.getTotalCalls(), avgMos, alertCount);

        return report;
    }

    /**
     * Analyzes peak hour traffic patterns for capacity planning.
     *
     * @param start period start
     * @param end   period end
     * @return peak hour analysis with hourly call volumes and recommendations
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getPeakHourAnalysis(Instant start, Instant end) {
        Map<String, Object> analysis = new LinkedHashMap<>();

        List<Object[]> hourlyData = callRecordRepository.getHourlyCallDistribution(start, end);

        int peakHour = 0;
        long peakVolume = 0;
        Map<Integer, Long> distribution = new LinkedHashMap<>();

        for (Object[] row : hourlyData) {
            int hour = ((Number) row[0]).intValue();
            long count = ((Number) row[1]).longValue();
            distribution.put(hour, count);
            if (count > peakVolume) {
                peakVolume = count;
                peakHour = hour;
            }
        }

        analysis.put("hourlyDistribution", distribution);
        analysis.put("peakHour", peakHour);
        analysis.put("peakHourVolume", peakVolume);
        analysis.put("periodStart", start.toString());
        analysis.put("periodEnd", end.toString());

        // Codec distribution during the period
        List<Object[]> codecData = callRecordRepository.getCodecDistribution(start, end);
        Map<String, Long> codecs = new LinkedHashMap<>();
        for (Object[] row : codecData) {
            codecs.put((String) row[0], (Long) row[1]);
        }
        analysis.put("codecDistribution", codecs);

        log.info("Peak hour analysis: hour={}, volume={} calls", peakHour, peakVolume);
        return analysis;
    }

    /**
     * Generates capacity planning data including trunk utilization trends,
     * Erlang projections, and growth recommendations.
     *
     * @return capacity planning report
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getCapacityPlanningData() {
        Map<String, Object> capacityData = new LinkedHashMap<>();

        // Current trunk utilization
        var trunkUtilization = trunkUtilizationService.getTrunkUtilization();
        capacityData.put("trunkUtilization", trunkUtilization);

        // 7-day call trend
        Instant weekAgo = Instant.now().minus(7, ChronoUnit.DAYS);
        Instant now = Instant.now();

        Double weeklyAvgMos = callRecordRepository.getAverageMos(weekAgo, now);
        capacityData.put("weeklyAverageMos", weeklyAvgMos != null ? weeklyAvgMos : 0.0);

        Double weeklyAsr = callRecordRepository.getAnswerSeizureRatio(weekAgo, now);
        capacityData.put("weeklyAnswerSeizureRatio", weeklyAsr != null ? weeklyAsr : 0.0);

        long weeklyAlerts = alertRepository.countByTriggeredAtBetween(weekAgo, now);
        capacityData.put("weeklyAlertCount", weeklyAlerts);

        capacityData.put("generatedAt", Instant.now().toString());

        log.info("Capacity planning data generated");
        return capacityData;
    }
}
