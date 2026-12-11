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
import org.keycloak.events.Details;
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

    private static final String FIELD_REMEMBER_ME = "rememberMe";

    /**
     * 纯短信表单没有 passkey，渲染前不需要任何准备动作。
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

    private static boolean validateUser(AuthenticationFlowContext context, UserModel user,
                                        MultivaluedMap<String, String> inputData, String template,
                                        Consumer<AuthenticationFlowContext> beforeRender) {
        if (!enabledUser(context, user, inputData, template, beforeRender)) {
            return false;
        }
        String rememberMe = inputData.getFirst(FIELD_REMEMBER_ME);
        boolean remember = "on".equalsIgnoreCase(rememberMe);
        if (remember) {
            context.getAuthenticationSession().setAuthNote(Details.REMEMBER_ME, "true");
            context.getEvent().detail(Details.REMEMBER_ME, "true");
        } else {
            context.getAuthenticationSession().removeAuthNote(Details.REMEMBER_ME);
        }
        context.setUser(user);
        return true;
    }

    static void authenticate(AuthenticationFlowContext context, String template) {
        LoginFormsProvider form = context.form().setExecution(context.getExecution().getId());
        context.challenge(makeForm(form, template));
    }

    static void performPhoneLogin(AuthenticationFlowContext context, MultivaluedMap<String, String> formData,
                                  String template) {
        performPhoneLogin(context, formData, template, NO_PREPARE, null, false);
    }

    /**
     * @param beforeRender        每次渲染错误页前执行，用于恢复锁定表单、补上 passkey 等表单上下文；登录成功路径不会调用
     * @param expectedUser        期望登录的用户
     * @param requireExpectedUser 为 {@code true} 时必须有期望用户，且按号码找到的用户必须是同一账户，
     *                            否则在校验验证码前拒绝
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
        if (expectedUser != null && !expectedUser.getId().equals(user.getId())) {
            // 不泄露号码是否属于其他账户，也不消费验证码；事件里号码只留尾号，不记录对方账户 id
            context.getEvent().user(expectedUser);
            context.getEvent().detail(PhoneConstants.FIELD_PHONE_NUMBER, PhoneNumberMask.tail(phoneNumber));
            context.getEvent().error(Errors.DIFFERENT_USER_AUTHENTICATING);
            context.challenge(challenge(context, template, USER_NOT_EXISTS, formData, beforeRender));
            return;
        }
        String code = formData.getFirst(PhoneConstants.FIELD_VERIFICATION_CODE);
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
        if (validateUser(context, user, formData, template, beforeRender)) {
            context.success();
        }
    }
}
