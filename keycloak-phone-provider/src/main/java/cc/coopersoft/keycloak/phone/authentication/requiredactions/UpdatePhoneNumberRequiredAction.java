package cc.coopersoft.keycloak.phone.authentication.requiredactions;

import cc.coopersoft.keycloak.phone.utils.PhoneConstants;
import org.keycloak.authentication.InitiatedActionSupport;
import org.keycloak.authentication.RequiredActionContext;
import org.keycloak.authentication.RequiredActionProvider;
import org.keycloak.events.EventBuilder;
import org.keycloak.events.EventType;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;

public class UpdatePhoneNumberRequiredAction implements RequiredActionProvider {

    public static final String PROVIDER_ID = "UPDATE_PHONE_NUMBER";

    @Override
    public InitiatedActionSupport initiatedActionSupport() {
        return InitiatedActionSupport.SUPPORTED;
    }

    @Override
    public void evaluateTriggers(RequiredActionContext context) {
    }

    @Override
    public void requiredActionChallenge(RequiredActionContext context) {
        Response challenge = context.form()
                .createResponse(UserModel.RequiredAction.UPDATE_PROFILE);
        context.challenge(challenge);
    }

    @Override
    public void processAction(RequiredActionContext context) {
        EventBuilder event = context.getEvent();
        event.event(EventType.UPDATE_PROFILE);
        MultivaluedMap<String, String> formData = context.getHttpRequest().getDecodedFormParameters();
        UserModel user = context.getUser();
        KeycloakSession session = context.getSession();
        RealmModel realm = context.getRealm();

        String newPhoneNumber = formData.getFirst(PhoneConstants.FIELD_PHONE_NUMBER);
        String oldPhoneNumber = user.getFirstAttribute(PhoneConstants.USER_ATTRIBUTE_FIELD_PHONE_NUMBER);

        if (!isSubmissionAllowed(newPhoneNumber, oldPhoneNumber)) {
            Response challenge = context.form()
                    .setError("User cannot change phone number via rest api")
                    .setFormData(formData)
                    .createResponse(UserModel.RequiredAction.UPDATE_PROFILE);
            context.challenge(challenge);
            return;
        }
        context.success();
    }

    /**
     * 判断本次提交是否允许通过：当前号码去掉首尾空白后必须非空，且表单未提交号码
     * （{@code submitted == null}）或提交的号码与其一致。
     * 现值没有号码时一律拒绝，以保持修复前「没有号码不能通过这个必需操作」的行为；
     * 旧值有号码而提交空白（试图清空号码）因此也会被拒绝。
     */
    static boolean isSubmissionAllowed(String submitted, String current) {
        String currentNumber = normalizePhoneNumber(current);
        if (currentNumber.isEmpty()) {
            return false;
        }
        return submitted == null || normalizePhoneNumber(submitted).equals(currentNumber);
    }

    private static String normalizePhoneNumber(String phoneNumber) {
        if (phoneNumber == null) {
            return "";
        }
        return phoneNumber.trim();
    }

    @Override
    public void close() {
    }
}
