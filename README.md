# E-Commerce Microservices Application

Enterprise-style Maven multi-module e-commerce platform built on Java 17, Spring Boot, Spring Cloud, Kafka, MySQL, and Angular.

> **Current Status:** Phase 1 — Project Foundation & Scaffolding completed. No service business logic, REST endpoints, entities, Kafka handlers, Docker containers, or Angular UI have been implemented yet.

## Pinned Technology Stack

### Backend
- **Java:** 17 (`Eclipse Temurin JDK/JRE 17` target)
- **Spring Boot:** `3.2.5`
- **Spring Cloud:** `2023.0.1`
- **Spring Kafka:** `3.1.4`
- **JJWT:** `0.12.5`
- **MapStruct:** `1.5.5.Final`
- **Build Tool:** Apache Maven (project version `1.0.0`)

### Frontend (Reserved)
- **Angular Core:** `17.3.12`
- **Angular CLI:** `17.3.17`
- **TypeScript:** `5.4.5`
- **RxJS:** `7.8.2`
- **Zone.js:** `0.14.10`

### Database & Infrastructure (Planned)
- **MySQL:** `8.0`
- **Confluent Kafka:** `7.5.0`
- **Confluent ZooKeeper:** `7.5.0`
- **Docker Compose Format:** `3.8`

## Project Structure

```text
ecommerceApplication/
├── backend/
│   ├── pom.xml                  # Backend Maven parent POM
│   ├── user-service/            # com.ecommerce.user
│   ├── catalog-service/         # com.ecommerce.catalog
│   ├── inventory-service/       # com.ecommerce.inventory
│   ├── order-service/           # com.ecommerce.order
│   ├── payment-service/         # com.ecommerce.payment
│   ├── notification-service/    # com.ecommerce.notification
│   └── gateway-service/         # com.ecommerce.gateway
├── frontend/                    # Reserved for Angular 17.3.12 application
├── infrastructure/
│   ├── database/                # Database schemas & scripts (planned)
│   ├── docker/                  # Container definitions (planned)
│   └── monitoring/              # Observability configuration (planned)
├── tests/                       # Cross-service integration/E2E tests (planned)
├── docs/                        # Architecture & project documentation
├── .github/
│   └── workflows/               # CI/CD pipelines (planned)
├── .env.example                 # Placeholder environment variables
├── .gitignore                   # Root ignore rules
└── README.md
```

## Tooling Compatibility Notes

- **Maven:** Requires Maven `3.6.3+` (Maven `3.9.x` recommended) for Spring Boot `3.2.5`.
- **Java:** Target bytecode and compilation release are pinned to Java `17`.
- **Node.js (for upcoming Frontend phase):** Angular `17.3.x` officially supports Node.js `^18.13.0 || ^20.9.0`.

## Environment Setup

1. Copy `.env.example` to `.env` before running local services in future phases.
2. Replace all placeholder credentials in `.env` with local development values (`.env` is git-ignored).
3. Validate the Maven reactor from the `backend` directory once Maven is installed:
   ```bash
   cd backend
   mvn validate
   ```
