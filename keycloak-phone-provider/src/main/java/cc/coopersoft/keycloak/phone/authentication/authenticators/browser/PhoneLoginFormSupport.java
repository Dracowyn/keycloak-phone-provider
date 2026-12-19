package cc.coopersoft.keycloak.phone.authentication.authenticators.browser;

import cc.coopersoft.keycloak.phone.providers.constants.TokenCodeType;
import cc.coopersoft.keycloak.phone.providers.spi.TokenCodeService;
import cc.coopersoft.keycloak.phone.utils.PhoneConstants;
import cc.coopersoft.keycloak.phone.utils.PhoneNumber;
import cc.coopersoft.keycloak.phone.utils.PhoneNumberInput;
import cc.coopersoft.keycloak.phone.utils.PhoneNumberMask;
import cc.coopersoft.keycloak.phone.utils.StringUtils;
import cc.coopersoft.keycloak.phone.utils.UserUtils;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.authenticators.util.AuthenticatorUtils;
import org.keycloak.events.Errors;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.forms.login.freemarker.model.LoginBean;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.UserModel;
import org.keycloak.services.messages.Messages;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.util.Optional;
import java.util.function.Consumer;

import static org.keycloak.authentication.authenticators.browser.AbstractUsernameFormAuthenticator.USER_SET_BEFORE_USERNAME_PASSWORD_AUTH;
import static org.keycloak.authentication.authenticators.resetcred.ResetCredentialChooseUser.RESET_CREDENTIAL_USER_CHOSEN;

/**
 * {@link PhoneLoginForm} 与 {@link PhoneOrPasswordLoginForm} 共用的手机号登录逻辑。
 * <p>
 * 两个认证器父类不同（无法合并继承），因此用组合委托到这里；模板名作为参数传入，
 * 其余表单属性、错误消息 key、调用顺序完全一致。
 */
final class PhoneLoginFormSupport {

    static final String FIELD_LOGIN_TYPE = "loginType";

    static final String USER_NOT_EXISTS = "userNotExists";

    private static final String FIELD_PASSWORD = "password";

    private static final String FIELD_PASSWORD_CONFIRM = "password-confirm";

    /**
     * 渲染前不需要任何准备动作，供已废弃的旧方法使用。
     */
    private static final Consumer<AuthenticationFlowContext> NO_PREPARE = context -> {
    };

    private PhoneLoginFormSupport() {
    }

    static Response challenge(AuthenticationFlowContext context, String template, String error,
                              MultivaluedMap<String, String> formData) {
        return challenge(context, template, error, formData, NO_PREPARE);
    }

    /**
     * 渲染错误页前先执行 {@code beforeRender}，让调用方把 passkey 等表单上下文补进去。
     */
    private static Response challenge(AuthenticationFlowContext context, String template, String error,
                                      MultivaluedMap<String, String> formData,
                                      Consumer<AuthenticationFlowContext> beforeRender) {
        beforeRender.accept(context);
        LoginFormsProvider form = context.form()
                .setExecution(context.getExecution().getId());
        if (error != null) {
            form.setError(error);
        }
        // 回显表单前移除敏感字段，避免密码/验证码随隐藏表单原样回显给浏览器，
        // 做法参考 Keycloak 官方 AbstractUsernameFormAuthenticator；这里对入参 formData 做防御性拷贝，不做原地修改。
        MultivaluedMap<String, String> safeFormData = new MultivaluedHashMap<>(formData);
        safeFormData.remove(FIELD_PASSWORD);
        safeFormData.remove(FIELD_PASSWORD_CONFIRM);
        safeFormData.remove(PhoneConstants.FIELD_VERIFICATION_CODE);
        return makeForm(form, template, safeFormData);
    }

    static Response makeForm(LoginFormsProvider form, String template) {
        MultivaluedMap<String, String> formData = new MultivaluedHashMap<>();
        return makeForm(form, template, formData);
    }

    static Response makeForm(LoginFormsProvider form, String template, MultivaluedMap<String, String> formData) {
        form.setAttribute("login", new LoginBean(formData));
        return form.createForm(template);
    }

    static boolean enabledUser(AuthenticationFlowContext context, UserModel user,
                               MultivaluedMap<String, String> formData, String template) {
        return enabledUser(context, user, formData, template, NO_PREPARE);
    }

