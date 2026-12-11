package cc.coopersoft.keycloak.phone.authentication.authenticators.browser;

import cc.coopersoft.keycloak.phone.utils.PhoneUsername;
import org.keycloak.WebAuthnConstants;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorUtil;
import org.keycloak.authentication.FlowStatus;
import org.keycloak.authentication.authenticators.browser.AbstractUsernameFormAuthenticator;
import org.keycloak.authentication.authenticators.browser.WebAuthnConditionalUIAuthenticator;
import org.keycloak.authentication.authenticators.util.AuthenticatorUtils;
import org.keycloak.events.Details;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.PasswordCredentialModel;
import org.keycloak.models.credential.WebAuthnCredentialModel;

import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.util.Optional;
import java.util.Set;

import static org.keycloak.authentication.authenticators.resetcred.ResetCredentialChooseUser.RESET_CREDENTIAL_USER_CHOSEN;

public class PhoneOrPasswordLoginForm extends AbstractUsernameFormAuthenticator implements Authenticator {

    public static final String PHONE_LOGIN_FORM_TPL = "login.ftl";

    public static final String FIELD_LOGIN_TYPE = PhoneLoginFormSupport.FIELD_LOGIN_TYPE;

    public static final String USER_NOT_EXISTS = PhoneLoginFormSupport.USER_NOT_EXISTS;

    private static final String FIELD_USERNAME = "username";

    /**
     * passkey（WebAuthn conditional UI）认证器，必须按 session 构造；无参构造时为 {@code null}，passkey 逻辑全部关闭。
     */
    protected final WebAuthnConditionalUIAuthenticator webauthnAuth;

    /**
     * 兼容旧的无参构造，外部直接 {@code new} 时没有 session 构造 passkey 认证器。
     */
    public PhoneOrPasswordLoginForm() {
        this.webauthnAuth = null;
    }

    public PhoneOrPasswordLoginForm(KeycloakSession session) {
        this.webauthnAuth = new WebAuthnConditionalUIAuthenticator(session, context -> {
            // passkey 出错时用本表单的登录页重绘，错误信息已由 passkey 认证器写进 form
            LoginFormsProvider form = context.form().setExecution(context.getExecution().getId());
            return PhoneLoginFormSupport.makeForm(form, PHONE_LOGIN_FORM_TPL);
        });
    }

    /**
     * @deprecated 手机号登录分支已不调用此方法，覆盖不再生效，后续版本移除。
     */
    @Deprecated(forRemoval = true)
    protected Response challenge(AuthenticationFlowContext context, String error,
                                 MultivaluedMap<String, String> formData) {
        return PhoneLoginFormSupport.challenge(context, PHONE_LOGIN_FORM_TPL, error, formData);
    }

    /**
     * @deprecated 手机号登录分支已不调用此方法，覆盖不再生效，后续版本移除。
     */
    @Deprecated(forRemoval = true)
    protected Response makeForm(LoginFormsProvider form) {
        return PhoneLoginFormSupport.makeForm(form, PHONE_LOGIN_FORM_TPL);
    }

    /**
     * @deprecated 手机号登录分支已不调用此方法，覆盖不再生效，后续版本移除。
     */
    @Deprecated(forRemoval = true)
    protected Response makeForm(LoginFormsProvider form, MultivaluedMap<String, String> formData) {
        return PhoneLoginFormSupport.makeForm(form, PHONE_LOGIN_FORM_TPL, formData);
    }

    /**
     * @deprecated 手机号登录分支已不调用此方法，覆盖不再生效，后续版本移除。
     */
    @Deprecated(forRemoval = true)
    public boolean enabledUser(AuthenticationFlowContext context, UserModel user,
                               MultivaluedMap<String, String> formData) {
        return PhoneLoginFormSupport.enabledUser(context, user, formData, PHONE_LOGIN_FORM_TPL);
    }

