package cc.coopersoft.keycloak.phone.authentication.authenticators.browser;

import cc.coopersoft.keycloak.phone.providers.spi.ConfigService;
import cc.coopersoft.keycloak.phone.providers.spi.TokenCodeService;
import cc.coopersoft.keycloak.phone.utils.PhoneConstants;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.Authenticator;
import org.keycloak.events.Details;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.sessions.AuthenticationSessionModel;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.keycloak.authentication.authenticators.browser.AbstractUsernameFormAuthenticator.USER_SET_BEFORE_USERNAME_PASSWORD_AUTH;
import static org.keycloak.authentication.authenticators.resetcred.ResetCredentialChooseUser.RESET_CREDENTIAL_USER_CHOSEN;

/**
 * 纯短信表单 {@link PhoneLoginForm} 在重新登录时锁定前一步的用户（DRA-287），以及短信登录的「记住我」（DRA-290）。
 */
class PhoneLoginFormTest {

    private static final String OWN_PHONE = "13900000001";
    private static final String OTHER_PHONE = "13900000002";

    private final PhoneLoginForm form = new PhoneLoginForm();

    @Test
    @DisplayName("登录页：前一步已确定用户时锁定（隐藏用户名、不显示注册入口），没有确定用户时清掉锁定标记")
    void authenticateLocksFormOnlyWhenUserSetBefore() {
        Harness locked = new Harness();
        locked.user = locked.newUser("sam", OWN_PHONE);
        form.authenticate(locked.context);
        assertThat(locked.authNotes).containsEntry(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH, "true");
        assertThat(locked.formAttributes)
                .containsEntry(LoginFormsProvider.USERNAME_HIDDEN, true)
                .containsEntry(LoginFormsProvider.REGISTRATION_DISABLED, true);
        assertThat(locked.results).containsExactly("challenge");
        assertThat(locked.template).isEqualTo(PhoneLoginForm.PHONE_LOGIN_FORM_TPL);

        Harness firstLogin = new Harness();
        firstLogin.authNotes.put(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH, "true");
        form.authenticate(firstLogin.context);
        assertThat(firstLogin.authNotes).doesNotContainKey(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH);
        assertThat(firstLogin.formAttributes)
                .doesNotContainKey(LoginFormsProvider.USERNAME_HIDDEN)
                .doesNotContainKey(LoginFormsProvider.REGISTRATION_DISABLED);
        assertThat(firstLogin.results).containsExactly("challenge");
    }

    @Test
    @DisplayName("从忘记密码页返回时，短信表单和混合表单只重置流程，不锁定用户或准备通行密钥")
    void authenticateResetsFlowAfterResetPasswordSelection() {
        PhoneOrPasswordLoginForm mixedForm = new PhoneOrPasswordLoginForm() {
            @Override
            protected boolean isConditionalPasskeysEnabled(UserModel currentUser) {
                throw new AssertionError("重置流程时不应检查通行密钥");
            }
        };
        for (Authenticator authenticator : List.of(form, mixedForm)) {
            Harness h = new Harness();
            h.user = h.newUser("sam", OWN_PHONE);
            h.authNotes.put(RESET_CREDENTIAL_USER_CHOSEN, "true");

            authenticator.authenticate(h.context);

            assertThat(h.results).containsExactly("resetFlow");
            assertThat(h.authNotes).doesNotContainKey(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH);
            assertThat(h.formAttributes).isEmpty();
            assertThat(h.template).isNull();
        }
    }

