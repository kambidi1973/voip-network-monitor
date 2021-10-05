package com.voipmonitor.service;

import com.voipmonitor.dto.CallStatsDto;
import com.voipmonitor.model.CallRecord;
import com.voipmonitor.model.enums.CallState;
import com.voipmonitor.repository.CallRecordRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Service for tracking active SIP sessions, call states, and registration status.
 *
 * <p>Maintains an in-memory cache of active calls for low-latency dashboard
 * queries while persisting all call detail records to the database for
 * historical analysis and CDR reporting.</p>
 *
 * <p>Call lifecycle events are correlated using the SIP Call-ID header,
 * which uniquely identifies a dialog across all SIP transactions.</p>
 *
 * @author Gopala Rao Kambidi
 * @since 1.0.0
 */
@Service
@RequiredArgsConstructor
public class CallMonitorService {

    private static final Logger log = LoggerFactory.getLogger(CallMonitorService.class);

    private final CallRecordRepository callRecordRepository;

    /** In-memory cache of active calls keyed by SIP Call-ID for fast lookup. */
    private final Map<String, CallRecord> activeCallCache = new ConcurrentHashMap<>();

    /**
     * Starts monitoring by loading active calls from the database into cache.
     * Called on application startup and periodically to reconcile state.
     */
    @Scheduled(fixedRate = 60_000, initialDelay = 5_000)
    @Transactional(readOnly = true)
    public void startCallMonitoring() {
        log.debug("Refreshing active call cache from database");
        List<CallRecord> activeCalls = callRecordRepository.findActiveCalls();

        Set<String> dbCallIds = activeCalls.stream()
                .map(CallRecord::getCallId)
                .collect(Collectors.toSet());

        // Remove stale entries from cache that are no longer active in DB
        activeCallCache.keySet().removeIf(callId -> !dbCallIds.contains(callId));

        // Add or update cache entries
        for (CallRecord call : activeCalls) {
            activeCallCache.put(call.getCallId(), call);
        }

        log.info("Active call cache refreshed: {} calls tracked", activeCallCache.size());
    }

    /**
     * Returns all currently active calls from the in-memory cache.
     *
     * @return list of active call records
     */
    public List<CallRecord> getActiveCalls() {
        return new ArrayList<>(activeCallCache.values());
    }

    /**
     * Retrieves a specific call by its SIP Call-ID.
     *
     * @param callId the SIP Call-ID header value
     * @return the call record, or empty if not found
     */
    public Optional<CallRecord> getCallById(String callId) {
        CallRecord cached = activeCallCache.get(callId);
        if (cached != null) {
            return Optional.of(cached);
        }
        return callRecordRepository.findByCallId(callId);
    }

    /**
     * Updates the state of a call and persists the change.
     *
     * <p>When a call transitions to a terminal state (COMPLETED, FAILED,
     * CANCELLED), it is removed from the active call cache and the end
     * time is recorded for CDR duration calculation.</p>
     *
     * @param callId   the SIP Call-ID
     * @param newState the new call state
     * @return the updated call record
     * @throws NoSuchElementException if the call is not found
     */
    @Transactional
    public CallRecord updateCallState(String callId, CallState newState) {
        CallRecord call = callRecordRepository.findByCallId(callId)
                .orElseThrow(() -> new NoSuchElementException(
                        "Call not found: " + callId));

        CallState previousState = call.getCallState();
        call.setCallState(newState);

        if (newState == CallState.CONNECTED && call.getAnswerTime() == null) {
            call.setAnswerTime(Instant.now());
            long pdd = Duration.between(call.getStartTime(), Instant.now()).toMillis();
            call.setPostDialDelay(pdd);
            log.info("Call {} answered — PDD: {}ms", callId, pdd);
        }

        if (newState.isTerminal()) {
            call.setEndTime(Instant.now());
            activeCallCache.remove(callId);
            log.info("Call {} terminated: {} -> {}", callId, previousState, newState);
        } else {
            activeCallCache.put(callId, call);
        }

        return callRecordRepository.save(call);
    }

