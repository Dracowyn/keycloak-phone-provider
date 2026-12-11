package cc.coopersoft.keycloak.phone.authentication.authenticators.browser;

import org.keycloak.Config;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.credential.PasswordCredentialModel;
import org.keycloak.provider.ProviderConfigProperty;

import java.util.List;

public class PhoneOrPasswordLoginFormFactory implements AuthenticatorFactory {

    public static final String PROVIDER_ID = "auth-phone-password-login-form";

    /**
     * @deprecated 认证器需要按 session 构造 passkey 认证器，{@link #create(KeycloakSession)} 不再返回本常量，仅保留给外部引用。
     */
    @Deprecated
    public static final PhoneOrPasswordLoginForm SINGLETON = new PhoneOrPasswordLoginForm();

    /**
     * 是否允许把账号输入当手机号登录；未配置执行器配置或缺少该键时按 {@code false} 处理。
     */
    public static final String CONFIG_PHONE_AS_USERNAME = "phoneAsUsername";

    private static final List<ProviderConfigProperty> CONFIG_PROPERTIES;

    static {
        ProviderConfigProperty phoneAsUsername = new ProviderConfigProperty();
        phoneAsUsername.setName(CONFIG_PHONE_AS_USERNAME);
        phoneAsUsername.setLabel("Allow phone number as username");
        phoneAsUsername.setHelpText("用户名和邮箱都找不到账户时，按唯一的已验证手机号查找账户再校验密码");
        phoneAsUsername.setType(ProviderConfigProperty.BOOLEAN_TYPE);
        phoneAsUsername.setDefaultValue("false");
        CONFIG_PROPERTIES = List.of(phoneAsUsername);
    }

    @Override
    public Authenticator create(KeycloakSession session) {
        // passkey 认证器持有 session，不能复用单例
        return new PhoneOrPasswordLoginForm(session);
    }

    @Override
    public void init(Config.Scope config) {

    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {

    }

    @Override
    public void close() {

    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    /**
     * Keycloak 只把 {@code password} / {@code otp} / {@code recovery-authn-codes} 类别的失败计入暴力破解，
     * 原来的 {@code phone} 会让密码分支的失败一律不计数。认证器选择与「换一种方式」按凭据校验器的类型
     * 而不是这个值，短信验证码分支返回的是 {@code CHALLENGE}，不会因此被计数。
     */
    @Override
    public String getReferenceCategory() {
        return PasswordCredentialModel.TYPE;
    }

    @Override
    public boolean isConfigurable() {
        return true;
    }
    public static final AuthenticationExecutionModel.Requirement[] REQUIREMENT_CHOICES = {
            AuthenticationExecutionModel.Requirement.REQUIRED
    };

    @Override
    public AuthenticationExecutionModel.Requirement[] getRequirementChoices() {
        return REQUIREMENT_CHOICES;
    }

    @Override
    public String getDisplayType() {
        return "Phone Or Password Login Form";
    }

    @Override
    public String getHelpText() {
        return "Validates phone credit or password from login form.";
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return CONFIG_PROPERTIES;
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

}
