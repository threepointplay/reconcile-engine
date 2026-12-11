package io.reconcile.workspace.processing;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.reconcile.workspace.processing.ProcessingContract.Input;
import io.reconcile.workspace.processing.ProcessingContract.Received;
import io.reconcile.workspace.processing.ProcessingContract.Request;
import io.reconcile.workspace.processing.ProcessingContract.Result;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ResultValidatorTest {

    @Test
    void rejectsAResultForDifferentInputsEvenWhenJobIdentifiersMatch() {
        var input = new Input("submitted", new byte[] {1});
        var request = new Request(1, UUID.randomUUID(), UUID.randomUUID(), 7, false, input, input);
        var result =
                new Result(
                        1,
                        request.runId(),
                        request.jobId(),
                        "different",
                        input.sha256(),
                        7,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        assertThatThrownBy(
                        () ->
                                new ResultValidator(new ObjectMapper())
                                        .validate(request, new Received(result, "digest")))
                .isInstanceOf(ProcessingException.class)
                .hasMessageContaining("invalid result");
    }

    @Test
    void rejectsMissingTablesAndIncompleteSummary() {
        var input = new Input("submitted", new byte[] {1});
        var request = new Request(1, UUID.randomUUID(), UUID.randomUUID(), 7, false, input, input);
        var result =
                new Result(
                        1,
                        request.runId(),
                        request.jobId(),
                        input.sha256(),
                        input.sha256(),
                        7,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        assertThatThrownBy(
                        () ->
                                new ResultValidator(new ObjectMapper())
                                        .validate(request, new Received(result, "digest")))
                .isInstanceOf(ProcessingException.class)
                .hasMessageContaining("invalid result");
    }
}
