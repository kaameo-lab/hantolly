# LiteLLM 예산 초과 측정

LiteLLM 가상 키의 `max_budget`이 동시 요청과 다중 노드에서 얼마나 초과되는지 잰 기록이다.

- 측정일: 2026-11-27
- LiteLLM: `docker.litellm.ai/berriai/litellm:main-stable` (litellm 1.111.0, 이미지 빌드 2026-11-25)
- 모델: 로컬 Ollama `qwen3.5:4b`. `config.yaml`에서 가짜 단가(입력 $10/1M, 출력 $100/1M)를 붙였다.
- 요청: `max_tokens` 64, 매번 64토큰을 다 쓴다. 요청 1건 ≈ $0.0066.
- 예산: 실행마다 `max_budget` $0.05짜리 키를 새로 만든다. 예산 안에는 7건($0.0462)이 들어가고, 8번째 요청이 예산을 넘긴다.

## 방법

`run.py`가 워커 W개를 동시에 출발시켜, 각 워커가 예산 거절을 받을 때까지 요청을 보낸다.
- **실제 비용:** 성공 응답의 `usage`로 클라이언트가 직접 계산한다.
- **LiteLLM 기록:** `/key/info`의 `spend`를 읽는다.
- **프로바이더 쪽 처리 수:** Ollama 서버 로그(`~/.ollama/logs/server.log`)에서 `/api/chat` 줄을 센다.

## 결과

| 구성 | 워커 | 성공 | 예산 초과 | 거절 | Ollama가 처리한 요청 |
| --- | --- | --- | --- | --- | --- |
| 노드 1개 | 1, 2, 5, 10, 20, 50 | 모두 8 | 모두 +5.6% | 워커 수와 같음 | 모두 8 |
| 노드 2개, Redis 없음 | 2, 10, 20, 50 | 모두 16 | 모두 **+111%** | 워커 수와 같음 | — |
| 노드 2개, Redis 있음 | 2, 10, 20, 50 | 모두 8 | 모두 +5.6% | 워커 수와 같음 | — |

- 원본 결과: `results-single.jsonl`, `results-two-nodes.jsonl`, `results-two-nodes-redis.jsonl`
- **지출 기록:** LiteLLM 기록은 모든 실행에서 결국 실제 비용과 정확히 같았다. 끝난 지 15초 안에 읽었을 때는 요청 1~2건 분량이 덜 잡혀 있었다. 기록이 빠진 게 아니라 DB에 쓰기까지 지연이 있었던 것이다.

## 해석

LiteLLM은 기본값으로 **요청 전에 예산을 예약**한다. 소스는 `litellm/proxy/spend_tracking/budget_reservation.py`다.
- **예약 금액:** 입력 토큰 수와 `max_tokens`로 최대 비용을 추정한다. `max_tokens`가 없으면 16,384토큰을 기본값으로 쓰고, 모델의 최대 출력 토큰 수로 상한을 둔다.
- **처리 순서:** 원자적으로 예약하고, 응답 후 실제 비용으로 확정하고, 실패하거나 연결이 끊기면 해제한다.
- **끄는 법:** `disable_budget_reservation`으로 끌 수 있다.

그래서 측정에서는 이렇게 나왔다.
- **동시 요청은 초과를 키우지 않는다.** 워커 50개에서도 프로바이더로 나간 요청은 8건이고, 나머지는 프로바이더에 닿기 전에 거절됐다.
- **남는 초과는 요청 1건분(+5.6%)이다.** "예약 전 카운터가 예산 미만이면 통과"하는 방식이라 마지막 1건이 예산을 넘긴다.
- **노드 여러 개에 Redis가 없으면 노드마다 카운터를 따로 둔다.** 그래서 초과가 대략 노드 수 × 예산이 된다. `REDIS_HOST`를 주면 카운터를 공유해서 노드 1개와 같아진다.

## 재현

```bash
docker compose up -d                                   # 노드 1개
python3 run.py --workers 1 2 5 10 20 50
docker compose --profile multi up -d                   # 노드 2개, Redis 없음
python3 run.py --bases http://localhost:4000,http://localhost:4001 --workers 2 10 20 50 --flush-wait 30
docker compose -f docker-compose.yml -f docker-compose.redis.yml --profile multi up -d   # 노드 2개 + Redis
python3 run.py --bases http://localhost:4000,http://localhost:4001 --workers 2 10 20 50 --flush-wait 30
docker compose -f docker-compose.yml -f docker-compose.redis.yml --profile multi down -v # 정리
```

## 재지 않은 것

- **과잉 예약으로 인한 불필요한 거절:** `max_tokens`를 크게 잡거나 생략하고 실제 출력이 짧을 때 생긴다. 이번 측정은 `max_tokens`와 실제 출력이 같아서 이 효과가 없다.
- **스트리밍 요청**
- **팀 예산, 사용자 예산 등 키 외의 예산 단위**