    static boolean enabledUser(AuthenticationFlowContext context, UserModel user,
                               MultivaluedMap<String, String> formData, String template,
                               Consumer<AuthenticationFlowContext> beforeRender) {
        if (!user.isEnabled()) {
            context.getEvent().user(user);
            context.getEvent().error(Errors.USER_DISABLED);
            Response challengeResponse
                    = challenge(context, template, Messages.ACCOUNT_DISABLED, formData, beforeRender);
            context.challenge(challengeResponse);
            return false;
        }
        return !isTemporarilyDisabledByBruteForce(context, user, formData, template, beforeRender);
    }

    static boolean isTemporarilyDisabledByBruteForce(AuthenticationFlowContext context, UserModel user,
                                                     MultivaluedMap<String, String> formData, String template) {
        return isTemporarilyDisabledByBruteForce(context, user, formData, template, NO_PREPARE);
    }

    static boolean isTemporarilyDisabledByBruteForce(AuthenticationFlowContext context, UserModel user,
                                                     MultivaluedMap<String, String> formData, String template,
                                                     Consumer<AuthenticationFlowContext> beforeRender) {
        if (context.getRealm().isBruteForceProtected()) {
            if (context.getProtector().isTemporarilyDisabled(context.getSession(), context.getRealm(), user)) {
                context.getEvent().user(user);
                context.getEvent().error(Errors.USER_TEMPORARILY_DISABLED);
                Response challengeResponse
                        = challenge(context, template, Messages.INVALID_USER, formData, beforeRender);
                context.challenge(challengeResponse);
                return true;
            }
        }
        return false;
    }

    /**
     * @param userSetBefore 前一步已确定用户（重新登录）时为 {@code true}
     */
    private static boolean validateUser(AuthenticationFlowContext context, UserModel user,
                                        MultivaluedMap<String, String> inputData, String template,
                                        Consumer<AuthenticationFlowContext> beforeRender, boolean userSetBefore) {
        if (!enabledUser(context, user, inputData, template, beforeRender)) {
            return false;
        }
        // 与 Keycloak UsernamePasswordForm 一致：realm 关闭「记住我」时表单字段不生效；前一步已确定用户时
        // 锁定的登录页没有「记住我」，不能用表单值覆盖前一步留下的设置（DRA-290）
        if (!userSetBefore) {
            AuthenticatorUtils.processRememberMe(context, inputData);
        }
        context.setUser(user);
        return true;
    }

    static void authenticate(AuthenticationFlowContext context, String template) {
        LoginFormsProvider form = context.form().setExecution(context.getExecution().getId());
        context.challenge(makeForm(form, template));
    }

    /**
     * 从「忘记密码」页返回登录页时清掉忘记密码页选中的用户，做法与 Keycloak {@code UsernamePasswordForm} 一致。
     * 该用户没有验证过任何凭据，不清掉的话登录页会按他锁定，或带出他的 passkey 情况。
     */
    static void clearUserIfComingFromResetPassword(AuthenticationFlowContext context) {
        if ("true".equals(context.getAuthenticationSession().getAuthNote(RESET_CREDENTIAL_USER_CHOSEN))) {
            context.clearUser();
            context.getAuthenticationSession().removeAuthNote(RESET_CREDENTIAL_USER_CHOSEN);
        }
    }

    /**
     * 渲染登录页前调用，做法与 Keycloak {@code UsernamePasswordForm#authenticate} 一致：前一步（如提示重新登录时的
     * CookieAuthenticator）已经确定用户时锁定登录页，隐藏用户名、不显示注册入口，并设
     * {@code USER_SET_BEFORE_USERNAME_PASSWORD_AUTH}，后续提交只认这个用户；没有确定用户时清掉该标记。
     */
    static void lockFormToUserSetBefore(AuthenticationFlowContext context) {
        if (context.getUser() != null) {
            LoginFormsProvider form = context.form();
            form.setAttribute(LoginFormsProvider.USERNAME_HIDDEN, true);
            form.setAttribute(LoginFormsProvider.REGISTRATION_DISABLED, true);
            context.getAuthenticationSession().setAuthNote(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH, "true");
        } else {
            context.getAuthenticationSession().removeAuthNote(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH);
        }
    }

