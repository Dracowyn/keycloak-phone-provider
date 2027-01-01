package cc.coopersoft.keycloak.phone.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dasniko.testcontainers.keycloak.KeycloakContainer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.utility.MountableFile;

import java.io.File;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 2.2.0 安全修复的回归测试，在真实 Keycloak 容器中验证：
 * <ul>
 *   <li>伪造 / 他人的 {@code SMS_OTP_ANSWERED} Cookie 不能跳过短信第二因子，合法签发的 Cookie 仍可免验证；</li>
 *   <li>Everybody 直授流程中同一验证码不能重放；</li>
 *   <li>连续输错 5 次只作废当前验证码，不清空重发冷却；</li>
 *   <li>注册表单 validate 阶段只校验不消费，其他字段出错时验证码仍可用，注册成功后号码被标记为已验证；</li>
 *   <li>首次配置短信 MFA：无号码用户可绑定新号码，已有已验证号码的用户不能借此换号；</li>
 *   <li>号码绑定 / 解绑接口只认 Bearer，跨站带身份 Cookie 的请求被拒；签发客户端不在白名单内的令牌被拒；</li>
 *   <li>并发错误猜测绕不过输错上限，并发发送绕不过重发冷却；</li>
 *   <li>请求号码先校验再规范化：逗号列表、重复区号前缀等被拒，区号变体共用同一个冷却；
 *   验证码被成功消费后可以立即重发。</li>
 *   <li>手机号 + 密码登录：执行器没有配置时不开启，用户名优先，失败不泄露号码主人的用户名，
 *   暴力破解计数覆盖用户名与号码两条路径。</li>
 *   <li>开启 passkeys 后手机号登录页渲染 WebAuthn conditional UI，passkey 提交失败与短信分支错误重绘都保留；
 *   忘记密码流程选中的用户不会带到登录页；关闭 passkeys 时行为不变。</li>
 *   <li>已有 SSO 会话 + prompt=login 重新登录时锁定前一步的用户，密码、号码 + 密码、短信分支都不能换成其他账户；
 *   纯短信表单 Phone Credit Login Form 同样锁定。</li>
 *   <li>短信登录的「记住我」只在 realm 开启时生效。</li>
 * </ul>
 */
class SecurityFixesIT {

    private static final String DEFAULT_IMAGE = "quay.io/keycloak/keycloak:26.8.4";
    private static final String REALM = "sec";
    private static final String CLIENT_ID = "it-app";
    /** 只挂 {@code auth-phone-password-login-form} 的客户端，浏览器与直授都走「手机号 + 密码」。 */
    private static final String PHONE_CLIENT_ID = "it-phone-app";
    private static final String PHONE_BROWSER_FLOW = "phone-password-browser";
    private static final String PHONE_DIRECT_FLOW = "phone-password-direct";
    /** 浏览器流程同样只挂 {@code auth-phone-password-login-form}，但执行器没有配置，即默认行为。 */
    private static final String PHONE_DEFAULT_CLIENT_ID = "it-phone-default-app";
    private static final String PHONE_DEFAULT_BROWSER_FLOW = "phone-password-browser-default";
    /** 浏览器流程带 {@code auth-cookie}，用于复现「已有 SSO 会话 + prompt=login 重新登录」。 */
    private static final String SSO_CLIENT_ID = "it-phone-sso-app";
    private static final String SSO_BROWSER_FLOW = "phone-sso-browser";
    /** 浏览器流程带 {@code auth-cookie}，表单只有纯短信的 {@code auth-phone-login-form}。 */
    private static final String SMS_SSO_CLIENT_ID = "it-phone-sms-sso-app";
    private static final String SMS_SSO_BROWSER_FLOW = "phone-sms-sso-browser";
    /** realm 的暴力破解阈值：连续失败这么多次后临时锁定。其他用例的同一用户失败次数都低于它。 */
    private static final int FAILURE_FACTOR = 3;
    /** 等失败计数到达期望值的上限。 */
    private static final Duration NUM_FAILURES_TIMEOUT = Duration.ofSeconds(5);
    /** 失败计数到达期望值后继续观察的时长：重复计数或不该计的尝试若晚到，会在这段时间内显现。 */
    private static final Duration NUM_FAILURES_SETTLE = Duration.ofMillis(1500);
    private static final Duration NUM_FAILURES_POLL_INTERVAL = Duration.ofMillis(200);
    /** 号码写接口默认白名单里唯一的客户端：Keycloak 自带的账户中心。 */
    private static final String ACCOUNT_CONSOLE = "account-console";
    private static final String REDIRECT_URI = "http://localhost/cb";
    /** passkey 用例的专属号码，不与共享账户共用，避免暴力破解计数相互影响。 */
    private static final String PASSKEY_PHONE = "19900000001";
    /** 重新登录用例的专属号码，避免验证码与频控和其他用例相互影响。 */
    private static final String SSO_PHONE = "19900000002";
    /** 纯短信表单重新登录用例：tina 先登录拿 SSO，uma 是不能被换成的另一个账户。 */
    private static final String SMS_RELOGIN_PHONE = "19900000003";
    private static final String SMS_RELOGIN_OTHER_PHONE = "19900000004";
    /** 「记住我」用例：realm 关闭时 vera 登录，开启时 wade 登录。 */
    private static final String REMEMBER_OFF_PHONE = "19900000005";
    private static final String REMEMBER_ON_PHONE = "19900000006";
    private static final String REMEMBER_ME_COOKIE = "KEYCLOAK_REMEMBER_ME";
    private static final String COOKIE_NAME = "SMS_OTP_ANSWERED";
    private static final Pattern CODE_IN_LOG = Pattern.compile(">>>\\s*([0-9]{4,8})");
    private static final Pattern FORM_ACTION = Pattern.compile("<form[^>]*action=\"([^\"]+)\"");
    private static final Pattern RESET_LINK = Pattern.compile("href=\"([^\"]*reset-credentials[^\"]*)\"");
    private static final Pattern TAB_ID = Pattern.compile("[?&]tab_id=([^&]+)");
    private static final Pattern AUTH_CODE = Pattern.compile("[?&]code=([^&#]+)");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String EVIL_ORIGIN = "https://evil.example";
    /** 并发用例的请求数：与审查实测时的并发度一致。 */
    private static final int CONCURRENT_GUESSES = 40;
    private static final int CONCURRENT_SENDS = 20;
    /** 单条验证码允许的最多比对次数，与 TokenCodeServiceImpl.MAX_VERIFICATION_ATTEMPTS 一致。 */
    private static final int MAX_VERIFICATION_ATTEMPTS = 5;
    /** 发送成功后占位保留的秒数，与 PhoneMessageServiceImpl 一致；测试按它加余量等待。 */
    private static final int SEND_RESERVATION_AFTER_SUCCESS_SECONDS = 5;

    private static KeycloakContainer keycloak;

    @BeforeAll
    static void startKeycloak() throws Exception {
        keycloak = new KeycloakContainer(System.getProperty("keycloak.image", DEFAULT_IMAGE))
                .withProviderLibsFrom(locateProviderJars())
                // 各用例共享测试容器出口，单独验证会话维度；IP 额度由 PhoneProviderIT 覆盖。
                .withEnv("KC_SPI_PHONE_PROVIDER_CONFIG_SEND_IP_LIMIT", "100")
                .withEnv("KC_SPI_PHONE_PROVIDER_CONFIG_SEND_SESSION_LIMIT", "2")
                .withCopyFileToContainer(MountableFile.forClasspathResource("areacode.json"), "/areacode.json")
                .withCopyFileToContainer(MountableFile.forClasspathResource("theme/phone-it"),
                        "/opt/keycloak/themes/phone-it")
                .withStartupTimeout(Duration.ofMinutes(5));
        keycloak.start();
        importRealm();
    }

    @AfterAll
    static void stopKeycloak() {
        if (keycloak != null) {
            keycloak.stop();
        }
    }

    // ---------- 短信 MFA 免验证 Cookie ----------

    @Test
    @DisplayName("伪造的 SMS_OTP_ANSWERED Cookie 不能跳过短信 OTP")
    void forgedCookieDoesNotSkipSmsOtp() throws Exception {
        Browser browser = new Browser();
        browser.addCookie(COOKIE_NAME, "anything");

        HttpResponse<String> afterPassword = browser.loginWithPassword("alice", "alice-pass");

        assertThat(afterPassword.statusCode())
                .as("伪造 Cookie 时应停在短信验证码页面，实际: %s", describe(afterPassword))
                .isEqualTo(200);
        assertThat(afterPassword.body()).contains("kc-sms-otp-form");
    }

    @Test
    @DisplayName("合法签发的 Cookie 可免验证，但不能给其他用户使用")
    void issuedCookieIsBoundToUser() throws Exception {
        // bob 完成一次完整的密码 + 短信登录，拿到签名 Cookie
        Browser bobBrowser = new Browser();
        int logMark = keycloak.getLogs().length();
        HttpResponse<String> otpPage = bobBrowser.loginWithPassword("bob", "bob-pass");
        assertThat(otpPage.body()).as("应进入短信验证码页面: %s", describe(otpPage)).contains("kc-sms-otp-form");
        String code = awaitCodeFromLog(logMark);
        assertThat(code).isNotNull();

        HttpResponse<String> done = bobBrowser.submitForm(otpPage.body(), Map.of("smsCode", code));
        assertThat(done.statusCode()).as("正确验证码应完成登录: %s", describe(done)).isEqualTo(302);
        assertThat(done.headers().firstValue("Location").orElse("")).startsWith(REDIRECT_URI).contains("code=");

        String issued = extractSetCookie(done, COOKIE_NAME);
        assertThat(issued).as("应签发 JWS 形式的 Cookie").isNotNull().matches("[^.]+\\.[^.]+\\.[^.]+");

        // 新浏览器只带这枚 Cookie：bob 再次登录应跳过短信
        Browser bobAgain = new Browser();
        bobAgain.addCookie(COOKIE_NAME, issued);
        HttpResponse<String> skipped = bobAgain.loginWithPassword("bob", "bob-pass");
        assertThat(skipped.statusCode()).as("本人 Cookie 应跳过短信: %s", describe(skipped)).isEqualTo(302);
        assertThat(skipped.headers().firstValue("Location").orElse("")).startsWith(REDIRECT_URI);

        // carol 拿 bob 的 Cookie 不能跳过
        Browser carol = new Browser();
        carol.addCookie(COOKIE_NAME, issued);
        HttpResponse<String> carolPage = carol.loginWithPassword("carol", "carol-pass");
        assertThat(carolPage.statusCode()).as("他人 Cookie 不应生效: %s", describe(carolPage)).isEqualTo(200);
        assertThat(carolPage.body()).contains("kc-sms-otp-form");
    }

    // ---------- 验证码一次性消费 ----------

