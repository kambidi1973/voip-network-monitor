package com.voipmonitor.service;

import com.voipmonitor.model.NetworkDevice;
import com.voipmonitor.model.enums.DeviceType;
import com.voipmonitor.repository.NetworkDeviceRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * SNMP-based network device discovery and health monitoring service.
 *
 * <p>Performs periodic SNMP polling of registered devices to collect
 * health metrics including CPU, memory, active sessions, and uptime.
 * Supports SNMPv2c and SNMPv3 with authentication and privacy.</p>
 *
 * <p>Common SNMP OIDs polled:</p>
 * <ul>
 *   <li>sysDescr (.1.3.6.1.2.1.1.1.0) — device description</li>
 *   <li>sysUpTime (.1.3.6.1.2.1.1.3.0) — uptime timeticks</li>
 *   <li>hrProcessorLoad (.1.3.6.1.2.1.25.3.3.1.2) — CPU load</li>
 *   <li>hrStorageUsed (.1.3.6.1.2.1.25.2.3.1.6) — memory usage</li>
 * </ul>
 *
 * @author Gopala Rao Kambidi
 * @since 1.0.0
 */
@Service
@RequiredArgsConstructor
public class DeviceDiscoveryService {

    private static final Logger log = LoggerFactory.getLogger(DeviceDiscoveryService.class);

    private final NetworkDeviceRepository deviceRepository;

    /**
     * Discovers devices on the network by polling known subnet ranges.
     * In production, this would use SNMP4J to perform SNMP walks;
     * here it processes the registered device inventory.
     *
     * @return list of discovered or updated devices
     */
    @Scheduled(fixedRate = 300_000, initialDelay = 10_000)
    @Transactional
    public List<NetworkDevice> discoverDevices() {
        log.info("Starting device discovery cycle");
        List<NetworkDevice> monitoredDevices = deviceRepository.findByMonitoringEnabledTrue();
        List<NetworkDevice> updatedDevices = new ArrayList<>();

        for (NetworkDevice device : monitoredDevices) {
            try {
                pollDevice(device);
                device.setOnline(true);
                device.setLastPolled(Instant.now());
                updatedDevices.add(deviceRepository.save(device));
                log.debug("Polled device {} ({}) — CPU: {}%, Memory: {}%, Sessions: {}/{}",
                        device.getDisplayName(), device.getIpAddress(),
                        device.getCpuUtilization(), device.getMemoryUtilization(),
                        device.getActiveSessions(), device.getMaxSessions());
            } catch (Exception e) {
                device.setOnline(false);
                deviceRepository.save(device);
                log.warn("Failed to poll device {} ({}): {}",
                        device.getDisplayName(), device.getIpAddress(), e.getMessage());
            }
        }

        log.info("Device discovery cycle complete: {}/{} devices reachable",
                updatedDevices.size(), monitoredDevices.size());
        return updatedDevices;
    }

    /**
     * Gets the current health status of a specific device.
     *
     * @param deviceId the device UUID
     * @return the device with current status
     */
    @Transactional(readOnly = true)
    public Optional<NetworkDevice> getDeviceStatus(UUID deviceId) {
        return deviceRepository.findById(deviceId);
    }

    /**
     * Gets the status of a device by IP address.
     *
     * @param ipAddress the management IP address
     * @return the device, if found
     */
    @Transactional(readOnly = true)
    public Optional<NetworkDevice> getDeviceByIp(String ipAddress) {
        return deviceRepository.findByIpAddress(ipAddress);
    }

    /**
     * Updates device health metrics from an SNMP poll response.
     *
     * @param deviceId        the device UUID
     * @param cpuUtilization  CPU percentage
     * @param memUtilization  memory percentage
     * @param activeSessions  current active session count
     * @return the updated device
     */
    @Transactional
    public NetworkDevice updateDeviceHealth(UUID deviceId, double cpuUtilization,
                                            double memUtilization, int activeSessions) {
        NetworkDevice device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new NoSuchElementException("Device not found: " + deviceId));

        device.setCpuUtilization(cpuUtilization);
        device.setMemoryUtilization(memUtilization);
        device.setActiveSessions(activeSessions);
        device.setOnline(true);
        device.setLastPolled(Instant.now());

        if (device.isNearCapacity()) {
            log.warn("Device {} ({}) approaching session capacity: {}/{}",
                    device.getDisplayName(), device.getIpAddress(),
                    activeSessions, device.getMaxSessions());
        }

        return deviceRepository.save(device);
    }

    /**
     * Returns all devices that have not been successfully polled
     * within the specified staleness threshold.
     *
     * @return list of stale/unreachable devices
     */
    @Transactional(readOnly = true)
    public List<NetworkDevice> getStaleDevices() {
        Instant cutoff = Instant.now().minus(5, ChronoUnit.MINUTES);
        return deviceRepository.findDevicesDueForPoll(cutoff);
    }

    /**
     * Simulates an SNMP poll operation. In production, this would use
     * SNMP4J to perform GET/WALK operations against the device.
     *
     * @param device the device to poll
     */
    private void pollDevice(NetworkDevice device) {
        // Simulate SNMP response with realistic metrics
        ThreadLocalRandom rng = ThreadLocalRandom.current();

        device.setCpuUtilization(rng.nextDouble(5.0, 75.0));
        device.setMemoryUtilization(rng.nextDouble(30.0, 85.0));

        if (device.getMaxSessions() != null && device.getMaxSessions() > 0) {
            int maxLoad = (int) (device.getMaxSessions() * 0.7);
            device.setActiveSessions(rng.nextInt(0, Math.max(1, maxLoad)));
        }

        // Simulate uptime increment (hundredths of seconds)
        long currentUptime = device.getSysUpTime() != null ? device.getSysUpTime() : 0;
        device.setSysUpTime(currentUptime + rng.nextLong(30000, 60000));
    }
}
