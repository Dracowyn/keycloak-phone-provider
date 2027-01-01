package cc.coopersoft.keycloak.phone.providers.captcha.recaptcha;

import cc.coopersoft.keycloak.phone.providers.spi.CaptchaService;
import cc.coopersoft.keycloak.phone.providers.spi.CaptchaServiceProviderFactory;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;

public class GoogleRecaptchaServiceProviderFactory implements CaptchaServiceProviderFactory {
    private static final Logger log = Logger.getLogger(GoogleRecaptchaServiceProviderFactory.class);

    private RecaptchaPolicy policy;

    @Override
    public CaptchaService create(KeycloakSession session) {
        return new GoogleRecaptchaServiceImpl(session, policy);
    }

    @Override
    public void init(Config.Scope config) {
        try {
            policy = new RecaptchaPolicy(config);
        } catch (IllegalArgumentException e) {
            // 仍注册服务，防止发送资源把缺配置误判为没有部署验证码。
            policy = null;
            log.errorf("reCAPTCHA 配置错误：%s；修正前人机验证一律不通过", e.getMessage());
        }
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {

    }

    @Override
    public void close() {

    }

    @Override
    public String getId() {
        return "recaptcha";
    }
}
