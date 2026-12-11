package io.reconcile.workspace.review;

import static io.reconcile.workspace.api.ApiModels.ReviewAction.*;
import static io.reconcile.workspace.api.ApiModels.ReviewState.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.ReviewCommand;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReviewServiceTest {

    @Test
    void confirmationClosesTheReviewAndCanBeReopened() {
        assertThat(ReviewService.transition(OPEN, CONFIRM_ASSOCIATION, false)).isEqualTo(REVIEWED);
        assertThat(ReviewService.transition(REVIEWED, REOPEN, false)).isEqualTo(OPEN);
        assertThatThrownBy(() -> ReviewService.transition(REVIEWED, REJECT_CANDIDATE, false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Reopen");
    }

    @Test
    void aCommittedAllocationAcceptsNotesAndBlocksReopening() {
        assertThat(ReviewService.transition(REVIEWED, NOTE, true)).isEqualTo(REVIEWED);
        assertThatThrownBy(() -> ReviewService.transition(REVIEWED, REOPEN, true))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("allocation");
    }

    @Test
    void candidateActionsRequireOneExplicitInvoice() {
        var missing =
                new ReviewCommand(
                        UUID.randomUUID(), APPLY_EXACT_MATCH, 0, "reviewer", "Reason", null);
        var unexpected = new ReviewCommand(UUID.randomUUID(), NOTE, 0, "reviewer", "Reason", 2L);

        assertThatThrownBy(() -> ReviewService.validateCommand(missing))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> ReviewService.validateCommand(unexpected))
                .isInstanceOf(ApiException.class);
    }
}
