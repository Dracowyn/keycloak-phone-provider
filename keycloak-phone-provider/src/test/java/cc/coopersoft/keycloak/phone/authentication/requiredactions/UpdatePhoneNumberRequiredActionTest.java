package cc.coopersoft.keycloak.phone.authentication.requiredactions;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure logic tests for {@link UpdatePhoneNumberRequiredAction#isSubmissionAllowed}.
 */
class UpdatePhoneNumberRequiredActionTest {

    @Test
    @DisplayName("现值有号码且未提交号码时放行")
    void isSubmissionAllowed_currentNumberAndNotSubmitted_returnsTrue() {
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed(null, "+8613800138000")).isTrue();
    }

    @Test
    @DisplayName("提交号码与现值相等（含首尾空白）时放行")
    void isSubmissionAllowed_sameNumberAfterTrim_returnsTrue() {
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("+8613800138000", "+8613800138000"))
                .isTrue();
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("  +8613800138000  ", " +8613800138000 "))
                .isTrue();
    }

    @Test
    @DisplayName("现值为空时未提交、提交空串或任意号码都拒绝")
    void isSubmissionAllowed_blankCurrentNumber_returnsFalse() {
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed(null, null)).isFalse();
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("", "")).isFalse();
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("   ", null)).isFalse();
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("+8613800138000", "")).isFalse();
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("+8613800138000", "  ")).isFalse();
    }

    @Test
    @DisplayName("提交号码不同或试图清空号码时拒绝")
    void isSubmissionAllowed_differentOrCleared_returnsFalse() {
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("+8613800138001", "+8613800138000"))
                .isFalse();
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("", "+8613800138000")).isFalse();
        assertThat(UpdatePhoneNumberRequiredAction.isSubmissionAllowed("   ", "+8613800138000")).isFalse();
    }
}
