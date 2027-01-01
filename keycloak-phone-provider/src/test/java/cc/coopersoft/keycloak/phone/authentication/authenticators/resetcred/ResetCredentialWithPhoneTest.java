package cc.coopersoft.keycloak.phone.authentication.authenticators.resetcred;

import cc.coopersoft.keycloak.phone.providers.constants.TokenCodeType;
import cc.coopersoft.keycloak.phone.providers.spi.ConfigService;
import cc.coopersoft.keycloak.phone.providers.spi.TokenCodeService;
import cc.coopersoft.keycloak.phone.utils.PhoneConstants;
import cc.coopersoft.keycloak.phone.utils.PhoneNumber;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.FlowStatus;
import org.keycloak.authentication.authenticators.broker.AbstractIdpAuthenticator;
import org.keycloak.authentication.authenticators.broker.util.ExistingUserInfo;
import org.keycloak.cookie.CookieProvider;
import org.keycloak.events.Errors;
import org.keycloak.events.EventBuilder;
import org.keycloak.forms.login.LoginFormsProvider;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.DefaultActionTokenKey;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.models.utils.FormMessage;
import org.keycloak.services.messages.Messages;
import org.keycloak.services.validation.Validation;
import org.keycloak.sessions.AuthenticationSessionModel;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static cc.coopersoft.keycloak.phone.authentication.authenticators.resetcred.ResetCredentialWithPhone.NOT_SEND_EMAIL;
import static cc.coopersoft.keycloak.phone.authentication.authenticators.resetcred.ResetCredentialWithPhone.PHONE_RESET_CREDENTIAL_TPL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.keycloak.authentication.authenticators.browser.AbstractUsernameFormAuthenticator.ATTEMPTED_USERNAME;
import static org.keycloak.authentication.authenticators.resetcred.ResetCredentialChooseUser.RESET_CREDENTIAL_USER_CHOSEN;

class ResetCredentialWithPhoneTest {
    private static final String PHONE = "13900000001";
    private static final String UNKNOWN_PHONE = "13900000002";
    private static final String EMAIL = "sam@example.org";

    private final ResetCredentialWithPhone reset = new ResetCredentialWithPhone();
    private final MultivaluedMap<String, String> data = new MultivaluedHashMap<>();
    private final Map<String, String> notes = new HashMap<>();
    private final List<FlowStatus> results = new ArrayList<>();
    private final List<String> userLookups = new ArrayList<>();
    private final List<UserModel> codeChecks = new ArrayList<>();
    private final UserModel sam = user("sam", true);
    private final UserModel disabled = user("disabled", false);
    private UserModel phoneOwner = sam;
    private UserModel selected;
    private String template;
    private String message;
    private String codeKind;

    @Test
    @DisplayName("操作令牌已选中用户时直接成功，不再展示重置表单或沿用短信标记")
    void actionTokenSkipsForm() {
        notes.put(DefaultActionTokenKey.ACTION_TOKEN_USER_ID, sam.getId());
        notes.put(NOT_SEND_EMAIL, "");

        reset.authenticate(context);

        assertThat(results).containsExactly(FlowStatus.SUCCESS);
        assertThat(selected).isSameAs(sam);
        assertThat(template).isNull();
        assertThat(notes).doesNotContainKeys(NOT_SEND_EMAIL, RESET_CREDENTIAL_USER_CHOSEN);
    }

