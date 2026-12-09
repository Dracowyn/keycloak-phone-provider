package cc.coopersoft.keycloak.phone.authentication.authenticators.resetcred;

import cc.coopersoft.keycloak.phone.providers.constants.TokenCodeType;
import cc.coopersoft.keycloak.phone.providers.spi.TokenCodeService;
import cc.coopersoft.keycloak.phone.utils.PhoneConstants;
import cc.coopersoft.keycloak.phone.utils.PhoneNumber;
import cc.coopersoft.keycloak.phone.utils.PhoneNumberInput;
import cc.coopersoft.keycloak.phone.utils.UserUtils;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.authenticators.browser.AbstractUsernameFormAuthenticator;
import org.keycloak.authentication.authenticators.resetcred.ResetCredentialChooseUser;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.services.messages.Messages;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.util.Optional;

public class ResetCredentialWithPhone extends ResetCredentialChooseUser {

    private static final Logger logger = Logger.getLogger(ResetCredentialWithPhone.class);

    public static final String PROVIDER_ID = "reset-credentials-with-phone";

    private static final String VERIFICATION_CODE_KIND = "reset-credential";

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
        super.authenticate(context);

        Response challenge = context.form()
                .setAttribute("verificationCodeKind", VERIFICATION_CODE_KIND)
                .createForm(PHONE_RESET_CREDENTIAL_TPL);
        context.challenge(challenge);
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        EventBuilder event = context.getEvent();
        MultivaluedMap<String, String> formData = context.getHttpRequest().getDecodedFormParameters();
        String username = formData.getFirst("username");
        PhoneNumber rawPhoneNumber = PhoneNumberInput.readForm(context.getSession(), formData);

        if ((username == null || username.isEmpty()) && rawPhoneNumber.isEmpty()) {
            event.error(Errors.USERNAME_MISSING);
            Response challenge = context.form()
                    .setError(Messages.MISSING_USERNAME)
                    .setAttribute("verificationCodeKind", VERIFICATION_CODE_KIND)
                    .createForm(PHONE_RESET_CREDENTIAL_TPL);
            context.failureChallenge(AuthenticationFlowError.INVALID_USER, challenge);
            return;
        }

        RealmModel realm = context.getRealm();
        UserModel user = context.getSession().users().getUserByUsername(realm,
                Optional.ofNullable(username).map(String::trim).orElse(""));
        if (user == null && realm.isLoginWithEmailAllowed() && username != null && username.contains("@")) {
            user = context.getSession().users().getUserByEmail(realm, username);
        }

        if (user == null) {
            // 号码格式不合格与找不到用户同样回 INVALID_USER，不区分原因
            PhoneNumber phoneNumber = getPhoneNumber(context);
            user = phoneNumber.isEmpty() ? null
                    : UserUtils.findUserByPhone(context.getSession().users(), context.getRealm(), phoneNumber);
            if ((user == null) || !validateVerificationCode(context, user, phoneNumber)) {
                Response challenge = context.form()
                        .setError(Messages.INVALID_USER)
//                        .setAttribute("captchaKey", siteKey)
                        .setAttribute("verificationCodeKind", VERIFICATION_CODE_KIND)
                        .createForm(PHONE_RESET_CREDENTIAL_TPL);
                context.failureChallenge(AuthenticationFlowError.INVALID_USER, challenge);
                return;
            }


            context.getAuthenticationSession().setAuthNote(NOT_SEND_EMAIL, "");
        }

        context.getAuthenticationSession().setAuthNote(AbstractUsernameFormAuthenticator.ATTEMPTED_USERNAME, username);

        // we don't want people guessing usernames, so if there is a problem, just continue, but don't set the user
        // a null user will notify further executions, that this was a failure.
        if (!user.isEnabled()) {
            event.clone()
                    .detail(Details.USERNAME, username)
                    .user(user).error(Errors.USER_DISABLED);
        } else {
            context.setUser(user);
        }

        context.success();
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

//    private static final List<ProviderConfigProperty> configProperties = new ArrayList<ProviderConfigProperty>();
//
//    static {
//        ProviderConfigProperty property;
//        property = new ProviderConfigProperty();
//        property.setName(RECAPTCHA_SITE_KEY);
//        property.setLabel("recaptcha site key");
//        property.setType(ProviderConfigProperty.STRING_TYPE);
//        property.setHelpText("recaptcha site key");
//        configProperties.add(property);
//
//        property = new ProviderConfigProperty();
//        property.setName(RECAPTCHA_SECRET);
//        property.setLabel("recaptcha secret");
//        property.setType(ProviderConfigProperty.STRING_TYPE);
//        property.setHelpText("recaptcha secret");
//        configProperties.add(property);
//    }
//
//    @Override
//    public List<ProviderConfigProperty> getConfigProperties() {
//        return configProperties;
//    }

}
