# Architecture Overview (Phase 1 Foundation)

This document records the baseline architectural structure established in Phase 1.

## Scope of Phase 1

Phase 1 defines only the repository layout, Maven multi-module reactor, dependency management properties, base Java package roots, and environment templates. Service implementations, database schemas, messaging contracts, gateway routes, Docker definitions, and the Angular application will be designed and implemented in subsequent phases.

## Planned Service Boundaries

| Module | Base Package | Planned Responsibility |
| :--- | :--- | :--- |
| `backend/gateway-service` | `com.ecommerce.gateway` | Edge routing, request filtering, and API gateway |
| `backend/user-service` | `com.ecommerce.user` | User accounts, authentication, and authorization |
| `backend/catalog-service` | `com.ecommerce.catalog` | Product catalog and category management |
| `backend/inventory-service` | `com.ecommerce.inventory` | Stock tracking and inventory reservations |
| `backend/order-service` | `com.ecommerce.order` | Order placement and lifecycle orchestration |
| `backend/payment-service` | `com.ecommerce.payment` | Payment processing and transaction events |
| `backend/notification-service` | `com.ecommerce.notification` | Asynchronous customer notifications |

## Maven Dependency Strategy

- The backend parent [`backend/pom.xml`](../backend/pom.xml) (`com.ecommerce:ecommerce-application:1.0.0`) inherits from `org.springframework.boot:spring-boot-starter-parent:3.2.5`.
- `org.springframework.cloud:spring-cloud-dependencies:2023.0.1` is imported in `<dependencyManagement>`.
- Version properties are centralized for `spring-cloud.version` (`2023.0.1`), `spring-kafka.version` (`3.1.4`), `jjwt.version` (`0.12.5`), and `mapstruct.version` (`1.5.5.Final`).
- Child POMs do not declare runtime starters prematurely; dependencies will be added per module according to each service's responsibilities.
