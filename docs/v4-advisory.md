# V4 advisory ranking and evaluation

In **Review**, expand **Ask Clerklet** on an open saved suggestion. Read the disclosure, then choose **Ask Clerklet**. Opening the panel checks only whether suggestions are off, simulated or live. A stale demo request is refused if the mode has changed. A fresh suggestion without a saved proposal can be reviewed manually. Run matching in review-only mode to save eligible proposals. Payments left unapplied are excluded from ranking while that decision is current. The application derives candidate evidence before contacting a provider, validates that each group still fits the available balances, and supplies case-local aliases and structured features. The provider can rank existing proposals or abstain. Angular shows the recommendation and its mode. The operator still verifies remittance, previews the current balances and records a reason to post a settlement.

In the standalone Windows build use **Menu → Settings → Set up Ask Clerklet**. Choose Off, offline simulation or AI when requested. Windows protects the saved settings for the current user. Off removes the saved key. The launcher sends settings to its processor through a private pipe. The separate V3 checkbox can authorize sending descriptions, customer names and purchase orders, including retries. Configuration alone never tests a provider. The environment settings below still apply to Docker and native development.

## Configuration and data

| Setting | Behavior |
| --- | --- |
| `RECONCILE_V4_AI_MODE=off` | Default. Manual review and deterministic reconciliation remain available. |
| `RECONCILE_V4_AI_MODE=mock` | Runs a deterministic rule-based provider offline. The workspace marks the result as **Offline demo**. |
| `RECONCILE_V4_AI_MODE=live` | Uses the existing Chat Completions adapter with `RECONCILE_AI_ENDPOINT`, `RECONCILE_AI_MODEL` and, for hosted inference, `RECONCILE_AI_API_KEY`. |

The processor receives a case-local proposal alias, an evidence code, the allocation edge count and the maximum number of days from invoice to payment. Source files, record identifiers, customer IDs, currency, amounts, calendar dates and audit reasons stay inside the workspace. A live endpoint sees the configured model request, these features and the static prompt. Credentials belong in backend-side environment settings. External inference requires explicitly selecting live mode and requesting ranking for a case. V3 review remains available on its original screen with its own data policy. [V3 data policy](llm-evaluation.md)

The provider returns a bounded JSON structure with ranked aliases and/or an abstention. The validator rejects unknown or duplicate aliases, mismatched evidence, malformed JSON, unsupported fields and contradictory outputs. A second capability check in Java verifies that each cited proposal still qualifies, and a subsequent commit goes through the normal financial controls. Provider errors, malformed responses, unavailable credentials and timeouts leave the original proposal list available. The V4 processor caps the provider's configured network timeout at 17 seconds. Java bounds the internal service request and response.

## Evaluation

The [evaluation corpus](../examples/evaluation/v4-advisory.json) includes 14 labelled synthetic cases covering supported, unsupported and ambiguous associations. Prompt instructions use a separate evidence rubric. The evaluation examples are absent from the prompt. Invalid response, provider failure and privacy-boundary cases are exercised separately in [advisory tests](../tests/test_group_advice.py).

```sh
python scripts/benchmark_group_advice.py
# After authorizing the configured provider, run the same synthetic cases through it.
python scripts/benchmark_group_advice.py --live
```

Metrics use the first ranked proposal. Precision is correct recommendations divided by all recommendations. Recall is correct recommendations divided by labelled associations. The incorrect rate divides wrong recommendations by all cases. The script reports explicit abstentions and provider failures separately, and reports latency and token usage when the provider supplies them. The sample measures behavior on the supplied synthetic cases. Accuracy on operator data remains unmeasured.

The earlier local Ollama and `llama3:latest` run made zero recommendations and produced 11 schema-valid abstentions from 12 provider calls. One call failed validation or transport, and two additional corpus cases had no eligible proposals. The adapter reported 1,748 input and 252 output tokens and a 6.936-second median latency. A separate end-to-end live request through Java and the Python processor returned a structured abstention in 13.058 seconds with 164 input and 20 output tokens.

[Offline and live results](../README.md#measured-results) · [Ranking and validation](../src/reconcile_engine/group_advice.py) · [Provider adapter](../src/reconcile_engine/ai_provider.py) · [Java advisory boundary](../backend/src/main/java/io/reconcile/workspace/finance/ProposalAdvice.java)
