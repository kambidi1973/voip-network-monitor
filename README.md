# VoIP Network Monitor

[![Java 17](https://img.shields.io/badge/Java-17-orange.svg)](https://openjdk.org/)
[![Spring Boot 3.x](https://img.shields.io/badge/Spring%20Boot-3.2-green.svg)](https://spring.io/projects/spring-boot)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

Enterprise-grade real-time VoIP network monitoring and analytics platform. Provides comprehensive visibility into SIP call quality, trunk utilization, device health, and network performance across VoIP infrastructure.

## Architecture

```
┌──────────────────────────────────────────────────────────────┐
│                    REST API / WebSocket                        │
├──────────┬───────────┬────────────┬───────────┬──────────────┤
│Dashboard │ Call Mgmt │   Alerts   │  Devices  │   Reports    │
├──────────┴───────────┴────────────┴───────────┴──────────────┤
│                    Service Layer                              │
│  ┌──────────────┐ ┌──────────────┐ ┌───────────────────────┐ │
│  │Call Monitor   │ │QoS Analysis  │ │ Trunk Utilization     │ │
│  │Service        │ │Service       │ │ Service               │ │
│  └──────────────┘ └──────────────┘ └───────────────────────┘ │
│  ┌──────────────┐ ┌──────────────┐ ┌───────────────────────┐ │
│  │Alert Service  │ │SIP Health    │ │ Device Discovery      │ │
│  │               │ │Check Service │ │ Service               │ │
│  └──────────────┘ └──────────────┘ └───────────────────────┘ │
├──────────────────────────────────────────────────────────────┤
│                    Analytics Engine                           │
│  MOS Calculator │ Jitter Analyzer │ Packet Loss │ Trends     │
├──────────────────────────────────────────────────────────────┤
│                    PostgreSQL / H2                            │
└──────────────────────────────────────────────────────────────┘
```

## Features

- **Real-time Call Monitoring** — Track active SIP sessions, call states, registration status
- **QoS Analytics** — MOS score calculation using ITU-T G.107 E-model, R-factor, jitter analysis
- **Device Discovery** — SNMP-based network device health monitoring
- **Alerting Engine** — Configurable thresholds for MOS degradation, packet loss, SBC overload
- **Trunk Utilization** — Real-time trunk capacity monitoring with Erlang calculations
- **SIP Health Checks** — OPTIONS ping monitoring for SIP endpoints and SBCs
- **WebSocket Dashboard** — Live metrics streaming via WebSocket
- **Reporting** — Historical reports, peak hour analysis, capacity planning data

## MOS Calculation (ITU-T G.107)

```
R = R0 - Is - Id - Ie_eff + A
MOS = 1 + 0.035*R + R*(R-60)*(100-R)*7e-6
```

| Quality Grade | MOS Range | R-Factor |
|--------------|-----------|----------|
| Excellent    | 4.0 - 4.5 | 80 - 100 |
| Good         | 3.6 - 4.0 | 70 - 80  |
| Fair         | 3.1 - 3.6 | 60 - 70  |
| Poor         | 2.6 - 3.1 | 50 - 60  |
| Bad          | 1.0 - 2.6 | < 50     |

## API Endpoints

| Method | Endpoint | Description |
|--------|----------|-------------|
| GET | `/api/dashboard/summary` | Dashboard overview |
| GET | `/api/dashboard/active-calls` | Active call list |
| GET | `/api/calls` | Call record history |
| GET | `/api/calls/{id}` | Call details |
| GET | `/api/alerts` | Active alerts |
| PUT | `/api/alerts/{id}/acknowledge` | Acknowledge alert |
| GET | `/api/devices` | Network devices |
| GET | `/api/reports/daily` | Daily report |
| GET | `/api/reports/peak-hours` | Peak hour analysis |

## Quick Start

```bash
# With Docker Compose
docker-compose -f docker/docker-compose.yml up -d

# Or build from source
mvn clean package -DskipTests
java -jar target/voip-network-monitor.jar
```

## Technology Stack

- **Java 17** with Spring Boot 3.2
- **Spring WebSocket** for real-time metrics
- **Spring Data JPA** with PostgreSQL / H2
- **Spring Security** for API authentication
- **Docker** and **Kubernetes** deployment
- **Maven** build system
- **JUnit 5** and **Mockito** for testing

## License

MIT License — see [LICENSE](LICENSE) for details.