    /**
     * @deprecated 手机号登录分支已不调用此方法，覆盖不再生效，后续版本移除。
     */
    @Deprecated(forRemoval = true)
    protected boolean isTemporarilyDisabledByBruteForce(AuthenticationFlowContext context, UserModel user,
                                                        MultivaluedMap<String, String> formData) {
        return PhoneLoginFormSupport.isTemporarilyDisabledByBruteForce(context, user, formData, PHONE_LOGIN_FORM_TPL);
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        MultivaluedMap<String, String> formData = context.getHttpRequest().getDecodedFormParameters();
        if (webauthnAuth != null && webauthnAuth.isPasskeysEnabled()
                && (formData.containsKey(WebAuthnConstants.AUTHENTICATOR_DATA)
                || formData.containsKey(WebAuthnConstants.ERROR))) {
            // passkey 提交交给 Keycloak 的 passkey 认证器处理，校验、失败计数与错误页都由它负责
            webauthnAuth.action(context);
            return;
        }
        if (!formData.containsKey(FIELD_LOGIN_TYPE)
                || !"phone".equals(formData.getFirst(FIELD_LOGIN_TYPE))) {
            if (isPhoneAsUsernameEnabled(context) && !isUserAlreadySetBeforeUsernamePasswordAuth(context)) {
                usernameOrPhoneLogin(context, formData);
            } else if (validateUserAndPassword(context, formData)) {
                passwordLoginSucceeded(context);
            }
            return;
        }

        // 前一步已确定用户时，短信分支也只能登录同一个账户；锁定的用户已不可用时同样拒绝
        boolean userWasSet = isUserAlreadySetBeforeUsernamePasswordAuth(context);
        PhoneLoginFormSupport.performPhoneLogin(context, formData, PHONE_LOGIN_FORM_TPL,
                this::prepareRerender, userWasSet ? context.getUser() : null, userWasSet);
    }

    /**
     * 执行器配置 {@code phoneAsUsername} 为 {@code true} 时才开启；没有执行器配置或缺少该键时关闭。
     */
    private static boolean isPhoneAsUsernameEnabled(AuthenticationFlowContext context) {
        AuthenticatorConfigModel config = context.getAuthenticatorConfig();
        if (config == null || config.getConfig() == null) {
            return false;
        }
        return Boolean.parseBoolean(config.getConfig().get(PhoneOrPasswordLoginFormFactory.CONFIG_PHONE_AS_USERNAME));
    }

    private void usernameOrPhoneLogin(AuthenticationFlowContext context, MultivaluedMap<String, String> formData) {
        String input = formData.getFirst(FIELD_USERNAME);
        Optional<UserModel> user = PhoneUsername.findUser(context.getSession(), context.getRealm(), input);
        if (user.isEmpty()) {
            // 用户名 / 邮箱命中或号码找不到账户：原样交给 Keycloak，错误提示与未知用户完全一致
            if (validateUserAndPassword(context, formData)) {
                passwordLoginSucceeded(context);
            }
            return;
        }
        phonePasswordLogin(context, user.get(), input.strip(), formData);
    }

    /**
     * 按号码找到的账户直接校验密码，步骤与 Keycloak {@code validateUserAndPassword} 处理表单输入时一致，
     * 只是不再按用户名重新查找账户。
     */
    private void phonePasswordLogin(AuthenticationFlowContext context, UserModel user, String input,
                                    MultivaluedMap<String, String> formData) {
        context.clearUser();
        context.getEvent().detail(Details.USERNAME, input);
        // 真实用户名不许写进 ATTEMPTED_USERNAME：忘记密码页用它预填账号，USERNAME_HIDDEN 等页面状态会直接显示它
        context.getAuthenticationSession().setAuthNote(ATTEMPTED_USERNAME, input);

        if (!validatePassword(context, user, formData, true)) {
            recordPhonePasswordFailure(context, user);
            return;
        }
        if (!enabledUser(context, user)) {
            return;
        }
        AuthenticatorUtils.processRememberMe(context, formData);
        context.setUser(user);
        passwordLoginSucceeded(context);
    }

    /**
     * 号码分支的密码失败由这里计入暴力破解：Keycloak 在 {@code action} 返回后按 {@code ATTEMPTED_USERNAME}
     * （用户输入的号码）按用户名 / 邮箱找账户，找不到号码主人，不会再计一次。
     * <p>
     * 只在 Keycloak 自己也会记失败的结果（{@code FAILED} / {@code FAILURE_CHALLENGE}）上计数：
     * 空密码与已被锁定返回 {@code FORCE_CHALLENGE}，与原生表单一样不计。
     */
    private static void recordPhonePasswordFailure(AuthenticationFlowContext context, UserModel user) {
        FlowStatus status = context.getStatus();
        if (status != FlowStatus.FAILED && status != FlowStatus.FAILURE_CHALLENGE) {
            return;
        }
        RealmModel realm = context.getRealm();
        if (!realm.isBruteForceProtected()) {
            return;
        }
        context.getProtector().failedLogin(realm, user, context.getConnection(), context.getUriInfo(),
                Set.of(PasswordCredentialModel.TYPE));
    }