    @Test
    @DisplayName("重新登录：其他账户的号码不校验验证码就拒绝，错误键与验证码错误相同，不碰验证码，事件只记号码尾号")
    void lockedFormRejectsOtherAccountBeforeCheckingCode() {
        Harness h = Harness.locked();
        UserModel sam = h.newUser("sam", OWN_PHONE);
        h.newUser("quinn", OTHER_PHONE);
        h.user = sam;
        h.submitPhone(OTHER_PHONE, "123456");

        form.action(h.context);

        assertThat(h.results).containsExactly("challenge");
        assertThat(h.formError).isEqualTo(PhoneConstants.SMS_CODE_MISMATCH);
        assertThat(h.tokenCodeCalls).as("不能校验或消费验证码").isEmpty();
        assertThat(h.user).isSameAs(sam);
        assertThat(h.event.error).isEqualTo(Errors.DIFFERENT_USER_AUTHENTICATING);
        assertThat(h.event.user).isSameAs(sam);
        assertThat(h.event.details).containsEntry(PhoneConstants.FIELD_PHONE_NUMBER, "0002");
        assertThat(h.formAttributes).as("错误重绘后保持锁定")
                .containsEntry(LoginFormsProvider.USERNAME_HIDDEN, true)
                .containsEntry(LoginFormsProvider.REGISTRATION_DISABLED, true);
    }

    @Test
    @DisplayName("重新登录：号码不属于锁定用户时，错误键与表单状态和本人号码缺验证码、验证码错误时完全相同")
    void lockedFormMismatchLooksLikeOwnNumberCodeError() {
        for (String code : new String[]{"123456", ""}) {
            Harness own = lockedHarness();
            own.codeValid = false;
            own.submitPhone(OWN_PHONE, code);
            form.action(own.context);

            Harness other = lockedHarness();
            other.submitPhone(OTHER_PHONE, code);
            form.action(other.context);

            String expected = code.isEmpty() ? PhoneConstants.MISSING_VERIFY_CODE : PhoneConstants.SMS_CODE_MISMATCH;
            assertThat(own.formError).as("本人号码，验证码「%s」", code).isEqualTo(expected);
            assertThat(other.formError).as("其他号码，验证码「%s」", code).isEqualTo(expected);
            assertThat(other.results).isEqualTo(own.results).containsExactly("challenge");
            assertThat(other.formAttributes.keySet()).isEqualTo(own.formAttributes.keySet());
            assertThat(other.formAttributes)
                    .containsEntry(LoginFormsProvider.USERNAME_HIDDEN, true)
                    .containsEntry(LoginFormsProvider.REGISTRATION_DISABLED, true);
            assertThat(own.formAttributes)
                    .containsEntry(LoginFormsProvider.USERNAME_HIDDEN, true)
                    .containsEntry(LoginFormsProvider.REGISTRATION_DISABLED, true);
            assertThat(other.template).isEqualTo(own.template);
            assertThat(other.tokenCodeCalls).as("其他号码不调用验证码服务").isEmpty();
        }
    }

    /** 前一步锁定 sam（本人号码 OWN_PHONE），quinn 持有 OTHER_PHONE。 */
    private static Harness lockedHarness() {
        Harness h = Harness.locked();
        h.user = h.newUser("sam", OWN_PHONE);
        h.newUser("quinn", OTHER_PHONE);
        return h;
    }

    @Test
    @DisplayName("重新登录：前一步锁定的用户已不可用时同样在校验验证码之前拒绝")
    void lockedFormRejectsWhenUserNoLongerAvailable() {
        Harness h = Harness.locked();
        h.newUser("sam", OWN_PHONE);
        h.submitPhone(OWN_PHONE, "123456");

        form.action(h.context);

        assertThat(h.results).containsExactly("challenge");
        assertThat(h.formError).isEqualTo(PhoneLoginForm.USER_NOT_EXISTS);
        assertThat(h.tokenCodeCalls).isEmpty();
        assertThat(h.event.error).isEqualTo(Errors.USER_NOT_FOUND);
    }

