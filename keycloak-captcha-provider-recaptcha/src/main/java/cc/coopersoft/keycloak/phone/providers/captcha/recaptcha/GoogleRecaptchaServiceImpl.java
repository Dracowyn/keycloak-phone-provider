package cc.coopersoft.keycloak.phone.providers.captcha.recaptcha;

import cc.coopersoft.keycloak.phone.providers.spi.CaptchaService;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.message.BasicNameValuePair;
import org.jboss.logging.Logger;
import org.keycloak.connections.httpclient.HttpClientProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.services.managers.AuthenticationManager;
import org.keycloak.util.JsonSerialization;

import jakarta.ws.rs.core.MultivaluedMap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class GoogleRecaptchaServiceImpl implements CaptchaService {
    public static final String G_RECAPTCHA_RESPONSE = "g-recaptcha-response";

    private static final Logger log = Logger.getLogger(GoogleRecaptchaServiceImpl.class);

    private final KeycloakSession session;
    private final RecaptchaPolicy policy;

    GoogleRecaptchaServiceImpl(KeycloakSession session, RecaptchaPolicy policy) {
        this.session = session;
        this.policy = policy;
    }

    @Override
    public boolean verify(MultivaluedMap<String, String> formParams, AuthenticationManager.AuthResult user) {
        return verifyResponse(formParams);
    }

    @Override
    public boolean verify(MultivaluedMap<String, String> formParams, String user) {
        return verifyResponse(formParams);
    }

    private boolean verifyResponse(MultivaluedMap<String, String> formParams) {
        String token = formParams.getFirst(G_RECAPTCHA_RESPONSE);
        if (policy == null || token == null || token.isBlank()) {
            return false;
        }

        CloseableHttpClient httpClient = session.getProvider(HttpClientProvider.class).getHttpClient();
        HttpPost post = new HttpPost("https://www.recaptcha.net/recaptcha/api/siteverify");
        post.setEntity(new UrlEncodedFormEntity(List.of(
                new BasicNameValuePair("secret", policy.secret),
                new BasicNameValuePair("response", token),
                new BasicNameValuePair("remoteip", session.getContext().getConnection().getRemoteAddr())),
                StandardCharsets.UTF_8));
        try (CloseableHttpResponse response = httpClient.execute(post)) {
            if (response.getStatusLine().getStatusCode() != 200 || response.getEntity() == null) {
                return false;
            }
            return policy.accepts(JsonSerialization.readValue(response.getEntity().getContent(), JsonNode.class));
        } catch (IOException e) {
            log.error("reCAPTCHA 校验请求失败", e);
            return false;
        }
    }

    @Override
    public String getFrontendKey(AuthenticationManager.AuthResult user) {
        return "";
    }

    @Override
    public String getFrontendKey(String user) {
        return "";
    }

    @Override
    public void close() {
    }
}