    @Test
    @DisplayName("Everybody 直授流程中同一验证码不能重放")
    void everybodyFlowCodeCannotBeReplayed() throws Exception {
        String phone = "13900000004";
        int logMark = keycloak.getLogs().length();
        assertThat(sendAuthenticationCode(phone).statusCode()).isEqualTo(200);
        String code = awaitCodeFromLog(logMark);
        assertThat(code).isNotNull();

        HttpResponse<String> first = phoneGrant(phone, code);
        assertThat(first.statusCode()).as("首次提交应签发令牌: %s", first.body()).isEqualTo(200);
        assertThat(JSON.readTree(first.body()).has("access_token")).isTrue();

        HttpResponse<String> replay = phoneGrant(phone, code);
        assertThat(replay.statusCode()).as("重放应被拒绝: %s", replay.body()).isEqualTo(401);
    }

    // ---------- 手机号 + 密码 ----------

    @Test
    @DisplayName("直授：已验证号码可作为用户名换取令牌，错误密码与未知用户、未使用的号码响应一致")
    void directGrantAcceptsPhoneAsUsername() throws Exception {
        String phone = "13800138000";
        HttpResponse<String> granted = passwordGrant(PHONE_CLIENT_ID, phone, "judy-pass");
        assertThat(granted.statusCode()).as("号码 + 正确密码应签发令牌: %s", granted.body()).isEqualTo(200);
        assertThat(JSON.readTree(granted.body()).path("access_token").asText()).isNotEmpty();

        HttpResponse<String> wrongPassword = passwordGrant(PHONE_CLIENT_ID, phone, "wrong-pass");
        assertThat(wrongPassword.statusCode()).as("号码 + 错误密码: %s", wrongPassword.body()).isEqualTo(400);
        assertThat(JSON.readTree(wrongPassword.body()).path("error").asText()).isEqualTo("invalid_grant");

        HttpResponse<String> unknown = passwordGrant(PHONE_CLIENT_ID, "no-such-account", "wrong-pass");
        assertThat(unknown.statusCode()).as("未知用户: %s", unknown.body()).isEqualTo(400);
        assertThat(JSON.readTree(wrongPassword.body())).as("错误密码的错误体应与未知用户完全一致")
                .isEqualTo(JSON.readTree(unknown.body()));

        HttpResponse<String> unusedNumber = passwordGrant(PHONE_CLIENT_ID, "13800138999", "wrong-pass");
        assertThat(unusedNumber.statusCode()).as("合法但没有账户的号码: %s", unusedNumber.body()).isEqualTo(400);
        assertThat(JSON.readTree(wrongPassword.body())).as("错误密码的错误体应与没有账户的号码完全一致")
                .isEqualTo(JSON.readTree(unusedNumber.body()));
    }

    @Test
    @DisplayName("浏览器：登录页账号填已验证号码 + 正确密码可以登录")
    void browserAcceptsPhoneAsUsername() throws Exception {
        Browser browser = new Browser();
        HttpResponse<String> done = browser.loginWithPassword(PHONE_CLIENT_ID, "13800138000", "judy-pass");
        assertThat(done.statusCode()).as("号码 + 正确密码应完成登录: %s", describe(done)).isEqualTo(302);
        assertThat(done.headers().firstValue("Location").orElse("")).startsWith(REDIRECT_URI).contains("code=");
    }

    @Test
    @DisplayName("浏览器：号码 + 错误密码后失败页与忘记密码页都不出现号码主人的用户名")
    void failedPhoneLoginDoesNotLeakUsernameToResetPage() throws Exception {
        Browser browser = new Browser();
        HttpResponse<String> failed = browser.loginWithPassword(PHONE_CLIENT_ID, "13800138000", "wrong-pass");
        assertThat(failed.statusCode()).as("错误密码应停留在登录页: %s", describe(failed)).isEqualTo(200);
        assertThat(failed.body()).as("错误密码应提示凭据无效，不能重置成空白登录页或显示真实用户名")
                .contains("Invalid username or password.").doesNotContain("judy");

        Matcher resetLink = RESET_LINK.matcher(failed.body());
        assertThat(resetLink.find()).as("登录页应包含忘记密码链接: %s", describe(failed)).isTrue();
        HttpResponse<String> reset = browser.get(resetLink.group(1).replace("&amp;", "&"));
        assertThat(reset.statusCode()).as("忘记密码页: %s", describe(reset)).isEqualTo(200);
        assertThat(reset.body()).as("不应预填号码主人的用户名").doesNotContain("judy");
    }

    @Test
    @DisplayName("浏览器：执行器没有 phoneAsUsername 配置时不接受号码 + 密码，用户名登录不受影响")
    void phoneAsUsernameIsOffWithoutConfig() throws Exception {
        HttpResponse<String> byPhone = new Browser()
                .loginWithPassword(PHONE_DEFAULT_CLIENT_ID, "13800138000", "judy-pass");
        assertThat(byPhone.statusCode()).as("默认关闭时号码不能当账号: %s", describe(byPhone)).isEqualTo(200);

        HttpResponse<String> byUsername = new Browser().loginWithPassword(PHONE_DEFAULT_CLIENT_ID, "judy", "judy-pass");
        assertThat(byUsername.statusCode()).as("用户名 + 密码应完成登录: %s", describe(byUsername)).isEqualTo(302);
        assertThat(byUsername.headers().firstValue("Location").orElse("")).startsWith(REDIRECT_URI).contains("code=");
    }

    @Test
    @DisplayName("暴力破解：用户名与号码两条路径的错误密码都计数，空密码不计，登录成功后清零")
    void bruteForceCountsBothPathsAndSuccessClears() throws Exception {
        String userId = findUser("liam").get("id").asText();
        String phone = "13800138001";

        assertThat(new Browser().loginWithPassword(PHONE_CLIENT_ID, "liam", "wrong-pass").statusCode()).isEqualTo(200);
        assertThat(awaitStableNumFailures(userId, 1)).as("用户名 + 错误密码应只计一次").isEqualTo(1);

        assertThat(new Browser().loginWithPassword(PHONE_CLIENT_ID, phone, "").statusCode()).isEqualTo(200);
        assertThat(new Browser().loginWithPassword(PHONE_CLIENT_ID, phone, "wrong-pass").statusCode()).isEqualTo(200);
        assertThat(awaitStableNumFailures(userId, 2)).as("号码 + 错误密码应只计一次，空密码不计").isEqualTo(2);

        HttpResponse<String> done = new Browser().loginWithPassword(PHONE_CLIENT_ID, phone, "liam-pass");
        assertThat(done.statusCode()).as("未达阈值时号码 + 正确密码应完成登录: %s", describe(done)).isEqualTo(302);
        assertThat(awaitStableNumFailures(userId, 0)).as("登录成功后计数应清零").isEqualTo(0);
    }

    @Test
    @DisplayName("暴力破解：号码路径连续输错达到阈值后锁定，锁定期间正确密码也不能登录且不再计数")
    void bruteForceLocksAccountOnPhonePath() throws Exception {
        String userId = findUser("mia").get("id").asText();
        String phone = "13800138002";
        for (int i = 0; i < FAILURE_FACTOR; i++) {
            assertThat(new Browser().loginWithPassword(PHONE_CLIENT_ID, phone, "wrong-pass").statusCode())
                    .isEqualTo(200);
        }
        assertThat(awaitStableNumFailures(userId, FAILURE_FACTOR)).isEqualTo(FAILURE_FACTOR);
        assertThat(bruteForceStatus(userId).path("disabled").asBoolean()).as("应被临时锁定").isTrue();

        HttpResponse<String> byPhone = new Browser().loginWithPassword(PHONE_CLIENT_ID, phone, "mia-pass");
        assertThat(byPhone.statusCode()).as("锁定期间号码 + 正确密码: %s", describe(byPhone)).isEqualTo(200);
        HttpResponse<String> byUsername = new Browser().loginWithPassword(PHONE_CLIENT_ID, "mia", "mia-pass");
        assertThat(byUsername.statusCode()).as("锁定期间用户名 + 正确密码: %s", describe(byUsername)).isEqualTo(200);
        assertThat(awaitStableNumFailures(userId, FAILURE_FACTOR)).as("锁定期间的尝试不计数")
                .isEqualTo(FAILURE_FACTOR);
    }

    @Test
    @DisplayName("用户名优先：账号输入既是某账户的用户名又是另一账户的已验证号码时，登录的是用户名那个账户")
    void usernameTakesPrecedenceOverPhone() throws Exception {
        String number = "13800138003";
        HttpResponse<String> owner = new Browser().loginWithPassword(PHONE_CLIENT_ID, number, number + "-pass");
        assertThat(owner.statusCode()).as("用户名账户的密码应完成登录: %s", describe(owner)).isEqualTo(302);
        assertThat(loggedInUsername(PHONE_CLIENT_ID, owner)).isEqualTo(number);

        HttpResponse<String> phoneOwner = new Browser().loginWithPassword(PHONE_CLIENT_ID, number, "nora-pass");
        assertThat(phoneOwner.statusCode()).as("号码主人的密码不应生效: %s", describe(phoneOwner)).isEqualTo(200);
    }

    // ---------- passkey ----------

    @Test
    @DisplayName("passkeys：手机号登录页渲染 conditional UI，号码 + 错误密码重绘后仍在")
    void phoneLoginFormRendersPasskeyConditionalUi() throws Exception {
        boolean original = passkeysEnabled();
        try {
            setPasskeysEnabled(true);
            Browser browser = new Browser();
            HttpResponse<String> loginPage = browser.openLoginPage(PHONE_CLIENT_ID);
            assertThat(loginPage.statusCode()).as("登录页: %s", describe(loginPage)).isEqualTo(200);
            assertHasPasskeyConditionalUi(loginPage.body());

            // 号码分支在重绘错误页时还没有确定用户，conditional UI 应该保留
            HttpResponse<String> failed = browser.submitForm(loginPage.body(),
                    Map.of("username", PASSKEY_PHONE, "password", "wrong-pass"));
            assertThat(failed.statusCode()).as("错误密码应停留在登录页: %s", describe(failed)).isEqualTo(200);
            assertHasPasskeyConditionalUi(failed.body());
        } finally {
            setPasskeysEnabled(original);
        }
    }

    @Test
    @DisplayName("passkeys：伪造的 passkey 错误提交重绘带错误提示的登录页，不是 500，也没有登录成功")
    void passkeyErrorSubmissionRedrawsLoginForm() throws Exception {
        boolean original = passkeysEnabled();
        try {
            setPasskeysEnabled(true);
            Browser browser = new Browser();
            HttpResponse<String> loginPage = browser.openLoginPage(PHONE_CLIENT_ID);
            assertThat(loginPage.statusCode()).as("登录页: %s", describe(loginPage)).isEqualTo(200);

            // 页面上的 passkey 表单失败时会把隐藏字段连同 error 一起 POST 回来
            HttpResponse<String> failed = browser.submitForm(loginPage.body(), Map.of(
                    "clientDataJSON", "",
                    "authenticatorData", "",
                    "signature", "",
                    "credentialId", "",
                    "userHandle", "",
                    "error", "NotAllowedError"));
            assertThat(failed.statusCode()).as("passkey 错误提交应重绘登录页: %s", describe(failed)).isEqualTo(200);
            assertHasPasskeyConditionalUi(failed.body());
            assertThat(failed.body()).as("应显示 passkey 错误提示")
                    .contains("kc-feedback-text")
                    .contains("Passkey operation was not allowed");
        } finally {
            setPasskeysEnabled(original);
        }
    }