    @Test
    @DisplayName("重新登录：本人号码 + 正确验证码登录成功，「记住我」保持前一步的设置，不被表单覆盖")
    void lockedFormKeepsRememberMeFromPreviousStep() {
        Harness kept = Harness.locked();
        kept.realmRememberMe = true;
        kept.user = kept.newUser("sam", OWN_PHONE);
        kept.authNotes.put(Details.REMEMBER_ME, "true");
        kept.submitPhone(OWN_PHONE, "123456");
        form.action(kept.context);
        assertThat(kept.results).containsExactly("success");
        assertThat(kept.tokenCodeCalls).containsExactly("validateCode");
        assertThat(kept.authNotes).as("表单没带 rememberMe 也不移除").containsEntry(Details.REMEMBER_ME, "true");

        Harness notSet = Harness.locked();
        notSet.realmRememberMe = true;
        notSet.user = notSet.newUser("sam", OWN_PHONE);
        notSet.submitPhone(OWN_PHONE, "123456");
        notSet.formData.putSingle("rememberMe", "on");
        form.action(notSet.context);
        assertThat(notSet.results).containsExactly("success");
        assertThat(notSet.authNotes).as("表单带 rememberMe=on 也不设置").doesNotContainKey(Details.REMEMBER_ME);
    }

    @Test
    @DisplayName("首次登录：rememberMe=on 只在 realm 开启「记住我」时生效")
    void rememberMeFollowsRealmSetting() {
        Harness off = new Harness();
        off.newUser("sam", OWN_PHONE);
        off.submitPhone(OWN_PHONE, "123456");
        off.formData.putSingle("rememberMe", "on");
        form.action(off.context);
        assertThat(off.results).containsExactly("success");
        assertThat(off.user).isNotNull();
        assertThat(off.authNotes).doesNotContainKey(Details.REMEMBER_ME);
        assertThat(off.event.details).doesNotContainKey(Details.REMEMBER_ME);

        Harness on = new Harness();
        on.realmRememberMe = true;
        on.newUser("sam", OWN_PHONE);
        on.submitPhone(OWN_PHONE, "123456");
        on.formData.putSingle("rememberMe", "on");
        form.action(on.context);
        assertThat(on.results).containsExactly("success");
        assertThat(on.authNotes).containsEntry(Details.REMEMBER_ME, "true");
        assertThat(on.event.details).containsEntry(Details.REMEMBER_ME, "true");
    }

    /**
     * 手写的认证上下文桩：认证会话备注、表单属性、按号码查用户与验证码校验都记在这里。
     */
    private static final class Harness {
        final Map<String, String> authNotes = new HashMap<>();
        final Map<String, Object> formAttributes = new HashMap<>();
        final Map<String, UserModel> usersByPhone = new HashMap<>();
        final List<String> tokenCodeCalls = new ArrayList<>();
        final List<String> results = new ArrayList<>();
        final MultivaluedMap<String, String> formData = new MultivaluedHashMap<>();
        boolean realmRememberMe;
        boolean codeValid = true;
        UserModel user;
        String formError;
        String template;

        final RealmModel realm = stub(RealmModel.class, (proxy, method, args) -> switch (method.getName()) {
            case "isRememberMe" -> realmRememberMe;
            case "isBruteForceProtected", "isEventsEnabled" -> false;
            case "getEventsListenersStream" -> Stream.empty();
            case "getId" -> "realm-id";
            case "getName" -> "realm";
            default -> unsupported(method.getName());
        });

        final TokenCodeService tokenCodes = stub(TokenCodeService.class, (proxy, method, args) -> {
            tokenCodeCalls.add(method.getName());
            if ("validateCode".equals(method.getName())) {
                return codeValid;
            }
            return unsupported(method.getName());
        });

        final KeycloakSessionFactory sessionFactory = stub(KeycloakSessionFactory.class,
                (proxy, method, args) -> "getProviderFactoriesStream".equals(method.getName())
                        ? Stream.empty() : unsupported(method.getName()));

        final UserProvider users = stub(UserProvider.class, (proxy, method, args) -> {
            if ("searchForUserByUserAttributeStream".equals(method.getName())) {
                return Optional.ofNullable(usersByPhone.get((String) args[2])).stream();
            }
            return unsupported(method.getName());
        });

        final KeycloakSession session = stub(KeycloakSession.class, (proxy, method, args) -> switch (method.getName()) {
            case "users" -> users;
            case "getKeycloakSessionFactory" -> sessionFactory;
            case "getProvider" -> {
                if (args[0] == TokenCodeService.class) {
                    yield tokenCodes;
                }
                if (args[0] == ConfigService.class) {
                    yield null;
                }
                yield unsupported("getProvider(" + args[0] + ")");
            }
            default -> unsupported(method.getName());
        });

