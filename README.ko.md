# Hantolly (한톨리)

> 원가를 빼면 마진이 보인다. 쓴 만큼 정확히 청구한다.

[English](README.md) | 한국어

**Hantolly(한톨리)** 는 "한 톨도 빠짐없이"의 한톨에 영어 tally(셈, 집계)를 겹친 이름입니다. 복식부기 크레딧 원장 및 사용량 계측 오픈소스 엔진입니다.

**현재 상태: Phase 1(원장 코어 및 정합성 증명) 개발 진행 중.**

## 모듈 구성

| 모듈 | 라이선스 | 역할 |
| --- | --- | --- |
| `hantolly-core` | AGPL-3.0 | 의존성 없는 공용 값 타입(`LedgerAmount` 백만분의 1 단위 수량, `UuidV7`) |
| `hantolly-schema` | AGPL-3.0 | Flyway 마이그레이션과, PostgreSQL 컨테이너에 적용해 생성한 jOOQ 클래스 |
| `hantolly-ledger` | AGPL-3.0 | 단위 중립 복식부기 원장, 로트 FIFO, 예약·확정·해제, 지연 만료, 환불, 미수 상환 |
| `hantolly-metering` | AGPL-3.0 | 사용량 계측, `READ COMMITTED` 멱등 처리기, 가격 규칙 3종, 3단계 USD 원가 계산, 마진 조회. 원장에 의존하지 않는다 |
| `hantolly-api` | AGPL-3.0 | Spring Boot 4 REST 서버, Flyway 마이그레이션, 만료·아웃박스 워커 |
| `hantolly-proof` | AGPL-3.0 | SQL 불변식 검사기(`I1`~`I9`) 및 장애 주입 하니스(`S1`~`S8`) |
| `hantolly-api-model` | Apache-2.0 | 공용 REST DTO, 엄격한 소수점 금액 파서, 표준 에러 코드 |
| `hantolly-sdk` | Apache-2.0 | 기능별 `ALLOW`/`BLOCK` 장애 대응 및 오프라인 차감 큐를 포함한 Kotlin 클라이언트 |

## 빌드 및 검증

```bash
./gradlew check
```

## 라이선스

- 서버, 원장, 계측, 정합성 증명: `AGPL-3.0-only`
- SDK, API 모델: `Apache-2.0`

자세한 내용은 [`LICENSING.md`](LICENSING.md)를 참고하세요.