    /**
     * Registers a new call and adds it to the active call cache.
     *
     * @param callRecord the new call record
     * @return the persisted call record
     */
    @Transactional
    public CallRecord registerCall(CallRecord callRecord) {
        if (callRecord.getStartTime() == null) {
            callRecord.setStartTime(Instant.now());
        }
        if (callRecord.getCallState() == null) {
            callRecord.setCallState(CallState.INITIATING);
        }
        CallRecord saved = callRecordRepository.save(callRecord);
        activeCallCache.put(saved.getCallId(), saved);
        log.info("New call registered: {} ({} -> {})",
                saved.getCallId(), saved.getCallerUri(), saved.getCalleeUri());
        return saved;
    }

    /**
     * Generates aggregated call statistics for a specified time period.
     *
     * @param start period start timestamp
     * @param end   period end timestamp
     * @return call statistics DTO
     */
    @Transactional(readOnly = true)
    public CallStatsDto getCallStatistics(Instant start, Instant end) {
        long activeCalls = callRecordRepository.countActiveCalls();
        Double avgMos = callRecordRepository.getAverageMos(start, end);
        Double asr = callRecordRepository.getAnswerSeizureRatio(start, end);
        Double avgDuration = callRecordRepository.getAverageCallDuration(start, end);

        Page<CallRecord> callPage = callRecordRepository.findByStartTimeBetween(
                start, end, Pageable.unpaged());
        long totalCalls = callPage.getTotalElements();

        long completedCalls = callPage.getContent().stream()
                .filter(c -> c.getCallState() == CallState.COMPLETED)
                .count();
        long failedCalls = callPage.getContent().stream()
                .filter(c -> c.getCallState() == CallState.FAILED)
                .count();

        // Codec distribution
        List<Object[]> codecData = callRecordRepository.getCodecDistribution(start, end);
        Map<String, Long> callsByCodec = new LinkedHashMap<>();
        for (Object[] row : codecData) {
            callsByCodec.put((String) row[0], (Long) row[1]);
        }

        // Hourly distribution
        List<Object[]> hourlyData = callRecordRepository.getHourlyCallDistribution(start, end);
        Map<Integer, Long> hourlyDistribution = new LinkedHashMap<>();
        for (Object[] row : hourlyData) {
            int hour = ((Number) row[0]).intValue();
            long count = ((Number) row[1]).longValue();
            hourlyDistribution.put(hour, count);
        }

        return CallStatsDto.builder()
                .totalCalls(totalCalls)
                .activeCalls(activeCalls)
                .completedCalls(completedCalls)
                .failedCalls(failedCalls)
                .answerSeizureRatio(asr != null ? asr : 0.0)
                .avgCallDurationSeconds(avgDuration != null ? avgDuration : 0.0)
                .avgMosScore(avgMos != null ? avgMos : 0.0)
                .callsByCodec(callsByCodec)
                .hourlyDistribution(hourlyDistribution)
                .periodStart(start)
                .periodEnd(end)
                .build();
    }

    /**
     * Detects and cleans up stale calls that have been active for an
     * unreasonable duration, indicating a missed BYE or monitoring gap.
     */
    @Scheduled(fixedRate = 300_000)
    @Transactional
    public void cleanupStaleCalls() {
        Instant staleThreshold = Instant.now().minus(24, ChronoUnit.HOURS);
        int cleaned = 0;
        for (Map.Entry<String, CallRecord> entry : activeCallCache.entrySet()) {
            CallRecord call = entry.getValue();
            if (call.getStartTime() != null && call.getStartTime().isBefore(staleThreshold)) {
                call.setCallState(CallState.FAILED);
                call.setEndTime(Instant.now());
                callRecordRepository.save(call);
                activeCallCache.remove(entry.getKey());
                cleaned++;
            }
        }
        if (cleaned > 0) {
            log.warn("Cleaned up {} stale calls exceeding 24-hour duration", cleaned);
        }
    }
}