        final RecordingEvent event = new RecordingEvent(realm, session);

        final AuthenticationSessionModel authSession = stub(AuthenticationSessionModel.class,
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAuthNote" -> authNotes.get((String) args[0]);
                    case "setAuthNote" -> authNotes.put((String) args[0], (String) args[1]);
                    case "removeAuthNote" -> authNotes.remove((String) args[0]);
                    default -> unsupported(method.getName());
                });

        final LoginFormsProvider loginForm = stub(LoginFormsProvider.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "setExecution":
                    return proxy;
                case "setAttribute":
                    formAttributes.put((String) args[0], args[1]);
                    return proxy;
                case "setError":
                    formError = (String) args[0];
                    return proxy;
                case "createForm":
                    template = (String) args[0];
                    return null;
                default:
                    return unsupported(method.getName());
            }
        });

        final HttpRequest httpRequest = stub(HttpRequest.class, (proxy, method, args) ->
                "getDecodedFormParameters".equals(method.getName()) ? formData : unsupported(method.getName()));

        final AuthenticationFlowContext context = stub(AuthenticationFlowContext.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getHttpRequest":
                    return httpRequest;
                case "getSession":
                    return session;
                case "getRealm":
                    return realm;
                case "getUser":
                    return user;
                case "setUser":
                    user = (UserModel) args[0];
                    return null;
                case "getAuthenticationSession":
                    return authSession;
                case "getEvent":
                    return event;
                case "form":
                    return loginForm;
                case "getExecution":
                    AuthenticationExecutionModel execution = new AuthenticationExecutionModel();
                    execution.setId("execution-id");
                    return execution;
                case "resetFlow":
                case "challenge":
                case "success":
                case "attempted":
                case "cancelLogin":
                    results.add(method.getName());
                    return null;
                default:
                    return unsupported(method.getName());
            }
        });

        /** 前一步已确定用户、登录页已按该用户锁定的状态。 */
        static Harness locked() {
            Harness h = new Harness();
            h.authNotes.put(USER_SET_BEFORE_USERNAME_PASSWORD_AUTH, "true");
            return h;
        }

        /** 新建号码已验证的账户，可按号码查到。 */
        UserModel newUser(String id, String phone) {
            UserModel created = stub(UserModel.class, (proxy, method, args) -> switch (method.getName()) {
                case "getId", "getUsername" -> id;
                case "isEnabled" -> true;
                case "getAttributeStream" -> PhoneConstants.USER_ATTRIBUTE_FIELD_PHONE_NUMBER_VERIFIED.equals(args[0])
                        ? Stream.of("true") : Stream.empty();
                default -> unsupported(method.getName());
            });
            usersByPhone.put("+86 " + phone, created);
            return created;
        }

        void submitPhone(String phone, String code) {
            formData.putSingle(PhoneLoginForm.FIELD_LOGIN_TYPE, "phone");
            formData.putSingle(PhoneConstants.FIELD_AREA_CODE, "86");
            formData.putSingle(PhoneConstants.FIELD_PHONE_NUMBER, phone);
            formData.putSingle(PhoneConstants.FIELD_VERIFICATION_CODE, code);
        }
    }

    /** 只记录错误、用户与详情，不发送事件。 */
    private static final class RecordingEvent extends EventBuilder {
        final Map<String, String> details = new HashMap<>();
        UserModel user;
        String error;

        RecordingEvent(RealmModel realm, KeycloakSession session) {
            super(realm, session);
        }

        @Override
        public EventBuilder user(UserModel user) {
            this.user = user;
            return this;
        }

        @Override
        public EventBuilder detail(String key, String value) {
            details.put(key, value);
            return this;
        }

        @Override
        public void error(String error) {
            this.error = error;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "toString" -> type.getSimpleName() + "@stub";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> handler.invoke(proxy, method, args);
                });
    }

    private static Object unsupported(String name) {
        throw new UnsupportedOperationException(name);
    }
}
