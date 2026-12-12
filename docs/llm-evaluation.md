# LLM-assisted exception review and evaluation

Optional LLM-assisted review ranks eligible invoices for a human investigating a missing-reference payment. It runs after the SQL integrity checks and uses the same candidate list as `review_candidates.csv`. The Python `ReviewProvider` protocol separates the analysis from a Chat Completions-compatible adapter built on `urllib`. The adapter sends a strict JSON Schema and captures provider-reported model and token usage when available. The review pipeline constructs the prompt, screens evidence for instruction-like text, validates each response against local evidence, and records rankings or abstentions. Provider failure leaves deterministic reconciliation available. [Provider abstraction and adapter](../src/reconcile_engine/ai_provider.py) · [Prompt, evidence validation, and advisory records](../src/reconcile_engine/ai_review.py)

The measurements below come from successful historical standalone experiments with Ollama and Llama 3. The V3 workspace verified AI-disabled and provider-unavailable operation. Successful live structured inference in V3 remains unverified. [V3 verification](v3-development.md#recorded-verification)

## Integration boundaries

| Existing boundary | LLM integration |
| --- | --- |
| `ingestion.py` stores all supplied fields in each `SourceRow.raw_record`. Payment descriptions are optional. Invoice descriptions, customer names, and purchase orders can already be supplied as extra headers. | Read `description`, `customer_name`, and `purchase_order` from either CSV. All are optional. |
| `candidates.sql` limits review to accepted payments with a missing reference and accepted, unmatched invoices with exact amount and currency, within the date window and with the same customer ID when supplied. | Use the existing candidates by source file, line, and ID. Rank only this set. Missing-reference payments with zero candidates receive a local abstention. |
| `audit.sql` and `checks.sql` define exception categories and verify row coverage, controls, outcome exclusivity, and invoice balances. `ReconciliationResult` holds the six authoritative tables. | Reconcile and verify first, analyze read-only candidate cases, then pass a separate advisory table to reporting. |
| `reporting.py` stages and publishes six CSVs and a standalone HTML report. | With `--ai-review`, publish `ai_review.csv` and a linked HTML section in the same report transaction. The six existing CSVs keep their original schemas and values. |

The additional CSV has a row for each ranked invoice or a status row for each abstained, unavailable, or skipped payment. It includes payment and invoice source lines, eligible count, rank, selected source excerpts, and differences in dates and supplied metadata. It records the prompt version and, for attempted calls, the configured model, served model when returned, latency, and token counts when reported. Request metrics appear once per payment. An apostrophe protects text with a leading spreadsheet formula prefix. A later deterministic run removes a previously linked companion CSV from that output directory as part of publishing.

## Run a standalone synthetic demonstration

From the repository root, run the offline benchmark to create a synthetic batch with comparable metadata, then configure a local chat endpoint with a model already available on the server. Use the [standalone CLI setup](../README.md#standalone-cli) to prepare the environment.

```powershell
python scripts/benchmark_ai_review.py --dataset-dir reports/ai-synthetic
$env:RECONCILE_AI_ENDPOINT = "http://127.0.0.1:11434/v1/chat/completions"
$env:RECONCILE_AI_MODEL = "llama3:latest"
$env:RECONCILE_AI_TIMEOUT = "75"
reconcile run --invoices reports/ai-synthetic/invoices.csv --payments reports/ai-synthetic/payments.csv --output reports/ai-demo --ai-review
```

The bundled adapter uses Chat Completions with strict JSON Schema and accepts a compatible endpoint and model. A hosted HTTPS endpoint requires `RECONCILE_AI_API_KEY`. Loopback endpoints can run without a key. The `ReviewProvider` protocol also supports other adapters in Python. Omit `--ai-review` for the original, offline workflow. [Chat Completions structured output](https://developers.openai.com/api/docs/guides/structured-outputs?api-mode=chat) · [Ollama API compatibility](https://docs.ollama.com/api/openai-compatibility)

## Evidence and failure handling

- The provider receives case-local candidate aliases, relative date distances, and up to 200 characters from each allowlisted field. Dedicated fields for source paths, record IDs, exact dates, amounts, and currencies stay local. Text normalization removes control characters and masks common email, URL, and long digit patterns. Allowed text can still include customer names, purchase order codes, identifiers, and other sensitive details embedded in free text. Treat the resulting advisory CSV and HTML as sensitive artifacts.
- The prompt treats field values as untrusted. A local check abstains on overt commands to override rules or select a candidate alias. The provider has no tools. Each response is checked locally for exact shape, allowed outcome, unique eligible IDs, and a source-backed evidence reference that belongs to each ranked invoice. The engine supplies the quotes and discrepancy text from the local record. The text check is heuristic. An evidence reference establishes provenance. Human review assesses relevance and evaluates the recommendation.
- Cases with empty, oversized, or indistinguishable candidate sets, or missing comparable text, can abstain before a request. The standalone CLI defaults to 25 requests per run and accepts `--ai-max-requests`. Case processing is serial, in payment source order. A set larger than eight candidates receives an abstention.
- Requests use HTTPS for remote providers, block redirects, and use a bounded response size and an I/O timeout of 15 seconds by default. Refusals, malformed or incomplete responses, and HTTP and network failures are recorded as unavailable. Failed responses produce no recommendations. The CLI still publishes the deterministic reports and succeeds if reconciliation and report publication succeed. There are no automatic retries.

## Synthetic benchmark method

The [benchmark script](../scripts/benchmark_ai_review.py) writes the inputs and independent labels to a temporary directory. Use `--dataset-dir` to keep them in a new directory. The 18 cases include purchase orders, customer aliases and typos, paraphrases, negation, conflicting and identical evidence, an injection attempt, and eligibility limits. The batch has 12 labelled matches. The deterministic candidate list contains 10 of those 12. The date and currency filters each exclude one.

- **Deterministic unique** recommends the sole eligible invoice for scoring purposes. The real engine keeps those candidates unconfirmed.
- **Fuzzy text** uses the strongest pairwise character similarity with a 0.63 minimum and 0.08 lead over the runner-up.
- **Embedding similarity** uses cosine similarity on character trigram vectors offline, with a 0.30 minimum and 0.08 lead. `--embedding-model` selects an embeddings API with a 0.55 minimum and 0.03 lead.
- **LLM ranking** uses the same provider, validator, and abstention path as the CLI. Scoring uses the top recommendation.

Decision accuracy counts correct recommendations and correct abstentions across all cases. Precision measures correct recommendations divided by recommendations. Recall measures correct recommendations divided by the 12 labelled matches. False recommendations include a wrong invoice on a labelled match and any recommendation on a case labelled for abstention. Unavailable cases appear separately and receive no credit. Latency measures per-case ranking after deterministic reconciliation and candidate construction. Optional prices are USD per million input or output tokens. Missing usage or prices appear as unknown for paid requests.

```powershell
python scripts/benchmark_ai_review.py --details
python scripts/benchmark_ai_review.py --llm --llm-input-price 0 --llm-output-price 0 --embedding-model llama3:latest --embedding-price 0 --embedding-timeout 75 --details
```

The embedding API defaults to the local Ollama `/v1/embeddings` endpoint. For another compatible server, pass `--embedding-endpoint` and set `RECONCILE_EMBEDDING_API_KEY` when credentials are required.

## Historical measured benchmark results

One local run used Python 3.12.16, Ollama 0.17.1, and `llama3:latest` (model ID `365c0bd3c000`) on Windows with a GTX 1650. The offline trigram row is from a separate run on the same synthetic cases. Latencies include local ranking and API time after deterministic reconciliation.

| Method | Decision accuracy | Precision | Recall | Abstention | Unavailable | False recommendations | Median / p95 latency (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Deterministic unique | 33.3% | 33.3% | 8.3% | 83.3% | 0 | 2 | 0.00 / 0.00 |
| Fuzzy text | 44.4% | 75.0% | 25.0% | 77.8% | 0 | 1 | 0.35 / 1.54 |
| Character trigram vectors | 55.6% | 66.7% | 50.0% | 50.0% | 0 | 3 | 0.31 / 2.87 |
| Dense vectors from Llama 3 | 44.4% | 50.0% | 33.3% | 55.6% | 0 | 4 | 2,606.31 / 4,423.37 |
| LLM ranking with Llama 3 | **61.1%** | 66.7% | **66.7%** | 27.8% | 1 | 4 | 9,945.68 / 22,256.99 |

Dense embeddings used 16 requests and 394 input tokens. LLM ranking used 13 requests, 6,308 input tokens, and 486 output tokens. Local inference incurred $0 in API fees. These figures exclude compute and electricity costs.

LLM ranking recovered eight of the 12 labelled matches, including the three paraphrased purposes and the case with a voided purchase order. The local instruction check withheld the explicit injection case before transmission. The model recommended four wrong invoices across conflicting or weak evidence, unrelated text, and a date-gated case. The output validator rejected one response. Candidate eligibility and the review cap excluded three labelled invoices from ranking.

The small corpus informed the prompt and instruction screening. Production evaluation would require a larger held-out corpus, a dedicated embedding model, target-provider measurements, and an assessment of evidence quality and provider data retention. The experiment evaluated single-payment missing-reference review. Competing payments, settlement decisions, and calibrated confidence were outside the evaluation scope.

## Workspace configuration

The V3 processor caps provider calls at five per run and limits each provider timeout to 20 seconds. Compose exposes the same provider settings through the processor environment. To enable review, configure a compatible endpoint and model and select **Request AI recommendations** in the import form. [Compose and provider settings](v3-development.md#compose) · [Processor integration](../src/reconcile_engine/processor.py)