    /**
     * 本表单渲染时前一步是否已经确定用户，即 {@link #lockFormToUserSetBefore} 设下的标记。
     */
    static boolean isUserSetBefore(AuthenticationFlowContext context) {
        return Boolean.parseBoolean(context.getAuthenticationSession().getAuthNote(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH));
    }

    /**
     * @param beforeRender        每次渲染错误页前执行，用于恢复锁定表单、补上 passkey 等表单上下文；登录成功路径不会调用
     * @param expectedUser        期望登录的用户
     * @param requireExpectedUser 前一步已确定用户时为 {@code true}：必须有期望用户，且按号码找到的用户必须是同一账户，
     *                            否则不校验验证码就拒绝，页面提示与本人号码缺验证码或验证码错误时相同；
     *                            登录成功时不改「记住我」
     */
    static void performPhoneLogin(AuthenticationFlowContext context, MultivaluedMap<String, String> formData,
                                  String template, Consumer<AuthenticationFlowContext> beforeRender,
                                  UserModel expectedUser, boolean requireExpectedUser) {
        if (formData.containsKey("cancel")) {
            context.cancelLogin();
            return;
        }
        if (requireExpectedUser && expectedUser == null) {
            // 前一步锁定的用户已经不可用（被删、联邦用户不可用等），与密码分支一样按未找到用户拒绝
            context.getEvent().error(Errors.USER_NOT_FOUND);
            context.challenge(challenge(context, template, USER_NOT_EXISTS, formData, beforeRender));
            return;
        }

        KeycloakSession session = context.getSession();

        PhoneNumber rawPhoneNumber = PhoneNumberInput.readForm(session, formData);
        if (rawPhoneNumber.isEmpty()) {
            context.challenge(challenge(context, template, PhoneConstants.MISSING_PHONE_NUMBER, formData, beforeRender));
            return;
        }
        Optional<PhoneNumber> normalized = PhoneNumberInput.normalize(rawPhoneNumber);
        if (normalized.isEmpty()) {
            context.challenge(challenge(context, template, PhoneConstants.INVALID_PHONE_NUMBER, formData, beforeRender));
            return;
        }
        PhoneNumber phoneNumber = normalized.get();
        UserModel user = UserUtils.findUserByPhone(session.users(), context.getRealm(), phoneNumber);
        //用户不存在
        if (user == null) {
            context.challenge(challenge(context, template, USER_NOT_EXISTS, formData, beforeRender));
            return;
        }
        String code = formData.getFirst(PhoneConstants.FIELD_VERIFICATION_CODE);
        if (expectedUser != null && !expectedUser.getId().equals(user.getId())) {
            // 号码不属于锁定的用户。前一步可能凭不可信输入确定了用户（如前置的 Username Form），
            // 提示若与本人号码不同，不用发短信就能确认号码属于哪个账户；因此页面提示与本人号码缺验证码或
            // 验证码错误时完全一致。不调用验证码服务：不消费、也不给对方号码的验证码计输错次数。
            // 真实原因只记进事件，号码只留尾号，不记录对方账户 id
            context.getEvent().user(expectedUser);
            context.getEvent().detail(PhoneConstants.FIELD_PHONE_NUMBER, PhoneNumberMask.tail(phoneNumber));
            context.getEvent().error(Errors.DIFFERENT_USER_AUTHENTICATING);
            String error = StringUtils.isBlank(code) ? PhoneConstants.MISSING_VERIFY_CODE
                    : PhoneConstants.SMS_CODE_MISMATCH;
            context.challenge(challenge(context, template, error, formData, beforeRender));
            return;
        }
        if (StringUtils.isBlank(code)) {
            context.challenge(challenge(context, template, PhoneConstants.MISSING_VERIFY_CODE, formData, beforeRender));
            return;
        }
        TokenCodeService tokenCodeService = session.getProvider(TokenCodeService.class);
        //验证码错误
        if (!tokenCodeService.validateCode(user, phoneNumber, code, TokenCodeType.LOGIN)) {
            context.challenge(challenge(context, template, PhoneConstants.SMS_CODE_MISMATCH, formData, beforeRender));
            return;
        }

        //一切OK，返回最终值
        if (validateUser(context, user, formData, template, beforeRender, requireExpectedUser)) {
            context.success();
        }
    }
}