    @Test
    @DisplayName("首次代理登录保留原生选中的用户，并展示带重置验证码类型的自定义表单")
    void brokerKeepsUserAndShowsPhoneForm() {
        notes.put(AbstractIdpAuthenticator.EXISTING_USER_INFO, new ExistingUserInfo(sam.getId(), "email", EMAIL).serialize());

        reset.authenticate(context);

        assertThat(selected).isSameAs(sam);
        assertThat(results).endsWith(FlowStatus.CHALLENGE);
        assertThat(template).isEqualTo(PHONE_RESET_CREDENTIAL_TPL);
        assertThat(codeKind).isEqualTo("reset-credential");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("代理登录预选账户在表单展示后被删除，提交其他用户名或号码时不查询账户、不校验验证码")
    void deletedBrokerUserCannotBeReplaced(boolean byPhone) {
        notes.put(AbstractIdpAuthenticator.EXISTING_USER_INFO, new ExistingUserInfo("other", "username", "other").serialize());
        reset.authenticate(context);
        assertThat(selected.getId()).isEqualTo("other");
        selected = null;
        results.clear();
        userLookups.clear();
        notes.put(NOT_SEND_EMAIL, "");
        if (byPhone) {
            submitPhone(PHONE, "123456");
        } else {
            data.putSingle("username", "sam");
        }

        reset.action(context);

        assertFork(null);
        assertThat(userLookups).isEmpty();
        assertThat(codeChecks).isEmpty();
    }

    @Test
    @DisplayName("非代理登录预选的账户消失后，即使再次展示表单也不能按其他号码重新选人")
    void deletedUserRemainsLockedAcrossChallenges() {
        selected = user("other", true);
        reset.authenticate(context);
        selected = null;
        reset.authenticate(context);
        results.clear();
        submitPhone(PHONE, "123456");

        reset.action(context);

        assertFork(null);
        assertThat(userLookups).isEmpty();
        assertThat(codeChecks).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "disabled", "sam", EMAIL})
    @DisplayName("已有用户时，未知账户、禁用账户或其他账户都只返回邮件已发送提示")
    void invalidSelectionForksWithoutChangingUser(String username) {
        UserModel original = user("other", true);
        selected = original;
        data.putSingle("username", username);
        notes.put(NOT_SEND_EMAIL, "");

        reset.action(context);

        assertFork(original);
        assertThat(codeChecks).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {PHONE, UNKNOWN_PHONE})
    @DisplayName("已有用户时，其他账户的号码和未知号码均不校验验证码，也不继续重置")
    void otherPhoneForksBeforeCheckingCode(String number) {
        UserModel original = user("other", true);
        selected = original;
        submitPhone(number, "123456");

        reset.action(context);

        assertFork(original);
        assertThat(codeChecks).isEmpty();
    }

    @Test
    @DisplayName("已选账户被禁用时，即使提交本人号码和有效验证码也不消费验证码或跳过邮件")
    void disabledUserForksBeforeCheckingCode() {
        selected = disabled;
        phoneOwner = disabled;
        submitPhone(PHONE, "123456");
        notes.put(NOT_SEND_EMAIL, "");

        reset.action(context);

        assertFork(disabled);
        assertThat(codeChecks).isEmpty();
    }

    @Test
    @DisplayName("已有用户提交本人号码但验证码错误时，不能带着已有用户进入后续步骤")
    void wrongCodeWithSelectedUserForks() {
        selected = sam;
        submitPhone(PHONE, "wrong");

        reset.action(context);

        assertFork(sam);
        assertThat(codeChecks).containsExactly(sam);
        assertThat(event.getEvent().getError()).isEqualTo(Errors.INVALID_USER_CREDENTIALS);
        assertThat(event.getEvent().getUserId()).isEqualTo(sam.getId());
        assertThat(event.getEvent().getDetails()).isNullOrEmpty();
    }

