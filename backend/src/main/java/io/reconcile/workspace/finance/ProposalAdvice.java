package io.reconcile.workspace.finance;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.finance.FinanceModels.Balance;
import io.reconcile.workspace.finance.MatchingModels.Proposal;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
class ProposalAdvice {
    private final WorkspaceMatching matching;
    private final AllocationService allocations;
    private final CurrentWork work;
    private final RestClient client;
    private final ObjectMapper mapper;

    ProposalAdvice(
            WorkspaceMatching matching,
            AllocationService allocations,
            CurrentWork work,
            ObjectMapper mapper,
            RestClient.Builder builder,
            @Value("${reconcile.processor-url}") String processor) {
        this.matching = matching;
        this.allocations = allocations;
        this.work = work;
        this.mapper = mapper;
        var transport = new SimpleClientHttpRequestFactory();
        transport.setConnectTimeout(Duration.ofSeconds(2));
        transport.setReadTimeout(Duration.ofSeconds(20));
        this.client = builder.baseUrl(processor).requestFactory(transport).build();
    }

    record Mode(String mode) {}

    Mode mode() {
        try {
            Mode result = client.get().uri("/internal/v4/advice-mode").retrieve().body(Mode.class);
            if (result != null
                    && result.mode() != null
                    && Set.of("off", "mock", "live").contains(result.mode())) return result;
        } catch (RestClientException unavailable) {
            // The review itself is still usable without advice.
        }
        return new Mode("unavailable");
    }

    Advice suggest(UUID workspace, UUID exception, String expectedMode) {
        var item = matching.getException(workspace, exception);
        if (!item.reviewState().equals("OPEN")) return empty("abstained", "review_closed");
        // A saved group can contain payments that have since been left unapplied.
        var snapshot = work.read(workspace);
        long revision = snapshot.revision();
        Set<UUID> visible = visibleProposals(snapshot, exception);
        Map<UUID, Balance> records = new HashMap<>();
        item.related().forEach(record -> records.put(record.id(), record));
        Map<String, Proposal> eligible = new LinkedHashMap<>();
        List<Candidate> candidates = new ArrayList<>();
        for (Proposal proposal : item.proposals()) {
            if (proposal.decision() != null || !visible.contains(proposal.id())) continue;
            try {
                if (allocations.preview(workspace, proposal.lines()).revision() != revision)
                    return empty("abstained", "workspace_changed");
            } catch (ApiException error) {
                continue;
            }
            String alias = "P" + (eligible.size() + 1);
            String evidence = evidence(proposal.evidence());
            long lag =
                    proposal.lines().stream()
                            .mapToLong(
                                    line ->
                                            ChronoUnit.DAYS.between(
                                                    records.get(line.invoiceId()).date(),
                                                    records.get(line.paymentId()).date()))
                            .max()
                            .orElseThrow();
            eligible.put(alias, proposal);
            candidates.add(new Candidate(alias, evidence, proposal.lines().size(), lag));
        }
        if (eligible.isEmpty()) return empty("abstained", "no_eligible_proposals");
        try {
            ProviderAdvice result =
                    client.post()
                            .uri("/internal/v4/advice")
                            .header("X-Clerklet-Advice-Mode", expectedMode)
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(Map.of("candidates", candidates))
                            .exchange(
                                    (request, response) -> {
                                        if (response.getStatusCode().value() != 200) return null;
                                        byte[] body = response.getBody().readNBytes(8193);
                                        return body.length <= 8192
                                                ? mapper.readValue(body, ProviderAdvice.class)
                                                : null;
                                    });
            if (result == null) return empty("unavailable", "processor_unavailable");
            if (result.ranked() == null
                    || result.mode() == null
                    || !Set.of("mock", "live", "off").contains(result.mode())
                    || result.status() == null
                    || !Set.of("recommended", "abstained", "disabled", "unavailable")
                            .contains(result.status())
                    || result.ranked().size() > 3
                    || result.ranked().stream().distinct().count() != result.ranked().size()
                    || result.status().equals("recommended") == result.ranked().isEmpty()
                    || !eligible.keySet().containsAll(result.ranked())) {
                return empty("unavailable", "invalid_output");
            }
            Set<UUID> stillOpen = new java.util.HashSet<>();
            var current = matching.getException(workspace, exception);
            if (current.reviewState().equals("OPEN")) {
                current.proposals().stream()
                        .filter(proposal -> proposal.decision() == null)
                        .forEach(proposal -> stillOpen.add(proposal.id()));
            }
            var ranked = result.ranked().stream().map(alias -> eligible.get(alias).id()).toList();
            var latest = work.read(workspace);
            if (latest.revision() != revision
                    || !stillOpen.containsAll(ranked)
                    || !visibleProposals(latest, exception).equals(visible)) {
                return empty("abstained", "workspace_changed");
            }
            return new Advice(
                    result.mode(),
                    result.status(),
                    result.reason(),
                    ranked,
                    result.model(),
                    result.latencyMs(),
                    result.inputTokens(),
                    result.outputTokens());
        } catch (RestClientException | JacksonException error) {
            return empty("unavailable", "processor_unavailable");
        }
    }

    private static Set<UUID> visibleProposals(CurrentWork.Snapshot state, UUID exception) {
        return state.conditions().stream()
                .filter(
                        c ->
                                exception.equals(c.sourceExceptionId())
                                        && "OPEN".equals(c.reviewState()))
                .flatMap(c -> c.proposals().stream())
                .filter(p -> p.decision() == null)
                .map(Proposal::id)
                .collect(java.util.stream.Collectors.toSet());
    }

    private static String evidence(String evidence) {
        if (evidence.startsWith("Explicit")) return "REFERENCE";
        if (evidence.startsWith("Exact")) return "EXACT";
        if (evidence.startsWith("Equal")) return "GROUP";
        return "PARTIAL";
    }

    private static Advice empty(String status, String reason) {
        return new Advice("off", status, reason, List.of(), null, null, null, null);
    }

    record Advice(
            String mode,
            String status,
            String reason,
            List<UUID> ranked,
            String model,
            Long latencyMs,
            Long inputTokens,
            Long outputTokens) {}

    private record Candidate(String alias, String evidence, int edges, long maximumLagDays) {}

    private record ProviderAdvice(
            String mode,
            String status,
            String reason,
            List<String> ranked,
            String model,
            Long latencyMs,
            Long inputTokens,
            Long outputTokens) {}
}