    @Test
    @DisplayName("passkeys 关闭时登录页不渲染 conditional UI")
    void passkeysDisabledDoesNotRenderConditionalUi() throws Exception {
        boolean original = passkeysEnabled();
        try {
            setPasskeysEnabled(false);
            HttpResponse<String> page = new Browser().openLoginPage(PHONE_CLIENT_ID);
            assertThat(page.statusCode()).as("登录页: %s", describe(page)).isEqualTo(200);
            assertNoPasskeyConditionalUi(page.body());
        } finally {
            setPasskeysEnabled(original);
        }
    }

    @Test
    @DisplayName("passkeys：短信登录缺验证码重绘的登录页仍带 conditional UI")
    void smsLoginErrorKeepsPasskeyConditionalUi() throws Exception {
        boolean original = passkeysEnabled();
        try {
            setPasskeysEnabled(true);
            Browser browser = new Browser();
            HttpResponse<String> loginPage = browser.openLoginPage(PHONE_CLIENT_ID);
            assertThat(loginPage.statusCode()).as("登录页: %s", describe(loginPage)).isEqualTo(200);

            // 短信登录分支：号码合法但没有验证码，应重绘登录页
            HttpResponse<String> redrawn = browser.submitForm(loginPage.body(), Map.of(
                    "loginType", "phone",
                    "phoneNumber", PASSKEY_PHONE));
            assertThat(redrawn.statusCode()).as("缺验证码应重绘登录页: %s", describe(redrawn)).isEqualTo(200);
            assertHasPasskeyConditionalUi(redrawn.body());
        } finally {
            setPasskeysEnabled(original);
        }
    }

    @Test
    @DisplayName("passkeys：忘记密码页选中的用户不能带到登录页，登录页仍按未识别用户渲染 conditional UI")
    void resetPasswordUserIsNotRenderedOnLoginPage() throws Exception {
        boolean original = passkeysEnabled();
        try {
            setPasskeysEnabled(true);
            Browser browser = new Browser();
            HttpResponse<String> loginPage = browser.openLoginPage(PHONE_CLIENT_ID);
            Matcher reset = RESET_LINK.matcher(loginPage.body());
            assertThat(reset.find()).as("登录页应包含忘记密码链接: %s", describe(loginPage)).isTrue();
            String resetUrl = reset.group(1).replace("&amp;", "&");
            Matcher tab = TAB_ID.matcher(resetUrl);
            assertThat(tab.find()).as("忘记密码链接应带 tab_id: %s", resetUrl).isTrue();

            HttpResponse<String> resetPage = browser.get(resetUrl);
            assertThat(resetPage.statusCode()).as("忘记密码页: %s", describe(resetPage)).isEqualTo(200);
            assertThat(resetPage.body()).contains("id=\"phone-reset\"");
            HttpResponse<String> submitted = browser.submitForm(resetPage.body(), Map.of("username", "olivia"));
            assertThat(submitted.statusCode()).as("提交忘记密码: %s", describe(submitted)).isEqualTo(200);

            // 用同一个 tab_id 重新进入浏览器流程，等同于从忘记密码流程返回登录页
            HttpResponse<String> backToLogin = browser.get("/realms/" + REALM + "/login-actions/authenticate?client_id="
                    + PHONE_CLIENT_ID + "&tab_id=" + tab.group(1));
            assertThat(backToLogin.statusCode()).as("返回登录页: %s", describe(backToLogin)).isEqualTo(200);
            assertHasPasskeyConditionalUi(backToLogin.body());
            assertThat(backToLogin.body()).as("不能按忘记密码页选中的用户渲染 passkey")
                    .doesNotContain("isUserIdentified : true")
                    .doesNotContain("isUserIdentified: true")
                    .doesNotContain("\"isUserIdentified\":true");
        } finally {
            setPasskeysEnabled(original);
        }
    }

    @Test
    @DisplayName("忘记密码：表单输入错误不增加上一次登录账户的密码失败次数")
    void resetInputErrorsDoNotCountAgainstPreviousLogin() throws Exception {
        String username = "reset-owner";
        String userId = findUser(username).get("id").asText();
        Browser browser = new Browser();
        HttpResponse<String> failed = browser.loginWithPassword(PHONE_CLIENT_ID, username, "wrong-pass");
        assertThat(awaitStableNumFailures(userId, 1)).isEqualTo(1);
        Matcher link = RESET_LINK.matcher(failed.body());
        assertThat(link.find()).as("失败页应有忘记密码链接").isTrue();
        HttpResponse<String> page = browser.get(link.group(1).replace("&amp;", "&"));
        assertThat(page.body()).as("重置页应预填上次尝试的账号").contains("value=\"reset-owner\"");
        for (String input : List.of("", "  ", "a".repeat(1024))) {
            page = browser.submitForm(page.body(), Map.of("username", input));
            assertThat(page.statusCode()).isEqualTo(200);
            assertThat(page.body()).contains("id=\"phone-reset\"");
        }
        assertThat(awaitStableNumFailures(userId, 1)).as("只应计入最初的错误密码").isEqualTo(1);
    }

    @Test
    @DisplayName("忘记密码：已有 SSO 会话时沿用该用户，直接进入邮件步骤")
    void resetWithSsoSkipsPhoneUserSelection() throws Exception {
        Browser browser = loginWithSso("rosa", "rosa-pass");
        HttpResponse<String> page = browser.openLoginPage(PHONE_CLIENT_ID, "prompt=login");
        Matcher reset = RESET_LINK.matcher(page.body());
        assertThat(reset.find()).as("重新登录页应包含忘记密码链接").isTrue();
        HttpResponse<String> result = browser.followLoginActions(browser.get(reset.group(1).replace("&amp;", "&")));
        assertThat(result.statusCode()).as(describe(result)).isEqualTo(200);
        assertThat(result.body()).contains("You should receive an email shortly with further instructions.")
                .doesNotContain("id=\"phone-reset\"");
    }

    // ---------- 重新登录 ----------

    /** 用密码完成一次登录，返回持有 SSO Cookie 的浏览器；不跟随回客户端的重定向。 */
    private static Browser loginWithSso(String username, String password) throws Exception {
        Browser browser = new Browser();
        HttpResponse<String> done = browser.loginWithPassword(SSO_CLIENT_ID, username, password);
        assertThat(done.statusCode()).as("首次登录: %s", describe(done)).isEqualTo(302);
        return browser;
    }

    @Test
    @DisplayName("重新登录：锁定前一步的用户，其他账户的密码不能登录，锁定用户的密码成功")
    void reloginLocksUserFromPreviousStep() throws Exception {
        Browser browser = loginWithSso("peter", "peter-pass");
        HttpResponse<String> page = browser.openLoginPage(SSO_CLIENT_ID, "prompt=login");
        assertThat(page.statusCode()).as("重新登录页: %s", describe(page)).isEqualTo(200);
        assertThat(page.body()).as("应锁定前一步的用户，只显示密码框")
                .doesNotContain("id=\"username\"")
                .doesNotContain("name=\"username\"")
                .contains("id=\"password\"")
                .doesNotContain("kc-registration-container");

        HttpResponse<String> otherAccount = browser.submitForm(page.body(),
                Map.of("username", "quinn", "password", "quinn-pass"));
        assertThat(otherAccount.statusCode()).as("其他账户的密码不能登录: %s", describe(otherAccount)).isEqualTo(200);
        assertThat(otherAccount.headers().firstValue("Location")).as("不应跳回客户端").isEmpty();

        HttpResponse<String> success = browser.submitForm(otherAccount.body(), Map.of("password", "peter-pass"));
        assertThat(success.statusCode()).as("锁定用户的密码应登录成功: %s", describe(success)).isEqualTo(302);
        assertThat(loggedInUsername(SSO_CLIENT_ID, success)).isEqualTo("peter");
    }

    @Test
    @DisplayName("重新登录：先输错一次密码，也不能改用其他账户的号码 + 密码登录")
    void reloginRejectsOtherAccountPhonePassword() throws Exception {
        Browser browser = loginWithSso("rosa", "rosa-pass");
        HttpResponse<String> page = browser.openLoginPage(SSO_CLIENT_ID, "prompt=login");
        assertThat(page.statusCode()).as("重新登录页: %s", describe(page)).isEqualTo(200);

        HttpResponse<String> wrong = browser.submitForm(page.body(), Map.of("password", "wrong-pass"));
        assertThat(wrong.statusCode()).as("错误密码应停留在登录页: %s", describe(wrong)).isEqualTo(200);

        HttpResponse<String> otherAccount = browser.submitForm(wrong.body(), Map.of(
                "username", SSO_PHONE,
                "password", "quinn-pass"));
        assertThat(otherAccount.statusCode()).as("不能换成前一步之外的账户: %s", describe(otherAccount)).isEqualTo(200);
        assertThat(otherAccount.headers().firstValue("Location")).as("不应登录成功").isEmpty();
    }

    @Test
    @DisplayName("重新登录：短信分支不能登录其他账户，且验证码没有被消费")
    void reloginRejectsOtherAccountSmsWithoutConsumingCode() throws Exception {
        Browser browser = loginWithSso("sam", "sam-pass");
        HttpResponse<String> page = browser.openLoginPage(SSO_CLIENT_ID, "prompt=login");
        assertThat(page.statusCode()).as("重新登录页: %s", describe(page)).isEqualTo(200);

        String code = sendCodeAndAwait("login-code", SSO_PHONE);
        HttpResponse<String> rejected = browser.submitForm(page.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", SSO_PHONE,
                "smsCode", code));
        assertThat(rejected.statusCode()).as("不能给前一步之外的账户用短信登录: %s", describe(rejected)).isEqualTo(200);
        assertThat(rejected.headers().firstValue("Location")).as("不应登录成功").isEmpty();
        assertThat(rejected.body()).as("被拒后仍应锁定前一步的用户")
                .doesNotContain("id=\"username\"")
                .doesNotContain("name=\"username\"")
                .doesNotContain("kc-registration-container");

