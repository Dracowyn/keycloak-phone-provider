package cc.coopersoft.keycloak.phone.authentication.authenticators.resetcred;

import cc.coopersoft.keycloak.phone.providers.constants.TokenCodeType;
import cc.coopersoft.keycloak.phone.providers.spi.TokenCodeService;
import cc.coopersoft.keycloak.phone.utils.PhoneConstants;
import cc.coopersoft.keycloak.phone.utils.PhoneNumber;
import cc.coopersoft.keycloak.phone.utils.PhoneNumberInput;
import cc.coopersoft.keycloak.phone.utils.UserUtils;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.FlowStatus;
import org.keycloak.authentication.authenticators.broker.AbstractIdpAuthenticator;
import org.keycloak.authentication.authenticators.browser.AbstractUsernameFormAuthenticator;
import org.keycloak.authentication.authenticators.resetcred.ResetCredentialChooseUser;
import org.keycloak.authentication.authenticators.util.AuthenticatorUtils;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.FormMessage;
import org.keycloak.services.messages.Messages;
import org.keycloak.sessions.AuthenticationSessionModel;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;

public class ResetCredentialWithPhone extends ResetCredentialChooseUser {

    public static final String PROVIDER_ID = "reset-credentials-with-phone";

    private static final String VERIFICATION_CODE_KIND = "reset-credential";

    private static final String SELECTED_USER_ID = PROVIDER_ID + ".selected-user-id";

    public static final String NOT_SEND_EMAIL = "should-send-email";

    public static final String PHONE_RESET_CREDENTIAL_TPL = "login-reset-password-with-phone.ftl";

    /**
     * 请求里的号码，已校验并规范化；缺失或格式不合格时返回空号码。
     */
    protected PhoneNumber getPhoneNumber(AuthenticationFlowContext context){
        return PhoneNumberInput.fromFormOrEmpty(context.getSession(), context.getHttpRequest().getDecodedFormParameters());
    }

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        AuthenticationSessionModel session = context.getAuthenticationSession();
        session.removeAuthNote(NOT_SEND_EMAIL);
        super.authenticate(context);
        // 父类已处理 action token、SSO 和首次代理登录的用户选择，只替换需要展示的表单。
        if (context.getStatus() == FlowStatus.CHALLENGE) {
            UserModel selected = context.getUser();
            if (selected != null && session.getAuthNote(SELECTED_USER_ID) == null) {
                session.setAuthNote(SELECTED_USER_ID, selected.getId());
            }
            context.challenge(resetForm(context.form()));
        }
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        AuthenticationSessionModel session = context.getAuthenticationSession();
        session.removeAuthNote(NOT_SEND_EMAIL);
        UserModel selected = context.getUser();
        if (invalidSelection(session, selected)) {
            context.forkWithSuccessMessage(new FormMessage(Messages.EMAIL_SENT));
            return;
        }

        EventBuilder event = context.getEvent();
        MultivaluedMap<String, String> formData = context.getHttpRequest().getDecodedFormParameters();
        String username = formData.getFirst("username");
        username = username == null ? "" : username.trim();
        PhoneNumber rawPhoneNumber = PhoneNumberInput.readForm(context.getSession(), formData);
        if (username.isBlank() && rawPhoneNumber.isEmpty()) {
            event.error(Errors.USERNAME_MISSING);
            reject(context, Messages.MISSING_USERNAME);
            return;
        }

        if (AuthenticatorUtils.isUsernameTooLong(username)) {
            event.error(Errors.USER_NOT_FOUND);
            reject(context, Messages.INVALID_USER);
            return;
        }

        RealmModel realm = context.getRealm();
        UserModel user = username.isBlank() ? null : context.getSession().users().getUserByUsername(realm, username);
        if (user == null && realm.isLoginWithEmailAllowed() && username.contains("@")) {
            user = context.getSession().users().getUserByEmail(realm, username);
        }

        boolean byPhone = user == null && !rawPhoneNumber.isEmpty();
        PhoneNumber phoneNumber = null;
        if (byPhone) {
            phoneNumber = getPhoneNumber(context);
            if (!phoneNumber.isEmpty()) {
                user = UserUtils.findUserByPhone(context.getSession().users(), realm, phoneNumber);
            }
        }

        session.setAuthNote(AbstractUsernameFormAuthenticator.ATTEMPTED_USERNAME, username);
        if (user == null || !user.isEnabled()) {
            EventBuilder error = event.clone().detail(Details.USERNAME, username);
            if (user == null) {
                error.error(Errors.USER_NOT_FOUND);
            } else {
                error.user(user).error(Errors.USER_DISABLED);
            }
            if (byPhone || selected != null) {
                reject(context, Messages.INVALID_USER);
            } else {
                // 与原生用户名/邮箱流程一致，交给邮件步骤统一提示，避免泄露账户是否存在。
                context.success();
            }
            return;
        }

        // 校验会消费验证码，必须先确认没有切换已选账户。
        if (selected != null && !selected.getId().equals(user.getId())) {
            event.clone().user(selected).error(Errors.DIFFERENT_USER_AUTHENTICATING);
            reject(context, Messages.INVALID_USER);
            return;
        }
        if (byPhone && !validateVerificationCode(context, user, phoneNumber)) {
            if (selected != null) {
                event.clone().user(selected).error(Errors.INVALID_USER_CREDENTIALS);
            }
            reject(context, Messages.INVALID_USER);
            return;
        }

        context.setUser(user);
        session.setAuthNote(RESET_CREDENTIAL_USER_CHOSEN, "true");
        if (byPhone) {
            session.setAuthNote(NOT_SEND_EMAIL, "");
        }
        context.success();
    }

    private static boolean invalidSelection(AuthenticationSessionModel session, UserModel selected) {
        // 已选账户被删除后 getUser() 返回空，但认证会话仍绑定原 ID。重绘表单时也不能解除锁定。
        String selectedId = session.getAuthNote(SELECTED_USER_ID);
        if (selected == null) {
            return selectedId != null || session.getAuthNote(AbstractIdpAuthenticator.EXISTING_USER_INFO) != null;
        }
        return !selected.isEnabled() || (selectedId != null && !selectedId.equals(selected.getId()));
    }

    private static void reject(AuthenticationFlowContext context, String message) {
        if (context.getUser() != null) {
            context.forkWithSuccessMessage(new FormMessage(Messages.EMAIL_SENT));
            return;
        }
        // 验证码服务自行计错。failureChallenge 会把表单错误计到上次登录的账户上。
        context.forceChallenge(resetForm(context.form().setError(message)));
    }

    private static Response resetForm(LoginFormsProvider form) {
        return form
                .setAttribute("verificationCodeKind", VERIFICATION_CODE_KIND)
                .createForm(PHONE_RESET_CREDENTIAL_TPL);
    }

    private boolean validateVerificationCode(AuthenticationFlowContext context, UserModel user, PhoneNumber phoneNumber) {
        String code = context.getHttpRequest().getDecodedFormParameters()
                .getFirst(PhoneConstants.FIELD_VERIFICATION_CODE);
        return context.getSession().getProvider(TokenCodeService.class)
                .validateCode(user, phoneNumber, code, TokenCodeType.RESET);
    }

    @Override
    public String getDisplayType() {
        return "Reset Credential With Phone";
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public Authenticator create(KeycloakSession session) {
        return this;
    }

    @Override
    public boolean isConfigurable() {
        return true;
    }

}
