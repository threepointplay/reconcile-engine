package io.reconcile.workspace.processing;

import io.reconcile.workspace.processing.ProcessingContract.Failure;

/** A sanitized processing failure and its retry classification. */
public class ProcessingException extends RuntimeException {

    private final Failure failure;

    public ProcessingException(String code, String message, boolean retryable) {
        super(message);
        this.failure = new Failure(code, message, retryable);
    }

    public Failure failure() {
        return failure;
    }

    static ProcessingException invalidResult() {
        return new ProcessingException(
                "INVALID_RESULT", "The processor returned an invalid result.", false);
    }
}