    private void assertFork(UserModel original) {
        assertThat(results).containsExactly(FlowStatus.FORK);
        assertThat(message).isEqualTo(Messages.EMAIL_SENT);
        assertThat(selected).isSameAs(original);
        assertThat(notes).doesNotContainKeys(NOT_SEND_EMAIL, RESET_CREDENTIAL_USER_CHOSEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {UNKNOWN_PHONE, "invalid", PHONE})
    @DisplayName("未选用户时，未知号码、非法号码和错误验证码都停留在自定义重置表单")
    void invalidPhoneAttemptStaysOnForm(String number) {
        submitPhone(number, "wrong");
        notes.put(NOT_SEND_EMAIL, "");
        notes.put(ATTEMPTED_USERNAME, "previous");

        reset.action(context);

        assertThat(results).containsExactly(FlowStatus.FORCE_CHALLENGE);
        assertThat(template).isEqualTo(PHONE_RESET_CREDENTIAL_TPL);
        assertThat(message).isEqualTo(Messages.INVALID_USER);
        assertThat(selected).isNull();
        assertThat(notes).doesNotContainKeys(NOT_SEND_EMAIL, RESET_CREDENTIAL_USER_CHOSEN);
        assertThat(codeChecks).hasSize(PHONE.equals(number) ? 1 : 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("短信重置只在本人号码的重置验证码通过后标记已选用户并跳过邮件")
    void validCodeSkipsEmail(boolean alreadySelected) {
        if (alreadySelected) {
            selected = user("sam", true);
        }
        reset.authenticate(context);
        assertThat(results).endsWith(FlowStatus.CHALLENGE);
        results.clear();
        submitPhone(PHONE, "123456");

        reset.action(context);

        assertThat(results).containsExactly(FlowStatus.SUCCESS);
        assertThat(selected.getId()).isEqualTo(sam.getId());
        assertThat(codeChecks).containsExactly(sam);
        assertThat(notes).containsEntry(RESET_CREDENTIAL_USER_CHOSEN, "true");
        assertThat(new ResetCredentialEmailWithPhone().configuredFor(context)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"sam", EMAIL})
    @DisplayName("用户名或邮箱命中时优先走邮件，去除首尾空白，不消费短信验证码或沿用跳过邮件标记")
    void usernameAndEmailRequireEmailVerification(String username) {
        notes.put(NOT_SEND_EMAIL, "");
        data.putSingle("username", " " + username + " ");
        submitPhone(PHONE, "123456");

        reset.action(context);

        assertThat(results).containsExactly(FlowStatus.SUCCESS);
        assertThat(selected).isSameAs(sam);
        assertThat(notes).containsEntry(RESET_CREDENTIAL_USER_CHOSEN, "true").containsEntry(ATTEMPTED_USERNAME, username);
        assertThat(new ResetCredentialEmailWithPhone().configuredFor(context)).isTrue();
        assertThat(codeChecks).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "disabled"})
    @DisplayName("未选用户时，未知或禁用的用户名交由原生邮件步骤统一处理，不选中账户")
    void unknownOrDisabledUsernameContinuesWithoutUser(String username) {
        data.putSingle("username", username);
        notes.put(NOT_SEND_EMAIL, "");

        reset.action(context);

        assertThat(results).containsExactly(FlowStatus.SUCCESS);
        assertThat(selected).isNull();
        assertThat(notes).doesNotContainKeys(NOT_SEND_EMAIL, RESET_CREDENTIAL_USER_CHOSEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  \t "})
    @DisplayName("空用户名或纯空白用户名只重绘表单，不把失败计给上次登录的账户")
    void blankUsernameDoesNotPenalizePreviousLogin(String username) {
        notes.put(ATTEMPTED_USERNAME, "previous");
        data.putSingle("username", username);

        reset.action(context);

        assertThat(results).containsExactly(FlowStatus.FORCE_CHALLENGE);
        assertThat(template).isEqualTo(PHONE_RESET_CREDENTIAL_TPL);
        assertThat(message).isEqualTo(Messages.MISSING_USERNAME);
        assertThat(userLookups).isEmpty();
        assertThat(codeChecks).isEmpty();
    }

    @Test
    @DisplayName("过长用户名在查询前被拒绝，不把失败计给上次登录的账户")
    void oversizedUsernameIsRejected() {
        notes.put(ATTEMPTED_USERNAME, "previous");
        data.putSingle("username", "x".repeat(Validation.MAX_USERNAME_LENGTH + 1));

        reset.action(context);

        assertThat(results).containsExactly(FlowStatus.FORCE_CHALLENGE);
        assertThat(template).isEqualTo(PHONE_RESET_CREDENTIAL_TPL);
        assertThat(message).isEqualTo(Messages.INVALID_USER);
        assertThat(userLookups).isEmpty();
    }

    private void submitPhone(String number, String code) {
        data.putSingle(PhoneConstants.FIELD_AREA_CODE, "+86");
        data.putSingle(PhoneConstants.FIELD_PHONE_NUMBER, number);
        data.putSingle(PhoneConstants.FIELD_VERIFICATION_CODE, code);
    }

    private static UserModel user(String id, boolean enabled) {
        return stub(UserModel.class, (proxy, method, args) -> switch (method.getName()) {
            case "getId", "getUsername" -> id;
            case "isEnabled" -> enabled;
            case "getAttributeStream" -> PhoneConstants.USER_ATTRIBUTE_FIELD_PHONE_NUMBER_VERIFIED.equals(args[0])
                    ? Stream.of("true") : Stream.empty();
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    private final UserProvider users = stub(UserProvider.class, (proxy, method, args) -> {
        userLookups.add(method.getName());
        return switch (method.getName()) {
            case "getUserById", "getUserByUsername" -> switch ((String) args[1]) {
                case "sam" -> sam;
                case "other" -> user("other", true);
                case "disabled" -> disabled;
                default -> null;
            };
            case "getUserByEmail" -> EMAIL.equals(args[1]) ? sam : null;
            case "searchForUserByUserAttributeStream" -> ("+86 " + PHONE).equals(args[2]) ? Stream.of(phoneOwner) : Stream.empty();
            default -> throw new UnsupportedOperationException(method.getName());
        };
    });
    private final TokenCodeService codes = stub(TokenCodeService.class, (proxy, method, args) -> {
        assertThat(method.getName()).isEqualTo("validateCode");
        codeChecks.add((UserModel) args[0]);
        assertThat(((PhoneNumber) args[1]).getFullPhoneNumber()).isEqualTo("+86 " + PHONE);
        assertThat(args[3]).isEqualTo(TokenCodeType.RESET);
        return "123456".equals(args[2]);
    });
    private final AuthenticationSessionModel authSession = stub(AuthenticationSessionModel.class,
            (proxy, method, args) -> switch (method.getName()) {
                case "getAuthNote" -> notes.get((String) args[0]);
                case "setAuthNote" -> notes.put((String) args[0], (String) args[1]);
                case "removeAuthNote" -> notes.remove((String) args[0]);
                default -> throw new UnsupportedOperationException(method.getName());
            });
    private final RealmModel realm = stub(RealmModel.class, (proxy, method, args) -> switch (method.getName()) {
        case "isLoginWithEmailAllowed" -> true;
        case "isEventsEnabled" -> false;
        case "getEventsListenersStream" -> Stream.empty();
        case "getId", "getName" -> "realm";
        default -> throw new UnsupportedOperationException(method.getName());
    });
    private final KeycloakSession session = stub(KeycloakSession.class, (proxy, method, args) -> switch (method.getName()) {
        case "users" -> users;
        case "getKeycloakSessionFactory" -> stub(KeycloakSessionFactory.class, (p, m, a) -> Stream.empty());
        case "getProvider" -> {
            if (args[0] == ConfigService.class) yield null;
            if (args[0] == CookieProvider.class) yield stub(CookieProvider.class, (p, m, a) -> null);
            if (args[0] == TokenCodeService.class) yield codes;
            throw new UnsupportedOperationException(args[0].toString());
        }
        default -> throw new UnsupportedOperationException(method.getName());
    });
    private final EventBuilder event = new EventBuilder(realm, session) {
        @Override
        public EventBuilder clone() {
            return this;
        }

        @Override
        public void error(String error) {
            getEvent().setError(error);
        }
    };
    private final LoginFormsProvider form = stub(LoginFormsProvider.class, (proxy, method, args) -> {
        switch (method.getName()) {
            case "setError" -> message = (String) args[0];
            case "setAttribute" -> {
                if ("verificationCodeKind".equals(args[0])) codeKind = (String) args[1];
            }
            case "createForm" -> {
                template = (String) args[0];
                return null;
            }
            case "createPasswordReset" -> { return null; }
            default -> throw new UnsupportedOperationException(method.getName());
        }
        return proxy;
    });
    private final HttpRequest request = stub(HttpRequest.class, (proxy, method, args) -> data);
    private final AuthenticationFlowContext context = stub(AuthenticationFlowContext.class, (proxy, method, args) ->
            switch (method.getName()) {
                case "getAuthenticationSession" -> authSession;
                case "getHttpRequest" -> request;
                case "getEvent" -> event;
                case "getRealm" -> realm;
                case "getSession" -> session;
                case "getUser" -> selected;
                case "setUser" -> selected = (UserModel) args[0];
                case "form" -> form;
                case "getStatus" -> results.get(results.size() - 1);
                case "challenge" -> results.add(FlowStatus.CHALLENGE);
                case "success" -> results.add(FlowStatus.SUCCESS);
                case "forceChallenge" -> results.add(FlowStatus.FORCE_CHALLENGE);
                case "forkWithSuccessMessage" -> {
                    message = ((FormMessage) args[0]).getMessage();
                    yield results.add(FlowStatus.FORK);
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> type.getSimpleName();
                    default -> handler.invoke(proxy, method, args);
                }));
    }
}