        // 验证码没有被消费：号码主人用同一个验证码可以正常登录
        Browser quinnBrowser = new Browser();
        HttpResponse<String> quinnPage = quinnBrowser.openLoginPage(SSO_CLIENT_ID);
        assertThat(quinnPage.statusCode()).as("quinn 登录页: %s", describe(quinnPage)).isEqualTo(200);
        HttpResponse<String> done = quinnBrowser.submitForm(quinnPage.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", SSO_PHONE,
                "smsCode", code));
        assertThat(done.statusCode()).as("验证码应仍可被号码主人使用: %s", describe(done)).isEqualTo(302);
        assertThat(loggedInUsername(SSO_CLIENT_ID, done)).isEqualTo("quinn");
    }

    @Test
    @DisplayName("重新登录：纯短信表单锁定前一步的用户，其他账户的号码被拒且页面与本人号码验证码出错时相同，"
            + "验证码没有被消费，本人号码照常登录")
    void reloginPhoneLoginFormLocksUserFromPreviousStep() throws Exception {
        Browser browser = loginWithSso("tina", "tina-pass");
        HttpResponse<String> page = browser.openLoginPage(SMS_SSO_CLIENT_ID, "prompt=login");
        assertThat(page.statusCode()).as("重新登录页: %s", describe(page)).isEqualTo(200);
        assertThat(page.body()).as("应锁定前一步的用户")
                .contains("kc-phone-login-form")
                .contains("kc-username-hidden")
                .doesNotContain("kc-registration-container");

        String otherCode = sendCodeAndAwait("login-code", SMS_RELOGIN_OTHER_PHONE);
        HttpResponse<String> rejected = browser.submitForm(page.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", SMS_RELOGIN_OTHER_PHONE,
                "smsCode", otherCode));
        assertThat(rejected.statusCode()).as("不能给前一步之外的账户用短信登录: %s", describe(rejected)).isEqualTo(200);
        assertThat(rejected.headers().firstValue("Location")).as("不应登录成功").isEmpty();
        assertThat(rejected.body()).as("提示与验证码错误相同，且仍锁定前一步的用户")
                .contains("smsCodeMismatch")
                .contains("kc-username-hidden")
                .doesNotContain("kc-registration-container");

        // 号码不属于锁定用户时，页面与本人号码验证码错误、缺验证码时完全相同，看不出号码属于哪个账户
        HttpResponse<String> ownWrongCode = browser.submitForm(rejected.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", SMS_RELOGIN_PHONE,
                "smsCode", "000000"));
        assertThat(ownWrongCode.statusCode()).as("本人号码 + 错误验证码: %s", describe(ownWrongCode)).isEqualTo(200);
        assertThat(pageWithoutFormAction(rejected)).as("其他号码与本人号码验证码错误的页面应相同")
                .isEqualTo(pageWithoutFormAction(ownWrongCode));
        HttpResponse<String> otherNoCode = browser.submitForm(ownWrongCode.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", SMS_RELOGIN_OTHER_PHONE));
        HttpResponse<String> ownNoCode = browser.submitForm(otherNoCode.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", SMS_RELOGIN_PHONE));
        assertThat(otherNoCode.statusCode()).as("其他号码缺验证码: %s", describe(otherNoCode)).isEqualTo(200);
        assertThat(otherNoCode.body()).contains("requireSmsCode");
        assertThat(pageWithoutFormAction(otherNoCode)).as("其他号码与本人号码缺验证码的页面应相同")
                .isEqualTo(pageWithoutFormAction(ownNoCode));

        String ownCode = sendCodeAndAwait("login-code", SMS_RELOGIN_PHONE);
        HttpResponse<String> success = browser.submitForm(ownNoCode.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", SMS_RELOGIN_PHONE,
                "smsCode", ownCode));
        assertThat(success.statusCode()).as("本人号码应重新登录成功: %s", describe(success)).isEqualTo(302);
        assertThat(loggedInUsername(SMS_SSO_CLIENT_ID, success)).isEqualTo("tina");

        // 首次登录不锁定；验证码没有被消费：号码主人用同一个验证码可以正常登录
        Browser umaBrowser = new Browser();
        HttpResponse<String> umaPage = umaBrowser.openLoginPage(SMS_SSO_CLIENT_ID);
        assertThat(umaPage.statusCode()).as("uma 登录页: %s", describe(umaPage)).isEqualTo(200);
        assertThat(umaPage.body()).as("首次登录不锁定")
                .doesNotContain("kc-username-hidden")
                .contains("kc-registration-container");
        HttpResponse<String> done = umaBrowser.submitForm(umaPage.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", SMS_RELOGIN_OTHER_PHONE,
                "smsCode", otherCode));
        assertThat(done.statusCode()).as("验证码应仍可被号码主人使用: %s", describe(done)).isEqualTo(302);
        assertThat(loggedInUsername(SMS_SSO_CLIENT_ID, done)).isEqualTo("uma");
    }

    /** 页面去掉表单提交地址（每次渲染带不同的 session_code）后的内容，用于比较两次重绘是否相同。 */
    private static String pageWithoutFormAction(HttpResponse<String> page) {
        return page.body().replaceAll("action=\"[^\"]*\"", "action=\"\"");
    }

    // ---------- 记住我 ----------

    @Test
    @DisplayName("短信登录带 rememberMe=on：realm 关闭「记住我」时会话不是 remember-me，开启时是")
    void smsLoginRememberMeFollowsRealmSetting() throws Exception {
        boolean original = realmBoolean("rememberMe");
        try {
            setRealmBoolean("rememberMe", false);
            HttpResponse<String> off = smsLoginWithRememberMe(REMEMBER_OFF_PHONE);
            assertThat(off.statusCode()).as("realm 关闭时短信登录: %s", describe(off)).isEqualTo(302);
            assertThat(extractSetCookie(off, REMEMBER_ME_COOKIE)).as("不应下发记住用户名的 Cookie").isNullOrEmpty();
            assertThat(sessionRememberMe("vera")).as("会话不应是 remember-me").containsOnly(false);

            setRealmBoolean("rememberMe", true);
            HttpResponse<String> on = smsLoginWithRememberMe(REMEMBER_ON_PHONE);
            assertThat(on.statusCode()).as("realm 开启时短信登录: %s", describe(on)).isEqualTo(302);
            assertThat(extractSetCookie(on, REMEMBER_ME_COOKIE)).as("应下发记住用户名的 Cookie").isNotEmpty();
            assertThat(sessionRememberMe("wade")).as("会话应是 remember-me").containsOnly(true);
        } finally {
            setRealmBoolean("rememberMe", original);
        }
    }

    /** 新浏览器用纯短信表单登录并勾选「记住我」，返回登录成功的跳转（或失败页）。 */
    private static HttpResponse<String> smsLoginWithRememberMe(String phone) throws Exception {
        Browser browser = new Browser();
        HttpResponse<String> page = browser.openLoginPage(SMS_SSO_CLIENT_ID);
        assertThat(page.statusCode()).as("登录页: %s", describe(page)).isEqualTo(200);
        String code = sendCodeAndAwait("login-code", phone);
        return browser.submitForm(page.body(), Map.of(
                "loginType", "phone",
                "phoneNumber", phone,
                "smsCode", code,
                "rememberMe", "on"));
    }

    /** 用户当前全部会话的 {@code rememberMe}；没有会话时断言失败。 */
    private static List<Boolean> sessionRememberMe(String username) throws Exception {
        String userId = findUser(username).get("id").asText();
        JsonNode sessions = JSON.readTree(adminGet("/admin/realms/" + REALM + "/users/" + userId + "/sessions",
                adminToken()).body());
        assertThat(sessions).as("%s 应有登录会话", username).isNotEmpty();
        List<Boolean> result = new ArrayList<>();
        for (JsonNode session : sessions) {
            result.add(session.path("rememberMe").asBoolean(false));
        }
        return result;
    }

    // ---------- 频控 ----------

    @Test
    @DisplayName("连续输错 5 次作废验证码但保留重发冷却")
    void maxFailedAttemptsKeepsResendCooldown() throws Exception {
        String phone = "13900000005";
        int logMark = keycloak.getLogs().length();
        assertThat(sendAuthenticationCode(phone).statusCode()).isEqualTo(200);
        String code = awaitCodeFromLog(logMark);
        assertThat(code).isNotNull();
        assertThat(sendAuthenticationCode(phone).statusCode()).as("冷却期内重发").isEqualTo(429);

        String wrong = code.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            assertThat(phoneGrant(phone, wrong).statusCode()).isEqualTo(401);
        }

        assertThat(phoneGrant(phone, code).statusCode()).as("输错 5 次后正确验证码也应作废").isEqualTo(401);
        HttpResponse<String> resend = sendAuthenticationCode(phone);
        assertThat(resend.statusCode()).as("冷却不应被清空: %s", resend.body()).isEqualTo(429);
    }

    @Test
    @DisplayName("输错 5 次作废全部未过期验证码，更早发出的验证码不会重新生效")
    void maxFailedAttemptsExpiresOlderCodesToo() throws Exception {
        String phone = "13900000010";
        int logMark = keycloak.getLogs().length();
        assertThat(sendAuthenticationCode(phone).statusCode()).isEqualTo(200);
        String older = awaitCodeFromLog(logMark);
        assertThat(older).isNotNull();

        // 等 dummy 的 60 秒重发冷却结束，再发第二条；第一条仍在 300 秒有效期内
        Thread.sleep(Duration.ofSeconds(61).toMillis());
        logMark = keycloak.getLogs().length();
        HttpResponse<String> second = sendAuthenticationCode(phone);
        assertThat(second.statusCode()).as("冷却结束后重发: %s", second.body()).isEqualTo(200);
        String latest = awaitCodeFromLog(logMark);
        assertThat(latest).isNotNull();

        String wrong = Stream.of("000000", "111111", "222222")
                .filter(c -> !c.equals(older) && !c.equals(latest)).findFirst().orElseThrow();
        for (int i = 0; i < 5; i++) {
            assertThat(phoneGrant(phone, wrong).statusCode()).isEqualTo(401);
        }

        assertThat(phoneGrant(phone, older).statusCode()).as("更早的验证码不应重新生效").isEqualTo(401);
        assertThat(phoneGrant(phone, latest).statusCode()).as("最新验证码已作废").isEqualTo(401);
    }

    // ---------- 注册表单 ----------

    @Test
    @DisplayName("注册表单：其他字段出错不消费验证码，成功后号码已验证且用户数据完整")
    void registrationConsumesCodeOnlyOnSuccess() throws Exception {
        String phone = "13900000006";
        int logMark = keycloak.getLogs().length();
        HttpResponse<String> sent = sendCode("registration-code", phone);
        assertThat(sent.statusCode()).as("发送注册验证码: %s", sent.body()).isEqualTo(200);
        String code = awaitCodeFromLog(logMark);
        assertThat(code).isNotNull();

        Browser browser = new Browser();
        String registrationUrl = "/realms/" + REALM + "/protocol/openid-connect/registrations?client_id=" + CLIENT_ID
                + "&response_type=code&scope=openid&redirect_uri="
                + URLEncoder.encode(REDIRECT_URI, StandardCharsets.UTF_8);
        HttpResponse<String> page = browser.get(registrationUrl);
        assertThat(page.statusCode()).as("注册页: %s", describe(page)).isEqualTo(200);

        Map<String, String> fields = new LinkedHashMap<>(Map.of(
                "username", "frank", "email", "frank@example.com", "firstName", "frank", "lastName", "it",
                "password", "frank-pass-1", "areaCode", "86", "phoneNumber", phone, "smsCode", code));
        fields.put("password-confirm", "mismatch");
        HttpResponse<String> invalid = browser.submitForm(page.body(), fields);
        assertThat(invalid.statusCode()).as("密码确认不一致应停留在注册页: %s", describe(invalid)).isEqualTo(200);

        fields.put("password-confirm", "frank-pass-1");
        HttpResponse<String> done = browser.submitForm(invalid.body(), fields);
        assertThat(done.statusCode()).as("验证码未被前一次提交消费，应注册成功: %s", describe(done)).isEqualTo(302);
        assertThat(done.headers().firstValue("Location").orElse("")).startsWith(REDIRECT_URI);

        String token = adminToken();
        JsonNode users = JSON.readTree(adminGet("/admin/realms/" + REALM + "/users?exact=true&username=frank", token).body());
        assertThat(users).hasSize(1);
        JsonNode frank = users.get(0);
        assertThat(frank.path("attributes").path("phoneNumber").get(0).asText()).isEqualTo("+86 " + phone);
        assertThat(frank.path("attributes").path("phoneNumberVerified").get(0).asText()).isEqualTo("true");
        assertThat(frank.get("email").asText()).isEqualTo("frank@example.com");

        JsonNode credentials = JSON.readTree(
                adminGet("/admin/realms/" + REALM + "/users/" + frank.get("id").asText() + "/credentials", token).body());
        assertThat(credentials.findValuesAsText("type")).contains("password");
    }

    // ---------- 首次配置短信 MFA ----------

    @Test
    @DisplayName("首次配置短信 MFA：无号码用户验证码通过后绑定号码并创建凭据")
    void configureSmsOtpBindsPhoneForUserWithoutNumber() throws Exception {
        String phone = "13900000007";
        Browser browser = new Browser();
        HttpResponse<String> configPage = browser.followLoginActions(browser.loginWithPassword("grace", "grace-pass"));
        assertThat(configPage.body()).as("应进入短信 MFA 配置页: %s", describe(configPage))
                .contains("kc-sms-otp-config-form");

        int logMark = keycloak.getLogs().length();
        assertThat(sendCode("verification-code", phone).statusCode()).isEqualTo(200);
        String code = awaitCodeFromLog(logMark);
        assertThat(code).isNotNull();

        String wrong = code.equals("000000") ? "111111" : "000000";
        HttpResponse<String> rejected = browser.submitForm(configPage.body(),
                Map.of("areaCode", "86", "phoneNumber", phone, "smsCode", wrong));
        assertThat(rejected.statusCode()).isEqualTo(200);
        assertThat(rejected.body()).contains("kc-sms-otp-config-form").contains("kc-error");

        HttpResponse<String> done = browser.submitForm(rejected.body(),
                Map.of("areaCode", "86", "phoneNumber", phone, "smsCode", code));
        assertThat(done.statusCode()).as("正确验证码应完成配置: %s", describe(done)).isEqualTo(302);
        assertThat(done.headers().firstValue("Location").orElse("")).startsWith(REDIRECT_URI);

        JsonNode grace = findUser("grace");
        assertThat(grace.path("attributes").path("phoneNumber").get(0).asText()).isEqualTo("+86 " + phone);
        assertThat(grace.path("attributes").path("phoneNumberVerified").get(0).asText()).isEqualTo("true");
        assertThat(credentialTypes(grace)).contains("phone-otp");
    }

    @Test
    @DisplayName("首次配置短信 MFA：已有已验证号码的用户不能换成其他号码，用原号码可完成配置")
    void configureSmsOtpKeepsExistingVerifiedNumber() throws Exception {
        String own = "13900000008";
        String other = "13900000009";
        Browser browser = new Browser();
        HttpResponse<String> configPage = browser.followLoginActions(browser.loginWithPassword("henry", "henry-pass"));
        assertThat(configPage.body()).as("应进入短信 MFA 配置页: %s", describe(configPage))
                .contains("kc-sms-otp-config-form");

        int logMark = keycloak.getLogs().length();
        assertThat(sendCode("verification-code", other).statusCode()).isEqualTo(200);
        String otherCode = awaitCodeFromLog(logMark);
        assertThat(otherCode).isNotNull();

        HttpResponse<String> rejected = browser.submitForm(configPage.body(),
                Map.of("areaCode", "86", "phoneNumber", other, "smsCode", otherCode));
        assertThat(rejected.statusCode()).isEqualTo(200);
        assertThat(rejected.body()).contains("smsOtpPhoneNumberMismatch");

        JsonNode unchanged = findUser("henry");
        assertThat(unchanged.path("attributes").path("phoneNumber").get(0).asText()).isEqualTo("+86 " + own);
        assertThat(credentialTypes(unchanged)).doesNotContain("phone-otp");

        logMark = keycloak.getLogs().length();
        assertThat(sendCode("verification-code", own).statusCode()).isEqualTo(200);
        String ownCode = awaitCodeFromLog(logMark);
        HttpResponse<String> done = browser.submitForm(rejected.body(),
                Map.of("areaCode", "86", "phoneNumber", own, "smsCode", ownCode));
        assertThat(done.statusCode()).as("原号码应完成配置: %s", describe(done)).isEqualTo(302);
        assertThat(credentialTypes(findUser("henry"))).contains("phone-otp");
    }

    // ---------- 号码绑定接口只认 Bearer ----------

    @Test
    @DisplayName("update-profile 与 unset：只带身份 Cookie 的跨站写请求被拒（401），号码不变")
    void phoneWritesRejectIdentityCookie() throws Exception {
        Browser browser = loginWithSms("kate", "kate-pass");
        assertThat(browser.cookies).containsKey("KEYCLOAK_IDENTITY");
        String attacker = "13900000023";
        String code = sendCodeAndAwait("verification-code", attacker);

        HttpResponse<String> update = browser.send(crossSitePost("/update-profile",
                form(Map.of("areaCode", "86", "phoneNumber", attacker, "smsCode", code))));
        assertThat(update.statusCode()).as("Cookie 不应被认作登录身份: %s", update.body()).isEqualTo(401);
        assertThat(JSON.readTree(update.body()).get("code").asText()).isEqualTo("AUTHENTICATION_REQUIRED");

        HttpResponse<String> unset = browser.send(crossSitePost("/update-profile/unset", ""));
        assertThat(unset.statusCode()).as("解绑也不认 Cookie: %s", unset.body()).isEqualTo(401);

        JsonNode kate = findUser("kate");
        assertThat(kate.path("attributes").path("phoneNumber").get(0).asText()).isEqualTo("+86 13900000011");
        assertThat(kate.path("attributes").path("phoneNumberVerified").get(0).asText()).isEqualTo("true");
    }

    @Test
    @DisplayName("update-profile：白名单内客户端（account-console）签发的 Bearer 请求成功，号码换绑并标记为已验证")
    void phoneWriteAcceptsBearerToken() throws Exception {
        String own = "13900000021";
        // Everybody 直授为新号码自动开户，用户名即号码；令牌由默认白名单内的 account-console 签发
        HttpResponse<String> grant = phoneGrant(ACCOUNT_CONSOLE, own, sendCodeAndAwait("authentication-code", own));
        assertThat(grant.statusCode()).as("取用户令牌: %s", grant.body()).isEqualTo(200);
        String accessToken = JSON.readTree(grant.body()).get("access_token").asText();
        String target = "13900000022";
        String code = sendCodeAndAwait("verification-code", target);

        HttpResponse<String> update = http().send(crossSitePost("/update-profile",
                        form(Map.of("areaCode", "86", "phoneNumber", target, "smsCode", code)))
                        .header("Authorization", "Bearer " + accessToken).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(update.statusCode()).as("Bearer 应通过认证: %s", update.body()).isEqualTo(204);

        JsonNode user = findUser(own);
        assertThat(user.path("attributes").path("phoneNumber").get(0).asText()).isEqualTo("+86 " + target);
        assertThat(user.path("attributes").path("phoneNumberVerified").get(0).asText()).isEqualTo("true");
    }

    @Test
    @DisplayName("update-profile 与 unset：白名单外客户端签发的 Bearer 被拒（403 CLIENT_NOT_ALLOWED），先于请求体解析，号码不变")
    void phoneWritesRejectNonWhitelistedClient() throws Exception {
        String own = "13900000024";
        HttpResponse<String> grant = phoneGrant(own, sendCodeAndAwait("authentication-code", own));
        assertThat(grant.statusCode()).as("取 it-app 签发的用户令牌: %s", grant.body()).isEqualTo(200);
        String bearer = "Bearer " + JSON.readTree(grant.body()).get("access_token").asText();
        String attacker = "13900000025";
        String code = sendCodeAndAwait("verification-code", attacker);

        HttpResponse<String> update = http().send(crossSitePost("/update-profile",
                        form(Map.of("areaCode", "86", "phoneNumber", attacker, "smsCode", code)))
                        .header("Authorization", bearer).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(update.statusCode()).as("it-app 不在白名单内: %s", update.body()).isEqualTo(403);
        assertThat(JSON.readTree(update.body()).get("code").asText()).isEqualTo("CLIENT_NOT_ALLOWED");

        // 非法 JSON 也返回 403 而不是 400：白名单检查先于请求体解析
        HttpResponse<String> json = http().send(HttpRequest.newBuilder(uri("/realms/" + REALM + "/sms/update-profile"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", bearer)
                        .POST(HttpRequest.BodyPublishers.ofString("{not json")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(json.statusCode()).as("JSON 入口: %s", json.body()).isEqualTo(403);
        assertThat(JSON.readTree(json.body()).get("code").asText()).isEqualTo("CLIENT_NOT_ALLOWED");

        HttpResponse<String> unset = http().send(crossSitePost("/update-profile/unset", "")
                        .header("Authorization", bearer).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(unset.statusCode()).as("解绑入口: %s", unset.body()).isEqualTo(403);
        assertThat(JSON.readTree(unset.body()).get("code").asText()).isEqualTo("CLIENT_NOT_ALLOWED");

        JsonNode user = findUser(own);
        assertThat(user.path("attributes").path("phoneNumber").get(0).asText()).isEqualTo("+86 " + own);
        assertThat(user.path("attributes").path("phoneNumberVerified").get(0).asText()).isEqualTo("true");
    }

    // ---------- 并发 ----------

    @Test
    @DisplayName("并发提交错误验证码绕不过 5 次上限：实际比对不超过 5 次，之后正确验证码也被拒")
    void concurrentWrongCodesCannotBypassAttemptLimit() throws Exception {
        for (String phone : List.of("13900000031", "13900000032")) {
            String code = sendCodeAndAwait("authentication-code", phone);
            String wrong = code.equals("000000") ? "111111" : "000000";
            int logMark = keycloak.getLogs().length();

            List<Integer> statuses = concurrently(CONCURRENT_GUESSES, () -> phoneGrant(phone, wrong).statusCode());
            assertThat(statuses).as("错误验证码不应签发令牌").doesNotContain(200);

            // 每次比对失败服务端记一行。不加锁时并发请求读到同一个 attempts 各自比对，行数远超上限，
            // 最终 attempts 却仍可能 ≥ 5，只看「之后正确码被拒」区分不了修复前后
            Thread.sleep(1000);
            String failedComparison = "number ending " + phone.substring(phone.length() - 4) + " mismatched";
            long comparisons = keycloak.getLogs().substring(logMark).lines()
                    .filter(line -> line.contains(failedComparison)).count();
            assertThat(comparisons).as("并发 %d 个错误猜测实际比对次数", CONCURRENT_GUESSES)
                    .isLessThanOrEqualTo(MAX_VERIFICATION_ATTEMPTS);

            HttpResponse<String> correct = phoneGrant(phone, code);
            assertThat(correct.statusCode()).as("并发输错 %d 次后正确验证码也应作废: %s", CONCURRENT_GUESSES,
                    correct.body()).isEqualTo(401);
        }
    }

    @Test
    @DisplayName("同一号码并发发送只成功一次，其余按冷却中返回 429")
    void concurrentSendsHonourResendCooldown() throws Exception {
        for (String phone : List.of("13900000041", "13900000042")) {
            List<Integer> statuses = concurrently(CONCURRENT_SENDS,
                    () -> sendCode("verification-code", phone).statusCode());
            assertThat(statuses).as("并发发送结果").containsOnly(200, 429);
            assertThat(statuses.stream().filter(status -> status == 200).count())
                    .as("冷却期内只能发出一条: %s", statuses).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("登录前同一认证会话换号码受限，新浏览器不受影响")
    void sendsShareRootAuthenticationSessionLimit() throws Exception {
        Browser browser = new Browser();
        assertThat(browser.openLoginPage(PHONE_CLIENT_ID).statusCode()).isEqualTo(200);
        assertThat(browser.cookies).containsKey("AUTH_SESSION_ID");
        assertThat(browser.sendSms(0).statusCode()).isEqualTo(200);
        assertThat(browser.sendSms(1).statusCode()).isEqualTo(200);
        HttpResponse<String> denied = browser.sendSms(2);
        assertThat(denied.statusCode()).as(denied.body()).isEqualTo(429);
        assertThat(JSON.readTree(denied.body()).path("code").asText()).isEqualTo("SMS_SEND_LIMIT_EXCEEDED");
        Browser other = new Browser();
        assertThat(other.openLoginPage(PHONE_CLIENT_ID).statusCode()).isEqualTo(200);
        assertThat(other.sendSms(2).statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("登录后发码按已认证的 SSO 会话计数，无需登录流程 Cookie")
    void signedInSendsUseUserSessionLimit() throws Exception {
        Browser browser = loginWithSso("peter", "peter-pass");
        assertThat(browser.cookies).containsKey("KEYCLOAK_IDENTITY");
        browser.cookies.remove("AUTH_SESSION_ID");
        assertThat(browser.sendSms(3).statusCode()).isEqualTo(200);
        assertThat(browser.sendSms(4).statusCode()).isEqualTo(200);
        HttpResponse<String> denied = browser.sendSms(5);
        assertThat(denied.statusCode()).as(denied.body()).isEqualTo(429);
        assertThat(JSON.readTree(denied.body()).path("code").asText()).isEqualTo("SMS_SEND_LIMIT_EXCEEDED");
    }

    // ---------- 号码输入与发送占位 ----------

    @Test
    @DisplayName("请求号码先校验再规范化：逗号列表、重复区号前缀、换行被拒且不发短信，区号变体共用冷却")
    void invalidPhoneNumbersRejectedAndVariantsShareCooldown() throws Exception {
        String phone = "13900000050";
        int logMark = keycloak.getLogs().length();
        for (String invalid : List.of("13900000070,13900000071", "008613900000050", "+8613900000050",
                "1390000\n0050")) {
            HttpResponse<String> resp = sendCode("verification-code", "86", invalid);
            assertThat(resp.statusCode()).as("%s: %s", invalid, resp.body()).isEqualTo(400);
            assertThat(JSON.readTree(resp.body()).path("code").asText()).isEqualTo("PHONE_NUMBER_INVALID");
        }
        HttpResponse<String> resendQuery = http().send(HttpRequest.newBuilder(uri("/realms/" + REALM
                        + "/sms/verification-code/resend-expires?areaCode=86&phoneNumber=1390000%0AERROR"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(resendQuery.statusCode()).as("重发查询同样校验: %s", resendQuery.body()).isEqualTo(400);

        assertThat(sendCode("verification-code", "86", phone).statusCode()).isEqualTo(200);
        assertThat(awaitCodeFromLog(logMark)).as("合法号码应发出").isNotNull();
        for (String areaVariant : List.of("0086", "+86", " 086 ")) {
            HttpResponse<String> variant = sendCode("verification-code", areaVariant, phone);
            assertThat(variant.statusCode()).as("区号 %s 应与 86 共用冷却: %s", areaVariant, variant.body())
                    .isEqualTo(429);
        }
        assertThat(CODE_IN_LOG.matcher(keycloak.getLogs().substring(logMark)).results().count())
                .as("被拒的请求都不应调用短信服务商").isEqualTo(1);
    }

    @Test
    @DisplayName("验证码被成功消费后不再被发送占位挡住，冷却期内即可重发")
    void resendAllowedRightAfterCodeConsumed() throws Exception {
        String phone = "13900000051";
        String code = sendCodeAndAwait("authentication-code", phone);
        HttpResponse<String> grant = phoneGrant(phone, code);
        assertThat(grant.statusCode()).as("Everybody 直授应消费验证码: %s", grant.body()).isEqualTo(200);

        // 冷却是 60 秒；占位只撑过发送那次提交，消费后最多等这么久加余量就能重发
        long deadline = System.nanoTime()
                + TimeUnit.SECONDS.toNanos(SEND_RESERVATION_AFTER_SUCCESS_SECONDS + 5L);
        HttpResponse<String> resend = sendAuthenticationCode(phone);
        while (resend.statusCode() != 200 && System.nanoTime() < deadline) {
            Thread.sleep(500);
            resend = sendAuthenticationCode(phone);
        }
        assertThat(resend.statusCode()).as("消费后应能重发: %s", resend.body()).isEqualTo(200);
    }

    private static JsonNode findUser(String username) throws Exception {
        JsonNode users = JSON.readTree(adminGet("/admin/realms/" + REALM + "/users?exact=true&username=" + username,
                adminToken()).body());
        assertThat(users).hasSize(1);
        return users.get(0);
    }

    private static List<String> credentialTypes(JsonNode user) throws Exception {
        return JSON.readTree(adminGet("/admin/realms/" + REALM + "/users/" + user.get("id").asText() + "/credentials",
                adminToken()).body()).findValuesAsText("type");
    }

    /** 管理端暴力破解状态：{@code numFailures}、{@code disabled} 等。 */
    private static JsonNode bruteForceStatus(String userId) throws Exception {
        return JSON.readTree(adminGet("/admin/realms/" + REALM + "/attack-detection/brute-force/users/" + userId,
                adminToken()).body());
    }

    /**
     * 轮询失败计数，等它到达期望值后再观察 {@link #NUM_FAILURES_SETTLE}，确认没有晚到的计数。
     * 观察期内计数一变就返回变化后的值，让断言失败；始终没到期望值时返回超时前最后读到的值。
     */
    private static int awaitStableNumFailures(String userId, int expected) throws Exception {
        long deadline = System.nanoTime() + NUM_FAILURES_TIMEOUT.toNanos();
        int actual = numFailures(userId);
        while (actual != expected && System.nanoTime() < deadline) {
            Thread.sleep(NUM_FAILURES_POLL_INTERVAL.toMillis());
            actual = numFailures(userId);
        }
        if (actual != expected) {
            return actual;
        }
        long settleEnd = System.nanoTime() + NUM_FAILURES_SETTLE.toNanos();
        while (System.nanoTime() < settleEnd) {
            Thread.sleep(NUM_FAILURES_POLL_INTERVAL.toMillis());
            actual = numFailures(userId);
            if (actual != expected) {
                return actual;
            }
        }
        return actual;
    }

    private static int numFailures(String userId) throws Exception {
        return bruteForceStatus(userId).path("numFailures").asInt();
    }

    /** 用登录成功后回调地址里的授权码换取令牌，返回令牌里的用户名。 */
    private static String loggedInUsername(String clientId, HttpResponse<String> redirect) throws Exception {
        Matcher code = AUTH_CODE.matcher(redirect.headers().firstValue("Location").orElse(""));
        assertThat(code.find()).as("回调地址应带授权码: %s", describe(redirect)).isTrue();
        HttpResponse<String> tokens = http().send(HttpRequest.newBuilder(uri("/realms/" + REALM + "/protocol/openid-connect/token"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form(Map.of(
                                "grant_type", "authorization_code",
                                "client_id", clientId,
                                "code", URLDecoder.decode(code.group(1), StandardCharsets.UTF_8),
                                "redirect_uri", REDIRECT_URI))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(tokens.statusCode()).as("授权码换令牌: %s", tokens.body()).isEqualTo(200);
        String payload = JSON.readTree(tokens.body()).path("access_token").asText().split("\\.")[1];
        return JSON.readTree(Base64.getUrlDecoder().decode(payload)).path("preferred_username").asText();
    }

    // ---------- realm setup ----------

    private static void importRealm() throws Exception {
        // 开启暴力破解。quickLoginCheckMilliSeconds 设为 1 毫秒，关掉「两次失败间隔过短即锁定一分钟」，
        // 否则相邻用例对同一用户的偶发失败会锁住账户
        String realm = """
                {
                  "realm": "%1$s",
                  "enabled": true,
                  "sslRequired": "none",
                  "loginTheme": "phone-it",
                  "browserFlow": "sms-browser",
                  "resetPasswordAllowed": true,
                  "resetCredentialsFlow": "phone-reset",
                  "bruteForceProtected": true,
                  "failureFactor": %3$d,
                  "waitIncrementSeconds": 60,
                  "quickLoginCheckMilliSeconds": 1,
                  "registrationAllowed": true,
                  "registrationFlow": "phone-registration",
                  "requiredActions": [{
                    "alias": "CONFIGURE_SMS_OTP", "name": "Configure SMS OTP", "providerId": "CONFIGURE_SMS_OTP",
                    "enabled": true, "defaultAction": false, "priority": 100, "config": {}
                  }],
                  "directGrantFlow": "everybody-direct",
                  "clients": [{
                    "clientId": "%2$s",
                    "publicClient": true,
                    "standardFlowEnabled": true,
                    "directAccessGrantsEnabled": true,
                    "redirectUris": ["http://localhost/*"]
                  }, {
                    "clientId": "it-phone-app",
                    "publicClient": true,
                    "standardFlowEnabled": true,
                    "directAccessGrantsEnabled": true,
                    "redirectUris": ["http://localhost/*"]
                  }, {
                    "clientId": "it-phone-default-app",
                    "publicClient": true,
                    "standardFlowEnabled": true,
                    "redirectUris": ["http://localhost/*"]
                  }, {
                    "clientId": "it-phone-sso-app",
                    "publicClient": true,
                    "standardFlowEnabled": true,
                    "redirectUris": ["http://localhost/*"]
                  }, {
                    "clientId": "it-phone-sms-sso-app",
                    "publicClient": true,
                    "standardFlowEnabled": true,
                    "redirectUris": ["http://localhost/*"]
                  }],
                  "authenticatorConfig": [
                    {"alias": "phone-as-username", "config": {"phoneAsUsername": "true"}}
                  ],
                  "authenticationFlows": [
                    {
                      "alias": "phone-reset", "providerId": "basic-flow", "topLevel": true, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "reset-credentials-with-phone", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false},
                        {"authenticator": "reset-credential-email", "requirement": "REQUIRED", "priority": 20,
                         "authenticatorFlow": false, "userSetupAllowed": false}
                      ]
                    },
                    {
                      "alias": "sms-browser", "providerId": "basic-flow", "topLevel": true, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "auth-username-password-form", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false},
                        {"authenticator": "sms-otp-authenticator", "requirement": "REQUIRED", "priority": 20,
                         "authenticatorFlow": false, "userSetupAllowed": true}
                      ]
                    },
                    {
                      "alias": "phone-registration", "providerId": "basic-flow", "topLevel": true, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "registration-page-form", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": true, "flowAlias": "phone-registration-form", "userSetupAllowed": false}
                      ]
                    },
                    {
                      "alias": "phone-registration-form", "providerId": "form-flow", "topLevel": false, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "registration-user-creation", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false},
                        {"authenticator": "registration-phone", "requirement": "REQUIRED", "priority": 20,
                         "authenticatorFlow": false, "userSetupAllowed": false},
                        {"authenticator": "registration-password-action", "requirement": "REQUIRED", "priority": 30,
                         "authenticatorFlow": false, "userSetupAllowed": false}
                      ]
                    },
                    {
                      "alias": "everybody-direct", "providerId": "basic-flow", "topLevel": true, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "everybody-phone-authenticator", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false}
                      ]
                    },
                    {
                      "alias": "phone-password-browser", "providerId": "basic-flow", "topLevel": true, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "auth-phone-password-login-form", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false,
                         "authenticatorConfig": "phone-as-username"}
                      ]
                    },
                    {
                      "alias": "phone-password-browser-default", "providerId": "basic-flow", "topLevel": true,
                      "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "auth-phone-password-login-form", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false}
                      ]
                    },
                    {
                      "alias": "phone-password-direct", "providerId": "basic-flow", "topLevel": true, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "direct-grant-validate-username-phone", "requirement": "REQUIRED",
                         "priority": 10, "authenticatorFlow": false, "userSetupAllowed": false},
                        {"authenticator": "direct-grant-validate-password", "requirement": "REQUIRED", "priority": 20,
                         "authenticatorFlow": false, "userSetupAllowed": false}
                      ]
                    },
                    {
                      "alias": "phone-sso-browser", "providerId": "basic-flow", "topLevel": true, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "auth-cookie", "requirement": "ALTERNATIVE", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false},
                        {"authenticator": "phone-sso-forms", "requirement": "ALTERNATIVE", "priority": 20,
                         "authenticatorFlow": true, "flowAlias": "phone-sso-forms", "userSetupAllowed": false}
                      ]
                    },
                    {
                      "alias": "phone-sso-forms", "providerId": "basic-flow", "topLevel": false, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "auth-phone-password-login-form", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false,
                         "authenticatorConfig": "phone-as-username"}
                      ]
                    },
                    {
                      "alias": "phone-sms-sso-browser", "providerId": "basic-flow", "topLevel": true, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "auth-cookie", "requirement": "ALTERNATIVE", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false},
                        {"authenticator": "phone-sms-sso-forms", "requirement": "ALTERNATIVE", "priority": 20,
                         "authenticatorFlow": true, "flowAlias": "phone-sms-sso-forms", "userSetupAllowed": false}
                      ]
                    },
                    {
                      "alias": "phone-sms-sso-forms", "providerId": "basic-flow", "topLevel": false, "builtIn": false,
                      "authenticationExecutions": [
                        {"authenticator": "auth-phone-login-form", "requirement": "REQUIRED", "priority": 10,
                         "authenticatorFlow": false, "userSetupAllowed": false}
                      ]
                    }
                  ],
                  "users": [%4$s]
                }
                """.formatted(REALM, CLIENT_ID, FAILURE_FACTOR, String.join(", ",
                user("alice", "13900000001"), user("bob", "13900000002"), user("carol", "13900000003"),
                user("dave", "13900000004"), user("erin", "13900000005"),
                passwordOnlyUser("grace", null), passwordOnlyUser("henry", "13900000008"),
                user("ivan", "13900000010"), user("kate", "13900000011"),
                passwordOnlyUser("judy", "13800138000"),
                // 暴力破解用例各用一个专用账户，计数与锁定不影响其他用例
                passwordOnlyUser("reset-owner", null),
                passwordOnlyUser("liam", "13800138001"), passwordOnlyUser("mia", "13800138002"),
                // 用户名恰好是 nora 的已验证号码
                passwordOnlyUser("13800138003", null), passwordOnlyUser("nora", "13800138003"),
                // passkey 用例的专属账户，错误密码计数不影响其他用例
                passwordOnlyUser("olivia", PASSKEY_PHONE),
                // 重新登录用例的专属账户：A 用于先登录拿 SSO，quinn 是不能被换成的另一个账户
                passwordOnlyUser("peter", null), passwordOnlyUser("rosa", null), passwordOnlyUser("sam", null),
                passwordOnlyUser("quinn", SSO_PHONE),
                // 纯短信表单重新登录与「记住我」用例的专属账户
                passwordOnlyUser("tina", SMS_RELOGIN_PHONE), passwordOnlyUser("uma", SMS_RELOGIN_OTHER_PHONE),
                passwordOnlyUser("vera", REMEMBER_OFF_PHONE), passwordOnlyUser("wade", REMEMBER_ON_PHONE)));

        HttpResponse<String> resp = http().send(HttpRequest.newBuilder(uri("/admin/realms"))
                        .header("Authorization", "Bearer " + adminToken())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(realm))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).as("导入测试 realm: %s", resp.body()).isEqualTo(201);

        // 允许管理员 REST 读取插件直接写入的 phoneNumber / phoneNumberVerified（未在 User Profile 中声明）
        String token = adminToken();
        ObjectNode profile = (ObjectNode)
                JSON.readTree(adminGet("/admin/realms/" + REALM + "/users/profile", token).body());
        profile.put("unmanagedAttributePolicy", "ADMIN_VIEW");
        HttpResponse<String> updated = http().send(HttpRequest.newBuilder(uri("/admin/realms/" + REALM + "/users/profile"))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(profile.toString()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(updated.statusCode()).as("更新 User Profile: %s", updated.body()).isEqualTo(200);

        // 号码写接口默认只认 account-console 签发的令牌；给它开直授，才能像 it-app 一样用短信直授取令牌
        enableDirectAccessGrants(ACCOUNT_CONSOLE, token);

        // 把「手机号 + 密码」的浏览器 / 直授流程绑到专用客户端，不影响其他用例的 realm 级流程
        bindClientFlows(token, PHONE_CLIENT_ID, Map.of("browser", PHONE_BROWSER_FLOW, "direct_grant", PHONE_DIRECT_FLOW));
        bindClientFlows(token, PHONE_DEFAULT_CLIENT_ID, Map.of("browser", PHONE_DEFAULT_BROWSER_FLOW));
        bindClientFlows(token, SSO_CLIENT_ID, Map.of("browser", SSO_BROWSER_FLOW));
        bindClientFlows(token, SMS_SSO_CLIENT_ID, Map.of("browser", SMS_SSO_BROWSER_FLOW));
    }

    /**
     * 客户端认证流程覆盖用流程 ID 而不是别名，导入后按别名查出 ID 再写入。
     *
     * @param bindings 绑定名（{@code browser} / {@code direct_grant}）到流程别名
     */
    private static void bindClientFlows(String token, String clientId, Map<String, String> bindings) throws Exception {
        Map<String, String> flowIds = new LinkedHashMap<>();
        for (JsonNode flow : JSON.readTree(adminGet("/admin/realms/" + REALM + "/authentication/flows", token).body())) {
            flowIds.put(flow.path("alias").asText(), flow.path("id").asText());
        }

        JsonNode clients = JSON.readTree(
                adminGet("/admin/realms/" + REALM + "/clients?clientId=" + clientId, token).body());
        assertThat(clients).as("realm 中应有客户端 %s", clientId).hasSize(1);
        ObjectNode client = (ObjectNode) clients.get(0);
        ObjectNode overrides = client.putObject("authenticationFlowBindingOverrides");
        for (Map.Entry<String, String> binding : bindings.entrySet()) {
            String flowId = flowIds.get(binding.getValue());
            assertThat(flowId).as("应存在流程 %s", binding.getValue()).isNotNull();
            overrides.put(binding.getKey(), flowId);
        }
        HttpResponse<String> resp = http().send(HttpRequest.newBuilder(
                                uri("/admin/realms/" + REALM + "/clients/" + client.get("id").asText()))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(client.toString()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).as("绑定 %s 的认证流程: %s", clientId, resp.body()).isEqualTo(204);
    }

    private static void enableDirectAccessGrants(String clientId, String token) throws Exception {
        JsonNode clients = JSON.readTree(
                adminGet("/admin/realms/" + REALM + "/clients?clientId=" + clientId, token).body());
        assertThat(clients).as("realm 中应有客户端 %s", clientId).hasSize(1);
        ObjectNode client = (ObjectNode) clients.get(0);
        client.put("directAccessGrantsEnabled", true);
        HttpResponse<String> resp = http().send(HttpRequest.newBuilder(
                                uri("/admin/realms/" + REALM + "/clients/" + client.get("id").asText()))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(client.toString()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).as("开启 %s 直授: %s", clientId, resp.body()).isEqualTo(204);
    }

    private static HttpResponse<String> adminGet(String path, String token) throws Exception {
        return http().send(HttpRequest.newBuilder(uri(path))
                        .header("Authorization", "Bearer " + token)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static boolean passkeysEnabled() throws Exception {
        return realmBoolean("webAuthnPolicyPasswordlessPasskeysEnabled");
    }

    private static void setPasskeysEnabled(boolean enabled) throws Exception {
        setRealmBoolean("webAuthnPolicyPasswordlessPasskeysEnabled", enabled);
    }

    private static boolean realmBoolean(String field) throws Exception {
        return JSON.readTree(adminGet("/admin/realms/" + REALM, adminToken()).body()).path(field).asBoolean(false);
    }

    /** 只改 realm 的一个布尔开关；GET 完整 realm 表示后整份写回，避免部分 PUT 把 CIBA / PAR 等 attributes 重置为默认值。 */
    private static void setRealmBoolean(String field, boolean value) throws Exception {
        String token = adminToken();
        ObjectNode realm = (ObjectNode) JSON.readTree(adminGet("/admin/realms/" + REALM, token).body());
        realm.put(field, value);
        HttpResponse<String> resp = http().send(HttpRequest.newBuilder(uri("/admin/realms/" + REALM))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(realm.toString()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).as("更新 realm 开关 %s: %s", field, resp.body()).isEqualTo(204);
    }

    private static void assertHasPasskeyConditionalUi(String html) {
        assertThat(html).as("登录页应渲染 passkey conditional UI")
                .contains("<form id=\"webauth\"")
                .contains("name=\"authenticatorData\"")
                .contains("autocomplete=\"username webauthn\"")
                .contains("id=\"authenticateWebAuthnButton\"");
    }

    private static void assertNoPasskeyConditionalUi(String html) {
        assertThat(html).as("passkeys 关闭时登录页不应渲染 passkey conditional UI")
                .doesNotContain("id=\"webauth\"")
                .doesNotContain("authenticatorData")
                .doesNotContain("username webauthn");
    }

    private static String user(String username, String phone) {
        return """
                {
                  "username": "%1$s", "enabled": true,
                  "email": "%1$s@example.com", "emailVerified": true, "firstName": "%1$s", "lastName": "it",
                  "attributes": {"phoneNumber": ["+86 %2$s"], "phoneNumberVerified": ["true"]},
                  "credentials": [
                    {"type": "password", "value": "%1$s-pass", "temporary": false},
                    {"type": "phone-otp", "userLabel": "sms",
                     "credentialData": "{\\"areaCode\\":\\"86\\",\\"phoneNumber\\":\\"%2$s\\"}", "secretData": "{}"}
                  ]
                }
                """.formatted(username, phone);
    }

    /** 只有密码凭据、尚未配置短信 MFA 的用户；phone 为 null 表示没有号码，否则为已验证号码。 */
    private static String passwordOnlyUser(String username, String phone) {
        String attributes = phone == null ? "{}"
                : "{\"phoneNumber\": [\"+86 " + phone + "\"], \"phoneNumberVerified\": [\"true\"]}";
        return """
                {
                  "username": "%1$s", "enabled": true,
                  "email": "%1$s@example.com", "emailVerified": true, "firstName": "%1$s", "lastName": "it",
                  "attributes": %2$s,
                  "credentials": [{"type": "password", "value": "%1$s-pass", "temporary": false}]
                }
                """.formatted(username, attributes);
    }

    private static String adminToken() throws Exception {
        HttpResponse<String> resp = http().send(HttpRequest.newBuilder(uri("/realms/master/protocol/openid-connect/token"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form(Map.of(
                                "grant_type", "password",
                                "client_id", "admin-cli",
                                "username", keycloak.getAdminUsername(),
                                "password", keycloak.getAdminPassword()))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode body = JSON.readTree(resp.body());
        return body.get("access_token").asText();
    }

    // ---------- helpers ----------

    private static HttpResponse<String> sendAuthenticationCode(String phone) throws Exception {
        return sendCode("authentication-code", phone);
    }

    private static HttpResponse<String> sendCode(String endpoint, String phone) throws Exception {
        return sendCode(endpoint, "86", phone);
    }

    private static HttpResponse<String> sendCode(String endpoint, String areaCode, String phone) throws Exception {
        return http().send(HttpRequest.newBuilder(uri("/realms/" + REALM + "/sms/" + endpoint))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form(Map.of("areaCode", areaCode, "phoneNumber", phone))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** 发送验证码并从 dummy sender 日志里取回。 */
    private static String sendCodeAndAwait(String endpoint, String phone) throws Exception {
        int logMark = keycloak.getLogs().length();
        HttpResponse<String> sent = sendCode(endpoint, phone);
        assertThat(sent.statusCode()).as("发送 %s 到 %s: %s", endpoint, phone, sent.body()).isEqualTo(200);
        String code = awaitCodeFromLog(logMark);
        assertThat(code).as("应能从日志中捕获验证码").isNotNull();
        return code;
    }

    /** 跨站来源的号码接口表单 POST，路径相对 {@code /realms/{realm}/sms}。 */
    private static HttpRequest.Builder crossSitePost(String smsPath, String body) {
        return HttpRequest.newBuilder(uri("/realms/" + REALM + "/sms" + smsPath))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Origin", EVIL_ORIGIN)
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    /** 完成密码 + 短信两步登录，返回持有登录 Cookie 的浏览器。 */
    private static Browser loginWithSms(String username, String password) throws Exception {
        Browser browser = new Browser();
        int logMark = keycloak.getLogs().length();
        HttpResponse<String> otpPage = browser.loginWithPassword(username, password);
        assertThat(otpPage.body()).as("应进入短信验证码页面: %s", describe(otpPage)).contains("kc-sms-otp-form");
        String code = awaitCodeFromLog(logMark);
        assertThat(code).isNotNull();
        HttpResponse<String> done = browser.submitForm(otpPage.body(), Map.of("smsCode", code));
        assertThat(done.statusCode()).as("正确验证码应完成登录: %s", describe(done)).isEqualTo(302);
        return browser;
    }

    /** 同时放出 {@code count} 个请求（先全部就绪再一起开始），按提交顺序返回结果。 */
    private static <T> List<T> concurrently(int count, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(2, TimeUnit.MINUTES));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static HttpResponse<String> phoneGrant(String phone, String code) throws Exception {
        return phoneGrant(CLIENT_ID, phone, code);
    }

    /** 用户名 / 邮箱 / 手机号 + 密码的直授请求。 */
    private static HttpResponse<String> passwordGrant(String clientId, String username, String password) throws Exception {
        return http().send(HttpRequest.newBuilder(uri("/realms/" + REALM + "/protocol/openid-connect/token"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form(Map.of(
                                "grant_type", "password",
                                "client_id", clientId,
                                "username", username,
                                "password", password))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> phoneGrant(String clientId, String phone, String code) throws Exception {
        return http().send(HttpRequest.newBuilder(uri("/realms/" + REALM + "/protocol/openid-connect/token"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form(Map.of(
                                "grant_type", "password",
                                "client_id", clientId,
                                "areaCode", "86",
                                "phoneNumber", phone,
                                "smsCode", code))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 带独立 Cookie 存储、不自动跟随重定向的浏览器模拟。
     * <p>
     * 手动维护 Cookie：Keycloak 的会话 Cookie 带 {@code Secure}，{@link java.net.CookieManager} 在 http 下不会回传。
     */
    private static final class Browser {
        private final Map<String, String> cookies = new LinkedHashMap<>();
        private final HttpClient client = http();

        void addCookie(String name, String value) {
            cookies.put(name, value);
        }

        HttpResponse<String> sendSms(int index) throws Exception {
            String json = JSON.writeValueAsString(Map.of("areaCode", "86", "phoneNumber", "1390000831" + index));
            return send(HttpRequest.newBuilder(uri("/realms/" + REALM + "/sms/verification-code"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json)));
        }

        HttpResponse<String> get(String path) throws Exception {
            return send(HttpRequest.newBuilder(uri(path)).GET());
        }

        /** 跟随 Keycloak 内部的 login-actions 跳转（如进入必需操作页），不跟随回到客户端的重定向。 */
        HttpResponse<String> followLoginActions(HttpResponse<String> resp) throws Exception {
            String location = resp.headers().firstValue("Location").orElse("");
            while (resp.statusCode() == 302 && location.contains("/login-actions/")) {
                resp = send(HttpRequest.newBuilder(URI.create(location)).GET());
                location = resp.headers().firstValue("Location").orElse("");
            }
            return resp;
        }

        HttpResponse<String> loginWithPassword(String username, String password) throws Exception {
            return loginWithPassword(CLIENT_ID, username, password);
        }

        HttpResponse<String> loginWithPassword(String clientId, String username, String password) throws Exception {
            HttpResponse<String> loginPage = openLoginPage(clientId);
            assertThat(loginPage.statusCode()).as("登录页: %s", describe(loginPage)).isEqualTo(200);
            return submitForm(loginPage.body(), Map.of("username", username, "password", password));
        }

        HttpResponse<String> openLoginPage(String clientId) throws Exception {
            return openLoginPage(clientId, null);
        }

        HttpResponse<String> openLoginPage(String clientId, String extraQuery) throws Exception {
            String authUrl = "/realms/" + REALM + "/protocol/openid-connect/auth?client_id=" + clientId
                    + "&response_type=code&scope=openid&redirect_uri="
                    + URLEncoder.encode(REDIRECT_URI, StandardCharsets.UTF_8)
                    + (extraQuery == null || extraQuery.isEmpty() ? "" : "&" + extraQuery);
            return send(HttpRequest.newBuilder(uri(authUrl)).GET());
        }

        HttpResponse<String> submitForm(String html, Map<String, String> fields) throws Exception {
            Matcher m = FORM_ACTION.matcher(html);
            assertThat(m.find()).as("页面中应有表单: %s", html).isTrue();
            String action = m.group(1).replace("&amp;", "&");
            return send(HttpRequest.newBuilder(URI.create(action))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(fields))));
        }

        private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
            if (!cookies.isEmpty()) {
                request.header("Cookie", cookies.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining("; ")));
            }
            HttpResponse<String> resp = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            for (String header : resp.headers().allValues("Set-Cookie")) {
                String[] pair = header.split(";", 2)[0].split("=", 2);
                if (header.contains("Max-Age=0") || pair.length < 2 || pair[1].isEmpty()) {
                    cookies.remove(pair[0]);
                } else {
                    cookies.put(pair[0], pair[1]);
                }
            }
            return resp;
        }
    }

    private static HttpClient http() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private static String extractSetCookie(HttpResponse<?> resp, String name) {
        Optional<String> header = resp.headers().allValues("Set-Cookie").stream()
                .filter(h -> h.startsWith(name + "="))
                .findFirst();
        return header.map(h -> h.substring(name.length() + 1).split(";", 2)[0]).orElse(null);
    }

    private static String describe(HttpResponse<String> resp) {
        String body = resp.body();
        return resp.statusCode() + " " + resp.headers().firstValue("Location").orElse("")
                + " " + (body.length() > 500 ? body.substring(0, 500) : body);
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    /** 从指定偏移之后的容器日志中轮询捕获 dummy sender 打印的验证码。 */
    private static String awaitCodeFromLog(int fromIndex) throws InterruptedException {
        for (int i = 0; i < 25; i++) {
            String logs = keycloak.getLogs();
            if (logs.length() > fromIndex) {
                Matcher m = CODE_IN_LOG.matcher(logs.substring(fromIndex));
                if (m.find()) {
                    return m.group(1);
                }
            }
            Thread.sleep(200);
        }
        return null;
    }

    private static URI uri(String path) {
        return URI.create(keycloak.getAuthServerUrl() + path);
    }

    private static List<File> locateProviderJars() {
        Path dir = Path.of(System.getProperty("providers.dir", "../target/providers"))
                .toAbsolutePath().normalize();
        List<File> jars = List.of(
                dir.resolve("keycloak-phone-provider.jar").toFile(),
                dir.resolve("keycloak-sms-provider-dummy.jar").toFile());
        for (File jar : jars) {
            if (!jar.isFile()) {
                throw new IllegalStateException(
                        "找不到 provider jar: " + jar + "。请先运行 `mvn -Pit clean package` 构建 provider。");
            }
        }
        return jars;
    }
}