    /**
     * 与 Keycloak 原生密码表单一样登记本次用了密码凭据，整个流程成功后 Keycloak 据此清零暴力破解计数。
     */
    private static void passwordLoginSucceeded(AuthenticationFlowContext context) {
        context.success(PasswordCredentialModel.TYPE);
    }

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        // 忘记密码页选中的用户没有验证任何凭据，若继续按他渲染会泄露其 passkey 情况与凭据 ID；
        // 与 Keycloak 原生密码表单一致，进入登录页前先清掉。
        clearUserIfComingFromResetPassword(context);
        if (context.getUser() != null && alreadyAuthenticatedUsingPasswordlessCredential(context)) {
            // 本流程中已经用 passkey 完成认证，不再要求密码
            context.success();
            return;
        }
        if (context.getUser() != null) {
            // 前一步（如提示重新登录时的 CookieAuthenticator）已经确定用户：锁定登录页，后续只认这个用户
            LoginFormsProvider form = context.form();
            form.setAttribute(LoginFormsProvider.USERNAME_HIDDEN, true);
            form.setAttribute(LoginFormsProvider.REGISTRATION_DISABLED, true);
            context.getAuthenticationSession().setAuthNote(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH, "true");
        } else {
            context.getAuthenticationSession().removeAuthNote(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH);
        }
        if (isConditionalPasskeysEnabled(context.getUser())) {
            webauthnAuth.fillContextForm(context);
        }
        PhoneLoginFormSupport.authenticate(context, PHONE_LOGIN_FORM_TPL);
    }

    /**
     * 从「忘记密码」页返回登录页时清掉未经验证的选中用户，做法与 Keycloak {@code UsernamePasswordForm} 一致。
     */
    private void clearUserIfComingFromResetPassword(AuthenticationFlowContext context) {
        if ("true".equals(context.getAuthenticationSession().getAuthNote(RESET_CREDENTIAL_USER_CHOSEN))) {
            context.clearUser();
            context.getAuthenticationSession().removeAuthNote(RESET_CREDENTIAL_USER_CHOSEN);
        }
    }

    @Override
    protected Response challenge(AuthenticationFlowContext context, String error, String field) {
        // 密码错误、用户被禁用等通过父类重绘登录页，同样要带上 passkey 上下文
        preparePasskeyContext(context);
        return super.challenge(context, error, field);
    }

    /**
     * 渲染登录页前补上 conditional UI 需要的 passkey 数据；开关关闭或用户没有 passkey 凭据时什么都不做。
     */
    private void preparePasskeyContext(AuthenticationFlowContext context) {
        if (isConditionalPasskeysEnabled(context.getUser())) {
            webauthnAuth.fillContextForm(context);
        }
    }

    /**
     * 错误重绘前恢复锁定界面（只显示密码框、隐藏注册入口），再补上 passkey 上下文。
     */
    private void prepareRerender(AuthenticationFlowContext context) {
        // 原生密码错误路径也用它恢复「重新登录」表单，短信分支的拒绝重绘同样需要
        AuthenticatorUtils.setupReauthenticationInUsernamePasswordFormError(context);
        preparePasskeyContext(context);
    }

    /**
     * 与 Keycloak {@code UsernamePasswordForm} 一致：已开启 passkeys，且（还没有确定用户，或该用户已配置 passkey 凭据）。
     */
    protected boolean isConditionalPasskeysEnabled(UserModel currentUser) {
        return webauthnAuth != null && webauthnAuth.isPasskeysEnabled()
                && (currentUser == null
                || currentUser.credentialManager().isConfiguredFor(WebAuthnCredentialModel.TYPE_PASSWORDLESS));
    }

    /**
     * 与 Keycloak {@code UsernamePasswordForm} 一致：本次认证会话已用 passkey 凭据完成认证。
     */
    private boolean alreadyAuthenticatedUsingPasswordlessCredential(AuthenticationFlowContext context) {
        return webauthnAuth != null && webauthnAuth.isPasskeysEnabled()
                && AuthenticatorUtil.getAuthnCredentials(context.getAuthenticationSession())
                .contains(WebAuthnCredentialModel.TYPE_PASSWORDLESS);
    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        // never called
        return true;
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {
        // never called
    }

    @Override
    public void close() {

    }
}
